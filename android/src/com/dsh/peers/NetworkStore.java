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
import java.util.UUID;

/** 连接码落盘成的"网络"列表：一个码一条，可删可看详情。 */
public final class NetworkStore {

    private final File file;

    public NetworkStore(Context context) {
        file = new File(context.getFilesDir(), "networks.json");
    }

    public synchronized JSONArray list() {
        if (!file.isFile()) return new JSONArray();
        try {
            JSONObject root = new JSONObject(read());
            JSONArray items = root.optJSONArray("networks");
            return items == null ? new JSONArray() : items;
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    /** 同一个码重复添加时覆盖原来那条，不叠两份。 */
    public synchronized JSONObject add(ConnectionCode code) {
        JSONArray items = list();
        JSONObject found = null;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            if (item.optString("net").equals(code.net) && item.optString("secret").equals(code.secret)) {
                found = item;
                break;
            }
        }
        if (found == null) {
            found = new JSONObject();
            try {
                found.put("id", UUID.randomUUID().toString());
                items.put(found);
            } catch (Exception e) {
                throw new IllegalStateException("存不了连接码: " + e.getMessage());
            }
        }
        try {
            found.put("net", code.net);
            found.put("secret", code.secret);
            found.put("name", code.name);
            found.put("relay", new JSONArray(code.relay));
            found.put("label", code.net);
            write(items);
        } catch (Exception e) {
            throw new IllegalStateException("存不了连接码: " + e.getMessage());
        }
        return found;
    }

    public synchronized void remove(String id) {
        JSONArray items = list();
        JSONArray kept = new JSONArray();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            if (item.optString("id").equals(id)) continue;
            kept.put(item);
        }
        try {
            write(kept);
        } catch (Exception e) {
            throw new IllegalStateException("删不掉网络: " + e.getMessage());
        }
    }

    public synchronized void rename(String id, String label) {
        JSONArray items = list();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null || !item.optString("id").equals(id)) continue;
            try {
                item.put("label", label);
                write(items);
            } catch (Exception e) {
                throw new IllegalStateException("改不了名字: " + e.getMessage());
            }
            return;
        }
    }

    public ConnectionCode codeOf(JSONObject network) {
        StringBuilder text = new StringBuilder("DSHG1-");
        try {
            JSONObject payload = new JSONObject();
            payload.put("v", 1);
            payload.put("net", network.optString("net"));
            payload.put("secret", network.optString("secret"));
            payload.put("name", network.optString("name"));
            JSONArray relay = network.optJSONArray("relay");
            if (relay != null) payload.put("relay", relay);
            text.append(java.util.Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(payload.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("网络存坏了: " + e.getMessage());
        }
        return ConnectionCode.parse(text.toString());
    }

    private void write(JSONArray items) throws Exception {
        JSONObject root = new JSONObject();
        root.put("networks", items);
        FileOutputStream out = new FileOutputStream(file);
        try {
            out.write(root.toString().getBytes(StandardCharsets.UTF_8));
        } finally {
            out.close();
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
