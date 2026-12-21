package com.dsh.peers;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * 本机回环文件桥：WebView 里的 files.html 经 `127.0.0.1:22225` 调 Java 侧 {@link SftpPeer}。
 * 回环不对外暴露，鉴权只认本机；SFTP 连接复用一条，断线按需重连。
 *
 * 只读路由：
 *  - GET `/fm/roots`            根目录与权限档占位
 *  - GET `/fm/list?path=`       列目录
 *  - GET `/fm/raw?path=`        文件字节流（预览/下载，HEAD 只回头）
 *  - GET `/asset?name=`         插件自带渲染库资源（pdfjs 主库/worker/cmaps/字体/wasm）
 */
public class FileBridge {

    public interface Log { void line(String text); void debug(String text); }

    /** 顶层渲染库资源：资源名 → APK assets 内相对路径。 */
    private static final Map<String, String> TOP_ASSETS = new TreeMap<String, String>();
    static {
        TOP_ASSETS.put("pdf.min.mjs", "pdfjs/pdf.min.mjs");
        TOP_ASSETS.put("pdf.worker.min.mjs", "pdfjs/pdf.worker.min.mjs");
    }
    /** pdfjs 二进制资源允许的三类目录前缀（cmaps / 标准字体 / wasm）。 */
    private static final String[] ASSET_DIRS = {
        "pdfjs/cmaps/", "pdfjs/standard_fonts/", "pdfjs/wasm/",
    };
    /** 纯前端渲染库目录前缀（marked / DOMPurify）。 */
    private static final String[] LIB_DIRS = { "lib/" };

    private final Context ctx;
    private final String token;
    private final Log log;
    private ServerSocket socket;
    private Thread thread;
    private SftpPeer peer;
    /** 当前 SFTP 会话连的目标节点 vip；换节点后与 {@link NodeService#targetVip} 不符就关闭重建。 */
    private String peerVip;
    private final Object lock = new Object();

    public FileBridge(Context ctx, String token, Log log) {
        this.ctx = ctx;
        this.token = token;
        this.log = log;
    }

    public void start() throws Exception {
        stop();
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress("127.0.0.1", NodeCore.BRIDGE_PORT));
        socket = s;
        thread = new Thread(new Runnable() {
            @Override
            public void run() { acceptLoop(); }
        }, "file-bridge");
        thread.start();
        log.line("文件桥就绪 port=" + NodeCore.BRIDGE_PORT);
    }

    public void stop() {
        ServerSocket s = socket;
        socket = null;
        thread = null;
        if (s != null) { try { s.close(); } catch (Exception ignored) { } }
        synchronized (lock) {
            if (peer != null) { peer.close(); peer = null; }
            peerVip = null;
        }
    }

    void acceptLoop() {
        while (true) {
            ServerSocket s = socket;
            if (s == null || s.isClosed()) return;
            Socket client;
            try { client = s.accept(); } catch (Exception e) { return; }
            try { handle(client); } catch (Exception e) {
                log.line("文件桥请求出错: " + e.getMessage());
            } finally {
                try { client.close(); } catch (Exception ignored) { }
            }
        }
    }

    /** 复用现有 SFTP 连接；目标节点变了、没连或已断就重建一条。 */
    private SftpPeer peer() throws Exception {
        synchronized (lock) {
            String target = NodeService.targetVip;
            boolean sameTarget = target != null && target.equals(peerVip);
            if (peer != null && peer.isConnected() && sameTarget) {
                diag("复用已有 SFTP 连接 -> " + target);
                return peer;
            }
            if (peer != null) {
                diag("目标切换(" + peerVip + " -> " + target + ")或旧 SFTP 已断，关闭重建");
                peer.close(); peer = null;
            }
            peerVip = target;
            SftpPeer fresh = new SftpPeer();
            diag("新建 SFTP -> 127.0.0.1:" + NodeCore.SSH_FORWARD_PORT + " -> " + target);
            fresh.connect("127.0.0.1", NodeCore.SSH_FORWARD_PORT, token);
            peer = fresh;
            diag("SFTP 连接就绪");
            return fresh;
        }
    }

    /** 诊断同时落 logcat 与 filesDir/rp-debug.log，绕开部分 ROM 对三方 App logcat 的限制。 */
    private void diag(String text) {
        log.debug(text);
        try {
            File f = new File(ctx.getFilesDir(), "rp-debug.log");
            String stamp = new SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT).format(new Date());
            FileOutputStream fos = new FileOutputStream(f, true);
            fos.write((stamp + " " + text + "\n").getBytes(StandardCharsets.UTF_8));
            fos.close();
        } catch (Exception ignored) { }
    }

    void handle(Socket client) throws Exception {
        InputStream in = client.getInputStream();
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String requestLine = reader.readLine();
        if (requestLine == null) return;
        String[] parts = requestLine.split(" ");
        if (parts.length < 2) return;
        String method = parts[0].toUpperCase(Locale.ROOT);
        String target = parts[1];
        String path = target;
        String query = "";
        int q = target.indexOf('?');
        if (q >= 0) { path = target.substring(0, q); query = target.substring(q + 1); }
        // 读完剩余请求头；GET 不带体。只保留 Range（音视频拖动区间用）。
        String range = null;
        while (true) {
            String line = reader.readLine();
            if (line == null || line.isEmpty()) break;
            int colon = line.indexOf(':');
            if (colon < 0) continue;
            String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            if ("range".equals(name)) range = line.substring(colon + 1).trim();
        }

        Map<String, String> params = parseQuery(query);
        String file = params.get("path");
        try {
            if ("/fm/roots".equals(path)) {
                replyJson(client, 200, roots());
            } else if ("/fm/list".equals(path)) {
                String dir = normalize(file == null ? "/" : file);
                JSONArray entries = new JSONArray(peer().list(dir));
                JSONObject body = new JSONObject();
                body.put("path", dir);
                body.put("parent", parentOf(dir));
                body.put("entries", entries);
                replyJson(client, 200, body);
            } else if ("/fm/raw".equals(path)) {
                raw(client, method, normalize(file == null ? "" : file), range);
            } else if ("/fm/office-pdf".equals(path)) {
                officePdf(client, normalize(file == null ? "" : file));
            } else if ("/asset".equals(path)) {
                serveAsset(client, params.get("name"));
            } else {
                replyText(client, 404, "not found");
            }
        } catch (Exception e) {
            String msg = String.valueOf(e.getMessage() == null ? e : e.getMessage());
            diag("fm " + path + " 失败: " + e.getClass().getSimpleName() + ": " + msg);
            replyJson(client, 502, errorBody(msg));
        }
    }

    /**
     * 面板根信息：权限档/平台/盘符/工作目录都实时问对端插件。档位会在对端被改，
     * 不能跨页面缓存旧值；换节点由 SFTP 会话隔离兜底，这里每次重取。
     */
    JSONObject roots() throws Exception {
        synchronized (lock) {
            return buildMeta();
        }
    }

    /**
     * 经 22222 隧道问对端插件的 JSON 端点，鉴权头与桌面 peerHeaders 同口径。
     * 任何失败（隧道未就绪/对端旧版/非 200/非 JSON）都返回 null，由调用方兜底占位，不阻断浏览。
     */
    private JSONObject peerJson(String endpoint) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://127.0.0.1:" + NodeCore.FORWARD_PORT + endpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("x-dsh-lan-token", token);
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            int code = conn.getResponseCode();
            if (code != 200) return null;
            String text = readAllText(conn.getInputStream());
            if (text.isEmpty()) return null;
            return new JSONObject(text);
        } catch (Exception e) {
            diag("问对端 " + endpoint + " 失败: " + e.getMessage());
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 汇总对端元信息；拿不到的字段回退安全占位。 */
    private JSONObject buildMeta() {
        JSONObject out = new JSONObject();
        String access = "workspace";
        String platform = "";
        JSONArray driveRoots = new JSONArray();
        String home = "";

        JSONObject status = peerJson("/remote-peers/ssh/status");
        String statusRoot = "";
        if (status != null) {
            access = normalizeAccess(status.optString("access", "workspace"));
            platform = status.optString("platform", "");
            statusRoot = status.optString("root", "");
        }

        JSONObject rootsBody = peerJson("/remote-peers/fs/roots");
        if (rootsBody != null && rootsBody.optJSONArray("roots") != null) {
            driveRoots = rootsBody.optJSONArray("roots");
        }

        // 工作目录：节点页没有会话身份，取默认工作区（与桌面节点页 resolveRemoteHome 同档），SFTP 校验存在才采用。
        JSONObject ws = peerJson("/remote-peers/roots");
        String candidate = statusRoot;
        if (candidate.isEmpty() && ws != null) {
            candidate = ws.optString("defaultDir", "");
            if (candidate.isEmpty()) {
                JSONArray dirs = ws.optJSONArray("dirs");
                if (dirs != null && dirs.length() > 0) candidate = dirs.optString(0, "");
            }
        }
        candidate = normalizeRemotePath(candidate);
        if (!candidate.isEmpty()) {
            try {
                JSONObject st = peer().stat(candidate);
                if (st.optBoolean("directory")) home = candidate;
            } catch (Exception e) {
                diag("工作目录校验不存在: " + candidate + " - " + e.getMessage());
            }
        }

        try {
            out.put("access", access);
            out.put("platform", platform);
            out.put("roots", driveRoots);
            out.put("home", home);
            out.put("writable", !"readonly".equals(access));
        } catch (Exception ignored) { }
        return out;
    }

    /** 权限档归一化：只认 readonly/workspace/full，其余回退 workspace。 */
    private static String normalizeAccess(String a) {
        if ("readonly".equals(a) || "full".equals(a)) return a;
        return "workspace";
    }

    /** 对端路径归一化：反斜杠转正斜杠、去末尾分隔符（对齐桌面 normalizeRemotePath）。 */
    static String normalizeRemotePath(String value) {
        String p = value == null ? "" : value.replace('\\', '/');
        while (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p;
    }

    /** 资源名 → APK assets 内白名单相对路径；越界/未知返回 null。 */
    static String resolveAsset(String name) {
        if (name == null || name.isEmpty()) return null;
        String top = TOP_ASSETS.get(name);
        if (top != null) return top;
        for (String prefix : ASSET_DIRS) {
            if (!name.startsWith(prefix)) continue;
            String base = name.substring(prefix.length());
            if (!base.matches("[A-Za-z0-9_.-]+") || ".".equals(base) || "..".equals(base)) return null;
            return prefix + base;
        }
        for (String prefix : LIB_DIRS) {
            if (!name.startsWith(prefix)) continue;
            String base = name.substring(prefix.length());
            if (!base.matches("[A-Za-z0-9_.-]+") || ".".equals(base) || "..".equals(base)) return null;
            return prefix + base;
        }
        return null;
    }

    /** 白名单渲染库资源：从 APK assets 读字节回给 WebView（pdfjs 主库/worker/编码表/字体/wasm）。 */
    void serveAsset(Socket client, String name) throws Exception {
        String relative = resolveAsset(name);
        if (relative == null) { replyText(client, 404, "unknown asset"); return; }
        byte[] data;
        try (InputStream in = ctx.getAssets().open(relative)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            data = bos.toByteArray();
        }
        OutputStream out = client.getOutputStream();
        String head = ("HTTP/1.1 200 OK\r\n"
                + "content-type: " + assetType(relative) + "\r\n"
                + "content-length: " + data.length + "\r\n"
                + "cache-control: no-store\r\n"
                + "connection: close\r\n\r\n");
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(data);
        out.flush();
    }

    static String assetType(String relative) {
        String lower = relative.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".wasm")) return "application/wasm";
        if (lower.endsWith(".ttf") || lower.endsWith(".otf")) return "font/ttf";
        if (lower.endsWith(".mjs") || lower.endsWith(".js")) return "text/javascript";
        if (lower.endsWith("license")) return "text/plain";
        return "application/octet-stream";
    }

    /** 下载落盘用：复用已建 SFTP 连接打开文件流，调用方读完负责关闭；目录拒绝下载。 */
    InputStream openDownload(String path) throws Exception {
        SftpPeer fs = peer();
        JSONObject stat = fs.stat(path);
        if (stat.optBoolean("directory")) throw new Exception("这个路径是目录，不能下载");
        return fs.openRead(path);
    }

    void raw(Socket client, String method, String path, String range) throws Exception {
        if (path.isEmpty()) { replyText(client, 400, "absolute path required"); return; }
        SftpPeer fs = peer();
        JSONObject stat = fs.stat(path);
        if (stat.optBoolean("directory")) { replyText(client, 400, "这个路径是目录，不能当文件读"); return; }
        long size = stat.optLong("size", 0);
        String type = contentType(path);
        if ("HEAD".equals(method)) {
            replyHead(client, 200, type, size);
            return;
        }
        long[] span = parseRange(range, size);
        OutputStream out = client.getOutputStream();
        if (span != null && span.length == 0) {
            // 416 Range Not Satisfiable：区间越界。
            byte[] head = ("HTTP/1.1 416 Range Not Satisfiable\r\n"
                    + "content-type: " + type + "\r\n"
                    + "content-range: bytes */" + size + "\r\n"
                    + "accept-ranges: bytes\r\n"
                    + "connection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8);
            out.write(head);
            out.flush();
            return;
        }
        if (span == null) {
            // 无 Range：200 全量（预览/下载/文本/PDF 现状链路）。
            byte[] head = ("HTTP/1.1 200 OK\r\n"
                    + "content-type: " + type + "\r\n"
                    + "content-length: " + size + "\r\n"
                    + "accept-ranges: bytes\r\n"
                    + "cache-control: private, no-store\r\n"
                    + "connection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8);
            out.write(head);
            InputStream stream = fs.openRead(path);
            try {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = stream.read(buf)) > 0) out.write(buf, 0, n);
                out.flush();
            } finally {
                try { stream.close(); } catch (Exception ignored) { }
            }
            return;
        }
        long start = span[0];
        long end = span[1];
        long length = end - start + 1;
        byte[] head = ("HTTP/1.1 206 Partial Content\r\n"
                + "content-type: " + type + "\r\n"
                + "content-length: " + length + "\r\n"
                + "content-range: bytes " + start + "-" + end + "/" + size + "\r\n"
                + "accept-ranges: bytes\r\n"
                + "cache-control: private, no-store\r\n"
                + "connection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8);
        out.write(head);
        FileChannel ch = fs.openChannel(path);
        try {
            ch.position(start);
            ByteBuffer buf = ByteBuffer.allocate(64 * 1024);
            long remaining = length;
            while (remaining > 0) {
                buf.clear();
                buf.limit((int) Math.min(buf.capacity(), remaining));
                int r = ch.read(buf);
                if (r < 0) break;
                buf.flip();
                byte[] chunk = new byte[r];
                buf.get(chunk);
                out.write(chunk);
                remaining -= r;
            }
            out.flush();
        } finally {
            try { ch.close(); } catch (Exception ignored) { }
        }
    }

    /**
     * Office 旁路：经 22222 隧道到对端插件网关，由对端 officeKit 把 doc/docx/ppt/pptx 转成 PDF，
     * 取回 PDF 字节回给 WebView 复用现有 pdfjs 渲染。对端未挂 Kit / 繁忙 / 转换失败都回 JSON 错误兜底。
     */
    void officePdf(Socket client, String path) throws Exception {
        if (path.isEmpty()) { replyText(client, 400, "absolute path required"); return; }
        String enc = URLEncoder.encode(path, "UTF-8");
        URL url = new URL("http://127.0.0.1:" + NodeCore.FORWARD_PORT + "/remote-peers/office-pdf?path=" + enc);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        try {
            conn.setRequestMethod("GET");
            conn.setRequestProperty("x-dsh-lan-token", token);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(90000);
            int code = conn.getResponseCode();
            if (code != 200) {
                String detail = readAllText(code == 200 ? null : conn.getErrorStream());
                replyJson(client, code == 503 ? 503 : 502, errorBody(extractError(detail, code)));
                return;
            }
            byte[] pdf = readAllBytes(conn.getInputStream());
            OutputStream out = client.getOutputStream();
            String head = ("HTTP/1.1 200 OK\r\n"
                    + "content-type: application/pdf\r\n"
                    + "content-length: " + pdf.length + "\r\n"
                    + "cache-control: no-store\r\n"
                    + "connection: close\r\n\r\n");
            out.write(head.getBytes(StandardCharsets.UTF_8));
            out.write(pdf);
            out.flush();
        } finally {
            conn.disconnect();
        }
    }

    private static byte[] readAllBytes(InputStream in) throws Exception {
        if (in == null) return new byte[0];
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } finally {
            try { in.close(); } catch (Exception ignored) { }
        }
    }

    private static String readAllText(InputStream in) {
        try { return new String(readAllBytes(in), StandardCharsets.UTF_8); }
        catch (Exception e) { return ""; }
    }

    /** 对端错误体是 `{error:"..."}`；抠不出就用状态码兜底。 */
    private static String extractError(String body, int code) {
        if (body != null && !body.isEmpty()) {
            try {
                JSONObject obj = new JSONObject(body);
                String msg = obj.optString("error", "");
                if (!msg.isEmpty()) return msg;
            } catch (Exception ignored) { }
            return body.trim();
        }
        return "对端返回 " + code;
    }

    /**
     * 解析 `Range: bytes=start-end`。返回 null 表示无 Range；空数组表示非法/越界；
     * 否则 `[start, end]` 闭区间（end 已钳到 size-1）。
     */
    static long[] parseRange(String range, long size) {
        if (range == null || range.isEmpty()) return null;
        String spec = range.trim();
        if (!spec.toLowerCase(Locale.ROOT).startsWith("bytes=")) return null;
        spec = spec.substring(6).trim();
        int dash = spec.indexOf('-');
        if (dash < 0) return null;
        String s = spec.substring(0, dash).trim();
        String e = spec.substring(dash + 1).trim();
        long start;
        long end;
        try {
            if (s.isEmpty()) {
                // 后缀区间：最后 N 字节。
                long n = Long.parseLong(e);
                if (n <= 0) return new long[0];
                start = Math.max(0, size - n);
                end = size - 1;
            } else {
                start = Long.parseLong(s);
                end = e.isEmpty() ? size - 1 : Long.parseLong(e);
            }
        } catch (NumberFormatException ex) {
            return new long[0];
        }
        if (start < 0 || start >= size) return new long[0];
        if (end >= size) end = size - 1;
        if (end < start) return new long[0];
        return new long[] { start, end };
    }

    static String normalize(String path) {
        String p = path == null ? "" : path.replace('\\', '/');
        if (p.isEmpty()) return "/";
        // Windows 盘符路径（C:/...）已是绝对路径，不再补前导 `/`。
        if (!p.startsWith("/") && !p.matches("^[A-Za-z]:.*")) p = "/" + p;
        return p.replaceAll("/+", "/");
    }

    static String parentOf(String path) {
        if ("/".equals(path) || path.isEmpty()) return "";
        if (path.matches("^[A-Za-z]:\\/?$")) return "";
        int at = path.lastIndexOf('/');
        if (at <= 0) return "/";
        return path.substring(0, at);
    }

    static String contentType(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".bmp")) return "image/bmp";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".mp4")) return "video/mp4";
        if (lower.endsWith(".webm")) return "video/webm";
        if (lower.endsWith(".ogv")) return "video/ogg";
        if (lower.endsWith(".mov")) return "video/quicktime";
        if (lower.endsWith(".m4v")) return "video/x-m4v";
        if (lower.endsWith(".mkv")) return "video/x-matroska";
        if (lower.endsWith(".avi")) return "video/x-msvideo";
        if (lower.endsWith(".mp3")) return "audio/mpeg";
        if (lower.endsWith(".wav")) return "audio/wav";
        if (lower.endsWith(".m4a")) return "audio/mp4";
        if (lower.endsWith(".flac")) return "audio/flac";
        if (lower.endsWith(".ogg") || lower.endsWith(".oga")) return "audio/ogg";
        if (lower.endsWith(".aac")) return "audio/aac";
        if (lower.endsWith(".opus")) return "audio/ogg";
        return "application/octet-stream";
    }

    static Map<String, String> parseQuery(String query) {
        Map<String, String> out = new TreeMap<String, String>();
        if (query == null || query.isEmpty()) return out;
        for (String part : query.split("&")) {
            int eq = part.indexOf('=');
            if (eq < 0) continue;
            String key = part.substring(0, eq);
            String value = part.substring(eq + 1);
            try { value = URLDecoder.decode(value, "UTF-8"); } catch (Exception ignored) { }
            out.put(key, value);
        }
        return out;
    }

    static JSONObject errorBody(String message) throws Exception {
        JSONObject body = new JSONObject();
        body.put("ok", false);
        body.put("error", message);
        return body;
    }

    void replyJson(Socket client, int code, JSONObject body) throws Exception {
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        OutputStream out = client.getOutputStream();
        String head = ("HTTP/1.1 " + code + " " + (code == 200 ? "OK" : "Bad Gateway") + "\r\n"
                + "content-type: application/json; charset=utf-8\r\n"
                + "content-length: " + bytes.length + "\r\n"
                + "cache-control: no-store\r\n"
                + "connection: close\r\n\r\n");
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.flush();
    }

    void replyHead(Socket client, int code, String type, long size) throws Exception {
        OutputStream out = client.getOutputStream();
        String head = ("HTTP/1.1 " + code + " OK\r\n"
                + "content-type: " + type + "\r\n"
                + "content-length: " + size + "\r\n"
                + "connection: close\r\n\r\n");
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    void replyText(Socket client, int code, String text) throws Exception {
        replyJson(client, code, errorBody(text));
    }
}
