package com.dsh.peers;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.List;

/** 壳：把所选节点的网页装进 WebView，顶上这栏是本 App 自己的，跟网页无关。 */
public class ShellActivity extends Activity {

    public static final String EXTRA_NETWORK = "network";
    public static final String EXTRA_NAME = "name";

    private WebView web;
    private TextView veil;
    private TextView nodeName;
    private String networkId = "";
    private String label = "";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean gone = false;
    private int loading = 0;
    private boolean refused = false;
    private PopupWindow openPopup;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        networkId = getIntent().getStringExtra(EXTRA_NETWORK);
        label = getIntent().getStringExtra(EXTRA_NAME);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);

        page.addView(bar(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        View line = new View(this);
        line.setBackgroundColor(0xFFEEEEEE);
        page.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        FrameLayout body = new FrameLayout(this);
        body.setBackgroundColor(Color.WHITE);
        web = new WebView(this);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setSupportZoom(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                hideVeil();
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse error) {
                // 老版本节点没有页面通道，整页只会回一句 401，别把这句话直接摊给用户。
                if (request.isForMainFrame() && error.getStatusCode() == 401) showRefused();
            }
        });
        body.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        veil = new TextView(this);
        veil.setTextSize(14);
        veil.setTextColor(0xFF666666);
        veil.setGravity(Gravity.CENTER);
        veil.setBackgroundColor(Color.WHITE);
        body.addView(veil, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        page.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        Bars.pad(page, 0, 0, 0, 0);
        setContentView(page);

        showName();
        load();
    }

    void showName() {
        nodeName.setText(label + " ▾");
    }

    /** 顶部操作栏：回节点列表、切节点、回网络列表。 */
    View bar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Color.WHITE);

        TextView back = new TextView(this);
        back.setText("‹");
        back.setTextSize(24);
        back.setTextColor(0xFF2F6BFF);
        back.setPadding(dp(16), dp(10), dp(10), dp(10));
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        bar.addView(back);

        nodeName = new TextView(this);
        nodeName.setTextSize(15);
        nodeName.setTextColor(0xFF111111);
        nodeName.setGravity(Gravity.CENTER_VERTICAL);
        nodeName.setEllipsize(android.text.TextUtils.TruncateAt.END);
        nodeName.setMaxLines(1);
        nodeName.setPadding(dp(4), dp(10), dp(4), dp(10));
        nodeName.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchMenu(v);
            }
        });
        bar.addView(nodeName, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        TextView home = new TextView(this);
        home.setText("切换网络 ›");
        home.setTextSize(13);
        home.setTextColor(0xFF2F6BFF);
        home.setPadding(dp(10), dp(10), dp(18), dp(10));
        home.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                goNetworks();
            }
        });
        bar.addView(home);
        return bar;
    }

    void goNetworks() {
        android.content.Intent intent = new android.content.Intent(this, MainActivity.class);
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
        finish();
    }

    /** 点名字弹出节点下拉，就地换节点，不离开这一页。 */
    void switchMenu(View anchor) {
        final List<PeerList.Node> nodes = NodeService.nodes();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Color.WHITE);
        box.setPadding(dp(6), dp(6), dp(6), dp(6));

        TextView head = new TextView(this);
        head.setText("切换到");
        head.setTextSize(11);
        head.setTextColor(0xFF9A9A9A);
        head.setPadding(dp(12), dp(6), dp(12), dp(6));
        box.addView(head);

        for (int i = 0; i < nodes.size(); i++) {
            final PeerList.Node node = nodes.get(i);
            final boolean current = node.name.equals(label);
            TextView row = new TextView(this);
            row.setText(node.name);
            row.setTextSize(15);
            row.setTextColor(current ? 0xFF2F6BFF : 0xFF333333);
            row.setMaxLines(1);
            row.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.setPadding(dp(12), dp(11), dp(12), dp(11));
            row.setBackgroundColor(current ? 0xFFF1F3F7 : Color.WHITE);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openPopup.dismiss();
                    if (!current) switchTo(node);
                }
            });
            box.addView(row);
        }
        if (nodes.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("这个网络里还没有别的节点");
            empty.setTextSize(13);
            empty.setTextColor(0xFF9A9A9A);
            empty.setPadding(dp(12), dp(10), dp(12), dp(10));
            box.addView(empty);
        }

        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        PopupWindow popup = new PopupWindow(scroll, dp(280), ViewGroup.LayoutParams.WRAP_CONTENT);
        popup.setBackgroundDrawable(new ColorDrawable(Color.WHITE));
        popup.setOutsideTouchable(true);
        popup.setElevation(dp(8));
        popup.showAsDropDown(anchor);
        openPopup = popup;
    }

    void switchTo(PeerList.Node node) {
        if (openPopup != null) openPopup.dismiss();
        openPopup = null;
        label = node.name;
        nodeName.setText(label);
        veil.setText("正在打开 " + label + "…");
        veil.setVisibility(View.VISIBLE);
        android.content.Intent intent = new android.content.Intent(this, NodeService.class);
        intent.setAction(NodeService.ACTION_START);
        intent.putExtra(NodeService.EXTRA_NETWORK, networkId);
        intent.putExtra(NodeService.EXTRA_TARGET_NAME, node.name);
        intent.putExtra(NodeService.EXTRA_TARGET_VIP, node.vip);
        startService(intent);
        load();
    }

    void load() {
        final String networkId = this.networkId;
        final String label = this.label;
        final int round = ++loading;
        refused = false;
        JSONObject network = NodeService.find(new NetworkStore(this).list(), networkId);
        if (network == null) {
            veil.setText("这个网络已经不在了");
            return;
        }
        final String token = ConnectionCode.gatewayToken(network.optString("secret"));
        final String ready = "已接到 " + label;
        veil.setText("正在打开 " + label + "…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                // 点节点会让内核带转发重启，等它走到「已接到」再加载，避免抢在转发起来之前。
                for (int i = 0; i < 120 && !gone && round == loading; i++) {
                    if (NodeService.isCurrent(networkId) && NodeService.stage.equals(ready)) {
                        final String url = "http://127.0.0.1:" + NodeCore.FORWARD_PORT + "/?token=" + token;
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                if (round == loading) web.loadUrl(url);
                            }
                        });
                        return;
                    }
                    try { Thread.sleep(300); } catch (InterruptedException stop) { return; }
                }
                if (round != loading) return;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        veil.setText(NodeService.error.isEmpty()
                                ? "连不上 " + label + "，退回去再试一次"
                                : NodeService.error);
                    }
                });
            }
        }, "shell-open").start();
    }

    void hideVeil() {
        if (refused) return;
        if (veil.getVisibility() == View.VISIBLE) veil.setVisibility(View.GONE);
    }

    /** 对端拒绝页面访问时替掉那句裸的 401。 */
    void showRefused() {
        refused = true;
        veil.setText("这个节点还没开放网页访问\n在节点上更新到最新版后再进");
        veil.setVisibility(View.VISIBLE);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        // 这一页就是干活的地方，返回键不让退，用顶栏那三个入口走。
        if (keyCode == KeyEvent.KEYCODE_BACK) return true;
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onDestroy() {
        gone = true;
        if (web != null) {
            web.stopLoading();
            web.destroy();
        }
        super.onDestroy();
    }

    int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
