package com.dsh.peers;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 节点备注与置顶：本机记录，独立于内核表保存。
 *
 * 键取节点 hostname（设备名@类型）：同一台设备断线重连、换网络重进都不变；
 * vip 由 DHCP 分配可能变，peer_id 是会话内路由标识，都不能当持久键。
 */
public final class PeerStore {

    private final File file;

    public PeerStore(Context context) {
        file = new File(context.getFilesDir(), "peers.json");
    }

    /** 节点稳定标识：hostname 优先，拿不到才退回虚拟地址兜底。 */
    public static String key(PeerList.Node node) {
        if (node == null) return "";
        return node.name == null || node.name.isEmpty() ? node.vip : node.name;
    }

    public synchronized String noteOf(String key) {
        JSONObject root = readRoot();
        JSONObject notes = root.optJSONObject("notes");
        return notes == null ? "" : notes.optString(key, "");
    }

    /** 空串表示清空备注。 */
    public synchronized void setNote(String key, String text) {
        if (key.isEmpty()) return;
        JSONObject root = readRoot();
        JSONObject notes = root.optJSONObject("notes");
        if (notes == null) notes = new JSONObject();
        String note = text == null ? "" : text.trim();
        if (note.isEmpty()) {
            notes.remove(key);
        } else {
            try {
                notes.put(key, note);
            } catch (Exception e) {
                throw new IllegalStateException("存不了备注: " + e.getMessage());
            }
        }
        try {
            root.put("notes", notes);
        } catch (Exception ignored) {
        }
        write(root);
    }

    public synchronized boolean isPinned(String key) {
        JSONArray pinned = readRoot().optJSONArray("pinned");
        for (int i = 0; pinned != null && i < pinned.length(); i++) {
            if (key.equals(pinned.optString(i))) return true;
        }
        return false;
    }

    /** 切换置顶，返回切换后是否置顶。 */
    public synchronized boolean togglePin(String key) {
        if (key.isEmpty()) return false;
        JSONObject root = readRoot();
        JSONArray pinned = root.optJSONArray("pinned");
        if (pinned == null) pinned = new JSONArray();
        boolean nowPinned;
        int hit = -1;
        for (int i = 0; i < pinned.length(); i++) {
            if (key.equals(pinned.optString(i))) { hit = i; break; }
        }
        if (hit >= 0) {
            pinned.remove(hit);
            nowPinned = false;
        } else {
            pinned.put(key);
            nowPinned = true;
        }
        try {
            root.put("pinned", pinned);
        } catch (Exception ignored) {
        }
        write(root);
        return nowPinned;
    }

    /** 当前置顶的键列表，按置顶先后顺序。 */
    public synchronized List<String> pinnedKeys() {
        JSONArray pinned = readRoot().optJSONArray("pinned");
        List<String> out = new ArrayList<String>();
        for (int i = 0; pinned != null && i < pinned.length(); i++) {
            String key = pinned.optString(i);
            if (!key.isEmpty()) out.add(key);
        }
        return out;
    }

    private JSONObject readRoot() {
        if (!file.isFile()) return new JSONObject();
        try {
            JSONObject root = new JSONObject(read());
            return root == null ? new JSONObject() : root;
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private void write(JSONObject root) {
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(file);
            out.write(root.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("存不了节点记录: " + e.getMessage());
        } finally {
            if (out != null) try { out.close(); } catch (Exception ignored) { }
        }
    }

    private String read() throws Exception {
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int n;
            while ((n = in.read(chunk)) > 0) buffer.write(chunk, 0, n);
            return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
