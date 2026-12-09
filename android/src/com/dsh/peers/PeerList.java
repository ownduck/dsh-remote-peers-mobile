package com.dsh.peers;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 从内核状态 JSON 里挑出可见的节点：名字、虚拟地址、延迟。 */
public final class PeerList {

    public static final class Node {
        public String name = "";
        public String vip = "";
        public int latency = -1;

        /** `名字@desktop` 的后半段；手机节点是 mobile。 */
        public String kind() {
            int at = name.lastIndexOf('@');
            return at < 0 ? "" : name.substring(at + 1);
        }

        public String shortName() {
            int at = name.lastIndexOf('@');
            return at < 0 ? name : name.substring(0, at);
        }

        public String label() {
            String kind = kind();
            if ("desktop".equals(kind)) return "电脑";
            if ("mobile".equals(kind)) return "手机";
            return "节点";
        }
    }

    public static List<Node> parse(String infosJson, String myVip) {
        List<Node> nodes = new ArrayList<Node>();
        JSONObject instance = firstInstance(infosJson);
        if (instance == null) return nodes;
        JSONArray routes = instance.optJSONArray("routes");
        if (routes == null) return nodes;
        for (int i = 0; i < routes.length(); i++) {
            JSONObject route = routes.optJSONObject(i);
            if (route == null) continue;
            Node node = new Node();
            node.name = route.optString("hostname");
            node.vip = addressOf(route.optJSONObject("ipv4_addr"));
            node.latency = route.optInt("path_latency", -1);
            if (node.vip.isEmpty() || node.name.isEmpty()) continue;
            if (node.vip.equals(myVip)) continue;
            nodes.add(node);
        }
        return nodes;
    }

    /** 内核报的是 `{"map":{实例名:状态}}`，取第一个实例；返回 null 表示还没起来。 */
    static JSONObject firstInstance(String infosJson) {
        String text = infosJson == null ? "" : infosJson.trim();
        if (text.isEmpty()) return null;
        try {
            JSONObject root;
            if (text.startsWith("[")) {
                JSONArray array = new JSONArray(text);
                root = array.optJSONObject(0);
            } else {
                root = new JSONObject(text);
            }
            if (root == null) return null;
            JSONObject map = root.optJSONObject("map");
            if (map == null) return root;
            java.util.Iterator<String> keys = map.keys();
            while (keys.hasNext()) {
                JSONObject item = map.optJSONObject(keys.next());
                if (item != null) return item;
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    public static String myVip(String infosJson) {
        JSONObject instance = firstInstance(infosJson);
        if (instance == null) return "";
        JSONObject mine = instance.optJSONObject("my_node_info");
        if (mine == null) return "";
        return addressOf(mine.optJSONObject("virtual_ipv4"));
    }

    /** Ipv4Inet 里地址是 `{"address":{"addr":16909057},"netmask":24}` 这种整数。 */
    static String addressOf(JSONObject inet) {
        if (inet == null) return "";
        JSONObject address = inet.optJSONObject("address");
        if (address == null) return "";
        long value = address.optLong("addr", 0);
        return ((value >> 24) & 0xFF) + "." + ((value >> 16) & 0xFF) + "." + ((value >> 8) & 0xFF) + "." + (value & 0xFF);
    }
}
