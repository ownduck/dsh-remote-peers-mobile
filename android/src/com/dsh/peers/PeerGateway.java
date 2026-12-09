package com.dsh.peers;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 对端网关的 HTTP 面：桌面插件连节点前先问 `/remote-peers/ssh/status`，
 * 需要整机路径时再要 `/remote-peers/ssh/elevate` 的临时凭据。
 * 只认 `x-dsh-lan-token`（或 `Authorization: Bearer`）= 网络密钥派生的口令。
 */
public class PeerGateway {

    public interface Log {
        void line(String text);
        /** 只进 logcat，不进界面状态。 */
        void debug(String text);
    }
    /** 供状态端点取当前 sshd 的运行态。 */
    public interface Status {
        boolean running();
        int sshPort();
        /** SFTP 里的访问根，插件按它算起始目录。 */
        String home();
        /** `fs/roots` 的根列表，已经是 JSON 数组正文。 */
        String rootsJson();
    }
    private static final long TTL_MAX = 15 * 60_000L;
    private static final int GRANT_MAX = 16;

    private final String token;
    private final Status status;
    private final Log log;
    private final Map<String, Grant> grants = new ConcurrentHashMap<String, Grant>();
    private ServerSocket socket;
    private Thread thread;
    private int port;

    public PeerGateway(String token, Status status, Log log) {
        this.token = token;
        this.status = status;
        this.log = log;
    }

    public void start(int listenPort) throws Exception {
        stop();
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress("0.0.0.0", listenPort));
        socket = s;
        port = listenPort;
        thread = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptLoop();
            }
        }, "et-gateway");
        thread.start();
        log.line("网关就绪 port=" + listenPort);
    }

    public void stop() {
        ServerSocket s = socket;
        socket = null;
        if (s != null) {
            try { s.close(); } catch (Exception ignored) { }
        }
        thread = null;
        grants.clear();
    }

    public int port() {
        return port;
    }

    /** 口令里带 `#token` 的这条连接按提权档走；凭据过期或不存在就按原档。 */
    public String accessFor(String presented) {
        String base = presented;
        String given = "";
        int at = presented.lastIndexOf('#');
        if (at >= 0) {
            base = presented.substring(0, at);
            given = presented.substring(at + 1);
        }
        if (!token.equals(base)) return null;
        prune();
        Grant grant = given.isEmpty() ? null : grants.get(given);
        return grant != null && grant.until > System.currentTimeMillis() ? grant.mode : "workspace";
    }

    void acceptLoop() {
        while (true) {
            ServerSocket s = socket;
            if (s == null || s.isClosed()) return;
            Socket client;
            try {
                client = s.accept();
            } catch (Exception e) {
                return;
            }
            try {
                handle(client);
            } catch (Exception e) {
                log.line("网关请求出错: " + e.getMessage());
            } finally {
                try { client.close(); } catch (Exception ignored) { }
            }
        }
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
        if (q >= 0) {
            path = target.substring(0, q);
            query = target.substring(q + 1);
        }

        String tokenHeader = "";
        int contentLength = 0;
        while (true) {
            String line = reader.readLine();
            if (line == null || line.isEmpty()) break;
            int colon = line.indexOf(':');
            if (colon < 0) continue;
            String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).trim();
            if (name.equals("x-dsh-lan-token")) tokenHeader = value;
            else if (name.equals("authorization") && value.toLowerCase(Locale.ROOT).startsWith("bearer ")) tokenHeader = value.substring(7).trim();
            else if (name.equals("content-length")) {
                try { contentLength = Integer.parseInt(value); } catch (NumberFormatException ignored) { }
            }
        }
        String body = "";
        if (contentLength > 0 && contentLength < 4096) {            char[] buf = new char[contentLength];
            int read = 0;
            while (read < contentLength) {
                int n = reader.read(buf, read, contentLength - read);
                if (n <= 0) break;
                read += n;
            }
            body = new String(buf, 0, read);
        }

        log.debug("req " + method + " " + target);
        if (!token.equals(tokenHeader)) {
            reply(client, 401, "text/plain; charset=utf-8", "invalid or missing peer key");
            return;
        }

        if (path.equals("/remote-peers/hello") && method.equals("GET")) {
            reply(client, 200, JSON, "{\"type\":\"remote-peers/hello\",\"instanceId\":\"" + instanceId() + "\",\"port\":" + port + ",\"product\":\"et-node\",\"version\":\"1.0\"}");
            return;
        }
        if (path.equals("/remote-peers/roots") && method.equals("GET")) {
            String home = status.home();
            reply(client, 200, JSON, "{\"type\":\"remote-peers/roots\",\"dshHome\":\"" + home + "\",\"dirs\":[\"" + home
                    + "\"],\"defaultDir\":\"" + home + "\",\"sessionDirs\":[],\"platform\":\"android\"}");
            return;
        }
        if (path.equals("/remote-peers/fs/roots") && method.equals("GET")) {
            reply(client, 200, JSON, "{\"platform\":\"android\",\"roots\":" + status.rootsJson() + "}");
            return;
        }
        if (path.equals("/remote-peers/ssh/status") && method.equals("GET")) {
            boolean running = status.running();
            int sshPort = status.sshPort();
            reply(client, 200, JSON, "{\"type\":\"remote-peers/ssh-status\",\"enabled\":true,\"running\":" + running
                    + ",\"port\":" + sshPort + ",\"error\":\"\",\"access\":\"workspace\",\"root\":\"\",\"platform\":\"android\","
                    + "\"channels\":[{\"id\":\"ssh\",\"label\":\"SSH\",\"state\":\"" + (running ? "on" : "failed") + "\"},"
                    + "{\"id\":\"sftp\",\"label\":\"SFTP\",\"state\":\"" + (running ? "on" : "failed") + "\"}]}");
            return;
        }
        if (path.equals("/remote-peers/ssh/elevate") && method.equals("POST")) {
            Grant grant = elevate(body);
            reply(client, 200, JSON, "{\"type\":\"remote-peers/ssh-elevate\",\"token\":\"" + grant.token + "\",\"mode\":\"" + grant.mode + "\",\"until\":" + grant.until + "}");
            return;
        }
        if (path.equals("/remote-peers/ssh/elevation") && method.equals("GET")) {
            prune();
            String asked = param(query, "token");
            Grant grant = asked.isEmpty() ? null : grants.get(asked);
            String live = grant != null && grant.until > System.currentTimeMillis() ? grant.token : "";
            reply(client, 200, JSON, "{\"type\":\"remote-peers/ssh-elevation\",\"token\":\"" + live + "\",\"mode\":\""
                    + (live.isEmpty() ? "" : grant.mode) + "\",\"until\":" + (live.isEmpty() ? 0 : grant.until) + "}");
            return;
        }
        if (path.startsWith("/api/") && method.equals("POST")) {
            String name = path.substring(5);
            String rpcId = json(body, "rpcId");
            if (name.equals("session/list")) {
                reply(client, 200, JSON, "{\"type\":\"server-response\",\"rpcId\":\"" + esc(rpcId)
                        + "\",\"result\":{\"ok\":true,\"value\":{\"items\":[]}}}");
                return;
            }
            reply(client, 200, JSON, "{\"type\":\"server-response\",\"rpcId\":\"" + esc(rpcId)
                    + "\",\"result\":{\"ok\":false,\"error\":{\"code\":\"mobile/unsupported\",\"message\":\"手机节点不提供 " + esc(name) + "\"}}}");
            return;
        }
        log.debug("miss " + method + " " + target);
        reply(client, 404, "text/plain; charset=utf-8", "not found");
    }

    static final String JSON = "application/json; charset=utf-8";

    void reply(Socket client, int code, String type, String body) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        StringBuilder head = new StringBuilder();
        head.append("HTTP/1.1 ").append(code).append(' ').append(code == 200 ? "OK" : code == 401 ? "Unauthorized" : "Not Found").append("\r\n");
        head.append("content-type: ").append(type).append("\r\n");
        head.append("content-length: ").append(bytes.length).append("\r\n");
        head.append("cache-control: no-store\r\n");
        head.append("connection: close\r\n\r\n");
        OutputStream out = client.getOutputStream();
        out.write(head.toString().getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.flush();
    }

    Grant elevate(String body) {
        String mode = json(body, "mode");
        String given = json(body, "token");
        long ttl = 0;
        try { ttl = Long.parseLong(jsonRaw(body, "ttlMs")); } catch (Exception ignored) { }
        if (mode.isEmpty()) {
            if (!given.isEmpty()) grants.remove(given);
            return new Grant("", "", 0);
        }
        prune();
        while (grants.size() >= GRANT_MAX) {
            String oldest = grants.keySet().iterator().next();
            grants.remove(oldest);
        }
        long until = ttl <= 0 ? Long.MAX_VALUE : System.currentTimeMillis() + Math.min(ttl, TTL_MAX);
        Grant grant = new Grant(UUID.randomUUID().toString().replace("-", ""), mode, until);
        grants.put(grant.token, grant);
        return grant;
    }

    void prune() {
        long now = System.currentTimeMillis();
        for (Map.Entry<String, Grant> entry : grants.entrySet()) {
            if (entry.getValue().until <= now) grants.remove(entry.getKey());
        }
    }

    static String esc(String text) {
        return text.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    static String param(String query, String key) {
        for (String part : query.split("&")) {
            int eq = part.indexOf('=');
            if (eq < 0) continue;
            if (part.substring(0, eq).equals(key)) return part.substring(eq + 1);
        }
        return "";
    }

    /** 扁平 JSON 取值（字符串）。 */
    static String json(String body, String key) {
        String raw = jsonRaw(body, key);
        if (raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) return raw.substring(1, raw.length() - 1);
        return "";
    }

    static String jsonRaw(String body, String key) {
        String needle = "\"" + key + "\"";
        int at = body.indexOf(needle);
        if (at < 0) return "";
        int colon = body.indexOf(':', at + needle.length());
        if (colon < 0) return "";
        int i = colon + 1;
        while (i < body.length() && Character.isWhitespace(body.charAt(i))) i++;
        if (i < body.length() && body.charAt(i) == '"') {
            int end = body.indexOf('"', i + 1);
            if (end < 0) return "";
            return body.substring(i, end + 1);
        }
        int end = i;
        while (end < body.length() && ",}] ".indexOf(body.charAt(end)) < 0) end++;
        return body.substring(i, end).trim();
    }

    String instanceId = null;

    String instanceId() {
        return instanceId == null ? "et-node-" + Integer.toHexString(token.hashCode()) : instanceId;
    }

    static class Grant {
        final String token;
        final String mode;
        final long until;

        Grant(String token, String mode, long until) {
            this.token = token;
            this.mode = mode;
            this.until = until;
        }
    }
}

