package com.dsh.peers;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/** 连接码：`DSHG1-` + base64url(JSON {v,net,secret,relay,me})，与桌面插件 buildCode/parseCode 同口径。 */
public class ConnectionCode {

    public String net = "";
    public String secret = "";
    public List<String> relay = new ArrayList<String>();
    public String name = "";
    public String vip = "";
    /** 网关口令：由 secret 派生，与桌面插件 gatewayTokenOf 同值，两端不交换。 */
    public String token = "";

    public static ConnectionCode parse(String text) {
        String body = text == null ? "" : text.replaceAll("\\s+", "");
        if (!body.startsWith("DSHG1-")) return null;
        String json;
        try {
            byte[] raw = Base64.getUrlDecoder().decode(body.substring(6));
            json = new String(raw, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
        ConnectionCode code = new ConnectionCode();
        code.net = str(json, "net");
        code.secret = str(json, "secret");
        code.name = str(json, "name");
        code.vip = str(json, "vip");
        code.relay = list(json, "relay");
        if (code.net.isEmpty() || code.secret.isEmpty()) return null;
        if (code.relay.isEmpty()) code.relay.add("tcp://easytier.weiai.org.cn:11010");
        code.token = gatewayToken(code.secret);
        return code;
    }

    /** `HMAC-SHA256(secret, "dsh-remote-peers/v1/gateway-token")` 的 base64url，与插件同值。 */
    public static String gatewayToken(String secret) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal("dsh-remote-peers/v1/gateway-token".getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception e) {
            throw new IllegalStateException("算不出网关口令: " + e.getMessage());
        }
    }

    /** 没有 JSON 库，字段都是扁平字符串/字符串数组，按名字抠即可。 */
    static String str(String json, String key) {
        String needle = "\"" + key + "\"";
        int at = json.indexOf(needle);
        if (at < 0) return "";
        int colon = json.indexOf(':', at + needle.length());
        if (colon < 0) return "";
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        if (i >= json.length() || json.charAt(i) != '"') return "";
        StringBuilder sb = new StringBuilder();
        for (i = i + 1; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < json.length()) {
                sb.append(json.charAt(++i));
            } else if (c == '"') {
                break;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    static List<String> list(String json, String key) {
        List<String> out = new ArrayList<String>();
        String needle = "\"" + key + "\"";
        int at = json.indexOf(needle);
        if (at < 0) return out;
        int open = json.indexOf('[', at);
        if (open < 0) return out;
        int close = json.indexOf(']', open);
        if (close < 0) return out;
        String inner = json.substring(open + 1, close);
        for (String part : inner.split(",")) {
            String item = part.trim();
            if (item.startsWith("\"") && item.endsWith("\"") && item.length() >= 2) {
                out.add(unescape(item.substring(1, item.length() - 1)));
            }
        }
        return out;
    }

    /** 码里可能出现 `\/`（org.json 的写法），还原成普通字符。 */
    static String unescape(String text) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < text.length()) {
                char next = text.charAt(++i);
                sb.append(next == 'n' ? '\n' : next == 't' ? '\t' : next);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
