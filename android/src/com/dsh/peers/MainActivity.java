package com.dsh.peers;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/** 首页：填连接码存成网络，列出历史网络。 */
public class MainActivity extends Activity {

    private NetworkStore store;
    private ListView list;
    private TextView empty;
    private AlertDialog storageAsked;
    private JSONArray networks = new JSONArray();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new NetworkStore(this);
        setContentView(build());
        reload();
    }

    @Override
    protected void onResume() {
        super.onResume();
        reload();
        askStorage();
    }

    /** 桌面能不能看到手机里的文件，取决于这个"管理所有文件"权限。 */
    void askStorage() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return;
        if (Environment.isExternalStorageManager()) return;
        if (storageAsked != null && storageAsked.isShowing()) return;
        storageAsked = new AlertDialog.Builder(this)
                .setTitle("存储权限申请")
                .setMessage("允许之后，别的设备才能看到这台手机里的文件。")
                .setNegativeButton("拒绝", null)
                .setPositiveButton("去授权", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + getPackageName()));
                        try {
                            startActivity(intent);
                        } catch (Exception e) {
                            startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                        }
                    }
                })
                .show();
    }

    View build() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        int pad = dp(20);
        page.setPadding(pad, dp(28), pad, dp(12));

        TextView title = new TextView(this);
        title.setText("网络");
        title.setTextSize(26);
        title.setTextColor(0xFF111111);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        page.addView(title);

        TextView hint = new TextView(this);
        hint.setText("填一次连接码，之后从这里进");
        hint.setTextSize(13);
        hint.setTextColor(0xFF888888);
        hint.setPadding(0, dp(4), 0, dp(16));
        page.addView(hint);

        list = new ListView(this);
        list.setDivider(null);
        list.setAdapter(new Adapter());
        page.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        empty = new TextView(this);
        empty.setText("还没有网络，先加一个连接码");
        empty.setTextSize(14);
        empty.setTextColor(0xFF999999);
        empty.setGravity(Gravity.CENTER);
        empty.setVisibility(View.GONE);
        page.addView(empty, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        Button add = new Button(this);
        add.setText("添加连接码");
        add.setAllCaps(false);
        add.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                askCode();
            }
        });
        page.addView(add);
        return page;
    }

    void reload() {
        networks = store.list();
        empty.setVisibility(networks.length() == 0 ? View.VISIBLE : View.GONE);
        ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
    }

    void askCode() {
        EditText input = new EditText(this);
        input.setHint("DSHG1-…");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setMinLines(3);
        input.setGravity(Gravity.TOP);
        int pad = dp(16);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(pad, dp(8), pad, 0);
        box.addView(input);

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("粘贴连接码")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ConnectionCode code = ConnectionCode.parse(input.getText().toString());
                if (code == null) {
                    input.setError("这个码不完整，重新粘一次");
                    return;
                }
                store.add(code);
                dialog.dismiss();
                reload();
            }
        });
    }

    void askNetwork(final JSONObject network) {
        String label = network.optString("label");
        String[] actions = new String[]{"改名字", "看详情", "删除"};
        new AlertDialog.Builder(this)
                .setTitle(label)
                .setItems(actions, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        if (which == 0) rename(network);
                        if (which == 1) detail(network);
                        if (which == 2) remove(network);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void rename(final JSONObject network) {
        EditText input = new EditText(this);
        input.setText(network.optString("label"));
        new AlertDialog.Builder(this)
                .setTitle("网络名字")
                .setView(input)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        String text = input.getText().toString().trim();
                        store.rename(network.optString("id"), text.isEmpty() ? network.optString("net") : text);
                        reload();
                    }
                })
                .show();
    }

    void detail(JSONObject network) {
        boolean live = NodeService.isCurrent(network.optString("id"));
        StringBuilder text = new StringBuilder();
        text.append("网络　").append(network.optString("net")).append('\n');
        text.append("本机地址　").append(live && !NodeService.vip.isEmpty() ? NodeService.vip : "未入网").append('\n');
        text.append("在线节点　").append(live ? (NodeService.nodes().size() + 1) + " 台" : "—").append('\n');
        text.append("中继　").append('\n');
        JSONArray relay = network.optJSONArray("relay");
        for (int i = 0; relay != null && i < relay.length(); i++) {
            text.append("　　").append(relay.optString(i)).append('\n');
        }
        new AlertDialog.Builder(this).setTitle("网络详情").setMessage(text.toString())
                .setPositiveButton("知道了", null).show();
    }

    void remove(final JSONObject network) {
        new AlertDialog.Builder(this)
                .setTitle("删掉 " + network.optString("label") + "？")
                .setMessage("只是从这台手机上去掉，网上的节点不受影响。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        store.remove(network.optString("id"));
                        if (network.optString("id").equals(NodeService.networkId)) {
                            stopService(new Intent(MainActivity.this, NodeService.class));
                        }
                        reload();
                    }
                })
                .show();
    }

    void open(JSONObject network) {
        Intent intent = new Intent(this, NetworkActivity.class);
        intent.putExtra(NetworkActivity.EXTRA_NETWORK, network.optString("id"));
        intent.putExtra(NetworkActivity.EXTRA_LABEL, network.optString("label"));
        startActivity(intent);
    }

    int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    class Adapter extends BaseAdapter {
        @Override
        public int getCount() {
            return networks.length();
        }

        @Override
        public Object getItem(int position) {
            return networks.optJSONObject(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View recycle, ViewGroup parent) {
            final JSONObject network = networks.optJSONObject(position);
            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, dp(14), 0, dp(14));

            TextView name = new TextView(MainActivity.this);
            name.setText(network.optString("label"));
            name.setTextSize(16);
            name.setTextColor(0xFF111111);
            row.addView(name);

            TextView sub = new TextView(MainActivity.this);
            String id = network.optString("id");
            boolean live = NodeService.isCurrent(id);
            sub.setText(live ? (NodeService.vip.isEmpty() ? "正在入网…" : "运行中 · 本机 " + NodeService.vip) : "未入网");
            sub.setTextSize(12);
            sub.setTextColor(0xFF8A8A8A);
            sub.setPadding(0, dp(3), 0, 0);
            row.addView(sub);

            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    open(network);
                }
            });
            row.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    askNetwork(network);
                    return true;
                }
            });
            return row;
        }
    }
}
