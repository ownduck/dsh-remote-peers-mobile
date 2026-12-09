package com.dsh.peers;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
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
    private TextView status;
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
        page.setBackgroundColor(Color.WHITE);
        Bars.pad(page, dp(20), dp(16), dp(20), dp(12));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = new TextView(this);
        back.setText("‹");
        back.setTextSize(26);
        back.setTextColor(0xFF555555);
        back.setPadding(0, 0, dp(12), 0);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        bar.addView(back);

        TextView title = new TextView(this);
        title.setText(getIntent().getStringExtra(EXTRA_LABEL));
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFF111111);
        bar.addView(title);
        page.addView(bar);

        status = new TextView(this);
        status.setTextSize(12);
        status.setTextColor(0xFF8A8A8A);
        status.setPadding(0, dp(4), 0, dp(12));
        page.addView(status);

        list = new ListView(this);
        list.setDivider(null);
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

    void render() {
        if (!NodeService.isCurrent(networkId)) {
            status.setText(NodeService.error.isEmpty() ? "正在入网…" : NodeService.error);
        } else {
            status.setText(NodeService.stage + (NodeService.vip.isEmpty() ? "" : " · 本机 " + NodeService.vip));
        }
        List<PeerList.Node> fresh = NodeService.nodes();
        if (fresh.size() != shown.size() || !sameNames(fresh)) {
            shown.clear();
            shown.addAll(fresh);
            ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
        }
        list.setVisibility(shown.isEmpty() ? View.GONE : View.VISIBLE);
    }

    boolean sameNames(List<PeerList.Node> fresh) {
        for (int i = 0; i < fresh.size(); i++) {
            if (!fresh.get(i).vip.equals(shown.get(i).vip)) return false;
            if (fresh.get(i).latency != shown.get(i).latency) return false;
        }
        return true;
    }

    int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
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
            LinearLayout row = new LinearLayout(NetworkActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(14), 0, dp(14));

            LinearLayout text = new LinearLayout(NetworkActivity.this);
            text.setOrientation(LinearLayout.VERTICAL);
            TextView name = new TextView(NetworkActivity.this);
            name.setText(node.shortName());
            name.setTextSize(16);
            name.setTextColor(0xFF111111);
            text.addView(name);

            TextView sub = new TextView(NetworkActivity.this);
            sub.setText(node.label() + " · " + node.vip + (node.latency >= 0 ? " · " + node.latency + "ms" : ""));
            sub.setTextSize(12);
            sub.setTextColor(0xFF8A8A8A);
            sub.setPadding(0, dp(3), 0, 0);
            text.addView(sub);
            row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            TextView go = new TextView(NetworkActivity.this);
            go.setText("进入 ›");
            go.setTextSize(13);
            go.setTextColor(0xFF2F6BFF);
            row.addView(go);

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
