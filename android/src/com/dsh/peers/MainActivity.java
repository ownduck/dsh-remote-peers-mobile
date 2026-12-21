package com.dsh.peers;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.ActivityInfo;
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
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONArray;
import org.json.JSONObject;

/** 首页：填连接码存成网络，列出历史网络。 */
public class MainActivity extends Activity {

    private NetworkStore store;
    private RecyclerView list;
    private HomeAdapter adapter;
    private TextView empty;
    private AlertDialog storageAsked;
    private JSONArray networks = new JSONArray();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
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
        page.setBackgroundColor(Ui.BG);
        Bars.pad(page, dp(20), dp(16), dp(20), dp(12));

        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.HORIZONTAL);
        brand.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.mipmap.ic_launcher);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        logoLp.rightMargin = dp(12);
        logo.setLayoutParams(logoLp);
        brand.addView(logo);
        TextView app = new TextView(this);
        app.setText(getString(R.string.app_name));
        app.setTextSize(20);
        app.setTypeface(Typeface.DEFAULT_BOLD);
        app.setTextColor(Ui.TEXT);
        brand.addView(app);
        LinearLayout.LayoutParams brandLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brandLp.bottomMargin = dp(28);
        brand.setLayoutParams(brandLp);
        page.addView(brand);

        TextView title = Ui.h1(this, "网络");
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.bottomMargin = dp(16);
        title.setLayoutParams(titleLp);
        page.addView(title);

        list = new RecyclerView(this);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setPadding(0, dp(4), 0, 0);
        adapter = new HomeAdapter();
        list.setAdapter(adapter);
        page.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        empty = Ui.body(this, "还没有网络", Ui.FAINT);
        empty.setGravity(Gravity.CENTER);
        empty.setVisibility(View.GONE);
        page.addView(empty, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        TextView add = Ui.primaryButton(this, "加入网络", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                askJoin();
            }
        });
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        addLp.topMargin = dp(16);
        add.setLayoutParams(addLp);
        page.addView(add);
        return page;
    }

    void reload() {
        networks = store.list();
        empty.setVisibility(networks.length() == 0 ? View.VISIBLE : View.GONE);
        adapter.notifyDataSetChanged();
    }

    /** 加入方式选择：手动输入/粘贴连接码，或扫对方给出的二维码。 */
    void askJoin() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(14), dp(18), dp(10));

        View optInput = joinOption("输入连接码", "粘贴或手动键入对方发来的整段连接码", "⌶",
                new Runnable() { @Override public void run() { askCode(); } });
        View optScan = joinOption("扫描二维码", "用摄像头识别对方网络页上的二维码", "▣",
                new Runnable() { @Override public void run() { askScan(); } });
        box.addView(optInput);
        LinearLayout.LayoutParams scanLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scanLp.topMargin = dp(12);
        box.addView(optScan, scanLp);

        new AlertDialog.Builder(this)
                .setTitle("加入网络")
                .setView(box)
                .setNegativeButton("取消", null)
                .show();
    }

    /** 加入方式卡片：左侧图标块 + 标题 + 说明，整卡可点。 */
    View joinOption(String title, String sub, String glyph, final Runnable action) {
        LinearLayout card = Ui.card(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);

        TextView icon = new TextView(this);
        icon.setText(glyph);
        icon.setTextSize(20);
        icon.setTextColor(Ui.ACCENT);
        icon.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable iconBg = new android.graphics.drawable.GradientDrawable();
        iconBg.setColor(Ui.PANEL_2);
        iconBg.setCornerRadius(dp(9));
        icon.setBackground(iconBg);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(46), dp(46));
        iconLp.rightMargin = dp(14);
        icon.setLayoutParams(iconLp);
        card.addView(icon);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = Ui.body(this, title, Ui.TEXT);
        t.setTextSize(16);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        TextView s = Ui.body(this, sub, Ui.SUB);
        s.setTextSize(12.5f);
        col.addView(t);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = dp(2);
        s.setLayoutParams(sLp);
        col.addView(s);
        card.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { action.run(); }
        });
        return card;
    }

    /** 扫描二维码：跳转相机取景页，识别到连接码后回来落盘。 */
    void askScan() {
        startActivity(new Intent(this, ScanActivity.class));
    }

    void askCode() {
        final android.widget.EditText input = Ui.inputField(this, "粘贴或键入完整连接码", 3);
        TextView hint = Ui.body(this, "连接码由对方从其网络页整段复制，直接粘贴，也可以手动键入，无需拆分。", Ui.SUB);
        hint.setTextSize(12);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(10), dp(16), 0);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hintLp.bottomMargin = dp(10);
        hint.setLayoutParams(hintLp);
        box.addView(hint);
        box.addView(input);

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("输入连接码")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("加入", null)
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ConnectionCode code = ConnectionCode.parse(input.getText().toString());
                if (code == null) {
                    input.setError("这个码不完整，整段重新输入");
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
        String[] actions = new String[]{"备注", "看详情", "删除"};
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
        input.setHint("留空就用网名");
        new AlertDialog.Builder(this)
                .setTitle("备注")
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
        StringBuilder text = new StringBuilder();
        text.append("网络　").append(network.optString("net")).append('\n');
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

    class HomeAdapter extends RecyclerView.Adapter<HomeAdapter.RowHolder> {
        @Override
        public RowHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            FrameLayout row = Ui.cardFrame(MainActivity.this);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = dp(14);
            row.setLayoutParams(rowLp);
            return new RowHolder(row);
        }

        @Override
        public void onBindViewHolder(RowHolder holder, int position) {
            holder.bind(networks.optJSONObject(position));
        }

        @Override
        public int getItemCount() {
            return networks.length();
        }

        class RowHolder extends RecyclerView.ViewHolder {
            final FrameLayout row;

            RowHolder(FrameLayout row) {
                super(row);
                this.row = row;
            }

            void bind(final JSONObject network) {
                row.removeAllViews();

                LinearLayout left = new LinearLayout(MainActivity.this);
                left.setOrientation(LinearLayout.VERTICAL);

                LinearLayout top = new LinearLayout(MainActivity.this);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setGravity(Gravity.CENTER_VERTICAL);

                TextView name = Ui.body(MainActivity.this, network.optString("label"), Ui.TEXT);
                name.setTextSize(16);
                name.setTypeface(Typeface.DEFAULT_BOLD);
                top.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

                final String id = network.optString("id");
                boolean live = NodeService.isCurrent(id);
                String state = live ? (NodeService.vip.isEmpty() ? "入网中" : "运行中") : "未入网";
                int stateColor = live ? Ui.OK : Ui.FAINT;
                LinearLayout status = new LinearLayout(MainActivity.this);
                status.setOrientation(LinearLayout.HORIZONTAL);
                status.setGravity(Gravity.CENTER_VERTICAL);
                status.addView(Ui.dot(MainActivity.this, live ? Ui.OK : Ui.FAINT));
                status.addView(Ui.mono(MainActivity.this, state, stateColor, 12));
                top.addView(status);
                left.addView(top);

                JSONArray relay = network.optJSONArray("relay");
                int relays = relay == null ? 0 : relay.length();
                left.addView(Ui.keyRow(MainActivity.this, "NET", network.optString("net"), Ui.TEXT));
                left.addView(Ui.keyRow(MainActivity.this, "RELAY", relays + " 个中继", Ui.TEXT));
                row.addView(left, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                // 更多按钮叠加在右下角，不占顶部行宽度；固定见方贴底，不被拉伸。
                FrameLayout.LayoutParams moreLp = new FrameLayout.LayoutParams(
                        dp(44), dp(44), Gravity.BOTTOM | Gravity.RIGHT);
                row.addView(Ui.moreButton(MainActivity.this, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        askNetwork(network);
                    }
                }), moreLp);

                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        open(network);
                    }
                });
            }
        }
    }
}
