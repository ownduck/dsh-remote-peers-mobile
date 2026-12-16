package com.dsh.peers;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** 一个网络里的节点：只列着，点了才连。 */
public class NetworkActivity extends Activity {

    public static final String EXTRA_NETWORK = "network";
    public static final String EXTRA_LABEL = "label";

    private String networkId = "";
    private PeerStore peers;
    private TextView status;
    private TextView nameText;
    private TextView addrText;
    private View statusDot;
    private ListView list;
    private final List<PeerList.Node> shown = new ArrayList<PeerList.Node>();
    private final Handler ticker = new Handler(Looper.getMainLooper());
    /** 刚进页面先密一点，节点上得快；稳定后放慢，页面不在前台就停。 */
    private int ticks = 0;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            NodeService.refresh();
            render();
            ticks += 1;
            ticker.postDelayed(this, ticks < 10 ? 500 : 15000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        networkId = getIntent().getStringExtra(EXTRA_NETWORK);
        peers = new PeerStore(this);
        setContentView(build());
        if (!NodeService.isCurrent(networkId)) enter();
    }

    @Override
    protected void onResume() {
        super.onResume();
        ticks = 0;
        ticker.removeCallbacks(poll);
        ticker.post(poll);
    }

    @Override
    protected void onPause() {
        ticker.removeCallbacks(poll);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        ticker.removeCallbacks(poll);
        super.onDestroy();
    }

    View build() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Ui.BG);
        Bars.pad(page, dp(20), dp(16), dp(20), dp(12));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = new TextView(this);
        back.setText("‹");
        back.setTextSize(28);
        back.setTextColor(Ui.ACCENT);
        back.setPadding(0, 0, dp(14), 0);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        bar.addView(back);
        bar.addView(Ui.h1(this, getIntent().getStringExtra(EXTRA_LABEL)));
        page.addView(bar);

        status = Ui.mono(this, "", Ui.SUB, 12);
        LinearLayout nameRow = Ui.keyRow(this, "NAME", "—", Ui.TEXT);
        nameText = (TextView) nameRow.getChildAt(1);
        LinearLayout addrRow = Ui.keyRow(this, "ADDR", "—", Ui.TEXT);
        addrText = (TextView) addrRow.getChildAt(1);
        LinearLayout statusCard = Ui.infoCard(this);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setPadding(dp(14), dp(9), dp(14), dp(9));
        nameRow.setPadding(0, dp(2), 0, dp(2));
        addrRow.setPadding(0, dp(2), 0, dp(2));
        statusDot = Ui.dot(this, Ui.FAINT);
        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srLp.bottomMargin = dp(2);
        statusRow.setLayoutParams(srLp);
        statusRow.addView(statusDot);
        statusRow.addView(status);
        statusCard.addView(statusRow);
        statusCard.addView(nameRow);
        statusCard.addView(addrRow);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scLp.topMargin = dp(18);
        scLp.bottomMargin = dp(10);
        statusCard.setLayoutParams(scLp);
        page.addView(statusCard);

        list = new ListView(this);
        list.setDivider(new ColorDrawable(0x00000000));
        list.setDividerHeight(dp(10));
        list.setPadding(0, dp(4), 0, dp(10));
        list.setClipToPadding(false);
        list.setAdapter(new Adapter());
        final RefreshPane pane = new RefreshPane(this, list);
        pane.setOnPull(new Runnable() {
            @Override
            public void run() {
                NodeService.refresh();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        render();
                    }
                });
            }
        });
        page.addView(pane, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        return page;
    }

    void enter() {
        Intent intent = new Intent(this, NodeService.class);
        intent.setAction(NodeService.ACTION_START);
        intent.putExtra(NodeService.EXTRA_NETWORK, networkId);
        startService(intent);
    }

    void open(PeerList.Node node) {
        Intent intent = new Intent(this, NodeService.class);
        intent.setAction(NodeService.ACTION_START);
        intent.putExtra(NodeService.EXTRA_NETWORK, networkId);
        intent.putExtra(NodeService.EXTRA_TARGET_NAME, node.name);
        intent.putExtra(NodeService.EXTRA_TARGET_VIP, node.vip);
        startService(intent);

        Intent shell = new Intent(this, ShellActivity.class);
        shell.putExtra(ShellActivity.EXTRA_NETWORK, networkId);
        shell.putExtra(ShellActivity.EXTRA_NAME, node.name);
        startActivity(shell);
    }

    /** 手动改动备注/置顶后强制重排刷新（轮询的集合比对不会因名称变化而触发）。 */
    void refresh() {
        shown.clear();
        shown.addAll(orderPinned(NodeService.nodes()));
        ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
        list.setVisibility(shown.isEmpty() ? View.GONE : View.VISIBLE);
    }

    void askNode(final PeerList.Node node) {
        final String key = PeerStore.key(node);
        boolean pinned = peers.isPinned(key);
        String title = peers.noteOf(key);
        if (title.isEmpty()) title = node.shortName();
        String[] actions = pinned ? new String[]{"备注", "取消置顶"} : new String[]{"备注", "置顶"};
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(actions, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        if (which == 0) {
                            renameNode(node);
                            return;
                        }
                        peers.togglePin(key);
                        refresh();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    void renameNode(final PeerList.Node node) {
        final String key = PeerStore.key(node);
        EditText input = new EditText(this);
        input.setText(peers.noteOf(key));
        input.setHint("留空就用节点名");
        new AlertDialog.Builder(this)
                .setTitle("备注")
                .setView(input)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        peers.setNote(key, input.getText().toString());
                        refresh();
                    }
                })
                .show();
    }

    void render() {
        boolean current = NodeService.isCurrent(networkId);
        boolean failed = !NodeService.error.isEmpty();
        Ui.tintDot(statusDot, failed ? Ui.BAD : current ? Ui.OK : Ui.FAINT);
        if (!current) {
            status.setText(NodeService.error.isEmpty() ? "正在入网…" : NodeService.error);
            status.setTextColor(failed ? Ui.BAD : Ui.SUB);
        } else {
            // 列表页只表达本机在网状态；"已接到某节点"是进会话后的转发就绪态，留给会话页，不在顶部显示。
            status.setText("运行中");
            status.setTextColor(Ui.SUB);
        }
        addrText.setText(NodeService.vip.isEmpty() ? "—" : NodeService.vip);
        nameText.setText(localLabel(NodeService.localName));
        List<PeerList.Node> fresh = orderPinned(NodeService.nodes());
        if (fresh.size() != shown.size() || !sameSet(fresh)) {
            shown.clear();
            shown.addAll(fresh);
            ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
        }
        list.setVisibility(shown.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /** 置顶节点排在最前，按置顶先后；其余保持内核表原顺序。 */
    List<PeerList.Node> orderPinned(List<PeerList.Node> fresh) {
        List<String> pinned = peers.pinnedKeys();
        List<PeerList.Node> out = new ArrayList<PeerList.Node>();
        for (String key : pinned) {
            for (PeerList.Node node : fresh) {
                if (key.equals(PeerStore.key(node))) {
                    out.add(node);
                    break;
                }
            }
        }
        for (PeerList.Node node : fresh) {
            if (!pinned.contains(PeerStore.key(node))) out.add(node);
        }
        return out;
    }

    boolean sameSet(List<PeerList.Node> fresh) {
        java.util.Set<String> before = new java.util.HashSet<String>();
        for (PeerList.Node node : shown) before.add(node.vip);
        for (PeerList.Node node : fresh) {
            if (!before.contains(node.vip)) return false;
        }
        return true;
    }

    int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /** 本机名 v2507a@mobile 显示为 v2507a（手机）。 */
    static String localLabel(String full) {
        if (full == null || full.isEmpty()) return "—";
        int at = full.lastIndexOf('@');
        if (at < 0) return full;
        String kind = full.substring(at + 1);
        String label = "desktop".equals(kind) ? "电脑" : "mobile".equals(kind) ? "手机" : kind;
        return full.substring(0, at) + "（" + label + "）";
    }

    class Adapter extends BaseAdapter {
        @Override
        public int getCount() {
            return shown.size();
        }

        @Override
        public Object getItem(int position) {
            return shown.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View recycle, ViewGroup parent) {
            final PeerList.Node node = shown.get(position);
            final String key = PeerStore.key(node);
            final boolean pinned = peers.isPinned(key);
            FrameLayout row = Ui.cardFrame(NetworkActivity.this);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            row.setLayoutParams(rowLp);

            LinearLayout left = new LinearLayout(NetworkActivity.this);
            left.setOrientation(LinearLayout.VERTICAL);

            LinearLayout top = new LinearLayout(NetworkActivity.this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);

            String note = peers.noteOf(key);
            String title = note.isEmpty() ? node.shortName() : note;
            TextView name = Ui.body(NetworkActivity.this, title, Ui.TEXT);
            name.setTextSize(16);
            name.setTypeface(Typeface.DEFAULT_BOLD);
            top.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            String kind = node.kind();
            int chipColor = "desktop".equals(kind) ? Ui.ACCENT : Ui.OK;
            TextView kindChip = Ui.chip(NetworkActivity.this, node.label(), chipColor);
            LinearLayout.LayoutParams kindLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            kindLp.leftMargin = dp(8);
            kindChip.setLayoutParams(kindLp);
            top.addView(kindChip);
            if (pinned) {
                TextView pinChip = Ui.chip(NetworkActivity.this, "置顶", Ui.ACCENT);
                LinearLayout.LayoutParams pinLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                pinLp.leftMargin = dp(6);
                pinChip.setLayoutParams(pinLp);
                top.addView(pinChip);
            }
            TextView go = Ui.body(NetworkActivity.this, "进入", Ui.ACCENT);
            go.setTextSize(14);
            go.setTypeface(Typeface.DEFAULT_BOLD);
            LinearLayout.LayoutParams goLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            goLp.leftMargin = dp(10);
            go.setLayoutParams(goLp);
            top.addView(go);
            left.addView(top);

            left.addView(Ui.keyRow(NetworkActivity.this, "HOST", node.shortName(), Ui.TEXT));
            left.addView(Ui.keyRow(NetworkActivity.this, "ADDRESS", node.vip, Ui.TEXT));
            left.addView(Ui.keyRow(NetworkActivity.this, "RTT",
                    node.latency >= 0 ? node.latency + " ms" : "—", Ui.TEXT));
            row.addView(left, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // 更多按钮叠加在右下角，不占顶部行宽度；固定见方贴底，不被拉伸。
            FrameLayout.LayoutParams moreLp = new FrameLayout.LayoutParams(
                    dp(44), dp(44), Gravity.BOTTOM | Gravity.RIGHT);
            row.addView(Ui.moreButton(NetworkActivity.this, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    askNode(node);
                }
            }), moreLp);

            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    open(node);
                }
            });
            return row;
        }
    }
}
