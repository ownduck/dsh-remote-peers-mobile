package com.dsh.peers;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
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
    private LinearLayout titleBox;
    private TextView nodeName;
    private TextView titleChip;
    private PeerStore peers;
    private String networkId = "";
    private String label = "";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean gone = false;
    private int loading = 0;
    private boolean failed = false;
    private PopupWindow openPopup;
    /** 性能打点：以每次 load() 起点为 0，记录各阶段相对毫秒。 */
    private long perfT0;

    void perf(String label) {
        long t = SystemClock.elapsedRealtime() - perfT0;
        android.util.Log.i("PeersPerf", label + "  t=" + t + "ms");
        // 部分国产 ROM 不向 logcat 输出非 debuggable 应用的日志，额外落一份到 App 私有外部目录，adb 可直接 pull。
        try {
            java.io.File dir = getExternalFilesDir(null);
            if (dir != null) {
                java.io.FileWriter w = new java.io.FileWriter(new java.io.File(dir, "perf.log"), true);
                w.write(System.currentTimeMillis() + "  " + label + "  t=" + t + "ms\n");
                w.close();
            }
        } catch (Exception ignored) {
        }
    }

    /** 兜底注入：锁死 html/body/#root 高度与溢出，全局关闭过度滚动回弹（内部消息区自身的滚动不受影响）。 */
    static final String FIX_CSS_JS = "(function(){var css='html,body,#root{height:100vh!important;max-height:100vh!important;overflow:hidden!important}body>*,#root>*{max-height:100vh!important}*{overscroll-behavior:none!important}';var st=document.createElement('style');st.textContent=css;(document.head||document.documentElement).appendChild(st);})();";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        networkId = getIntent().getStringExtra(EXTRA_NETWORK);
        label = getIntent().getStringExtra(EXTRA_NAME);
        peers = new PeerStore(this);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Ui.BG);

        page.addView(bar(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout body = new FrameLayout(this);
        body.setBackgroundColor(Color.WHITE);
        web = new WebView(this);
        // 网页自身一屏铺满、内部消息区自己滚：关掉 WebView 过度滚动回弹与常驻竖条，避免整页被轻微拖动。
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setVerticalScrollBarEnabled(false);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setSupportZoom(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        // 静态 JS/CSS 走浏览器缓存，二次进入不再重复拉取。
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                perf("WebView 开始建连/请求");
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                perf("首屏 onPageFinished");
                view.evaluateJavascript(FIX_CSS_JS, null);
                try {
                    java.io.File dir = getExternalFilesDir(null);
                    if (dir != null) {
                        java.io.FileWriter w = new java.io.FileWriter(new java.io.File(dir, "infos.json"));
                        w.write(NodeService.rawInfos());
                        w.close();
                    }
                } catch (Exception ignored) {
                }
                hideVeil();
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse error) {
                if (request.isForMainFrame() && error.getStatusCode() >= 400) showFailed(error.getStatusCode());
            }
        });
        body.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        veil = new TextView(this);
        veil.setTextSize(14);
        veil.setTextColor(Ui.SUB);
        veil.setGravity(Gravity.CENTER);
        veil.setBackgroundColor(Ui.BG);
        body.addView(veil, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        page.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        Bars.pad(page, 0, 0, 0, 0);
        setContentView(page);

        showName();
        load();
    }

    void showName() {
        PeerList.Node node = findNode(label);
        nodeName.setText(displayText(node) + " ▾");
        titleBox.removeView(titleChip);
        if (node != null) {
            titleChip = Ui.chip(this, node.label(), chipColor(node));
            titleBox.addView(titleChip);
        }
    }

    /** 按 hostname 全名在内核节点表里找当前节点。 */
    PeerList.Node findNode(String name) {
        List<PeerList.Node> nodes = NodeService.nodes();
        for (PeerList.Node n : nodes) {
            if (n.name.equals(name)) return n;
        }
        return null;
    }

    /** 备注优先；无备注用短名。有备注时括号附上短主机名。 */
    String displayText(PeerList.Node node) {
        if (node == null) return label;
        String note = peers.noteOf(PeerStore.key(node));
        if (note.isEmpty()) return node.shortName();
        return note + "（" + node.shortName() + "）";
    }

    int chipColor(PeerList.Node node) {
        return "desktop".equals(node.kind()) ? Ui.ACCENT : Ui.OK;
    }

    /** 顶部操作栏：回节点列表、切节点、回网络列表。 */
    View bar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Ui.PANEL);

        TextView back = new TextView(this);
        back.setText("‹");
        back.setTextSize(24);
        back.setTextColor(Ui.ACCENT);
        back.setPadding(dp(16), dp(10), dp(10), dp(10));
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        bar.addView(back);

        titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.HORIZONTAL);
        titleBox.setGravity(Gravity.CENTER_VERTICAL);
        titleBox.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchMenu(v);
            }
        });

        nodeName = new TextView(this);
        nodeName.setTextSize(15);
        nodeName.setTextColor(Ui.TEXT);
        nodeName.setGravity(Gravity.CENTER_VERTICAL);
        nodeName.setEllipsize(android.text.TextUtils.TruncateAt.END);
        nodeName.setMaxLines(1);
        nodeName.setPadding(dp(4), dp(10), dp(4), dp(10));
        titleBox.addView(nodeName, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        bar.addView(titleBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        TextView home = new TextView(this);
        home.setText("切换网络 ›");
        home.setTextSize(13);
        home.setTextColor(Ui.ACCENT);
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
        box.setBackgroundColor(Ui.PANEL);
        box.setPadding(dp(6), dp(6), dp(6), dp(6));

        TextView head = new TextView(this);
        head.setText("切换到");
        head.setTextSize(11);
        head.setTextColor(Ui.FAINT);
        head.setPadding(dp(12), dp(6), dp(12), dp(6));
        box.addView(head);

        for (int i = 0; i < nodes.size(); i++) {
            final PeerList.Node node = nodes.get(i);
            final boolean current = node.name.equals(label);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(11), dp(12), dp(11));
            row.setBackgroundColor(current ? Ui.PANEL_2 : Ui.PANEL);

            TextView t = new TextView(this);
            t.setText(displayText(node));
            t.setTextSize(15);
            t.setTextColor(current ? Ui.ACCENT : Ui.TEXT);
            t.setMaxLines(1);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            row.addView(Ui.chip(ShellActivity.this, node.label(), chipColor(node)));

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
            empty.setTextColor(Ui.SUB);
            empty.setPadding(dp(12), dp(10), dp(12), dp(10));
            box.addView(empty);
        }

        /* 清单超高时按屏幕高度钳制，超出在弹窗内滚动，避免底部被屏幕/系统栏挡住。 */
        int maxPopupHeight = getResources().getDisplayMetrics().heightPixels - dp(120);
        ScrollView scroll = new ScrollView(this) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                super.onMeasure(widthMeasureSpec,
                        android.view.View.MeasureSpec.makeMeasureSpec(maxPopupHeight, android.view.View.MeasureSpec.AT_MOST));
                setMeasuredDimension(getMeasuredWidth(), Math.min(getMeasuredHeight(), maxPopupHeight));
            }
        };
        scroll.addView(box);
        PopupWindow popup = new PopupWindow(scroll, dp(280), ViewGroup.LayoutParams.WRAP_CONTENT);
        popup.setBackgroundDrawable(new ColorDrawable(Ui.PANEL));
        popup.setOutsideTouchable(true);
        popup.setElevation(dp(8));
        popup.showAsDropDown(anchor);
        openPopup = popup;
    }

    void switchTo(PeerList.Node node) {
        if (openPopup != null) openPopup.dismiss();
        openPopup = null;
        label = node.name;
        showName();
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
        perfT0 = SystemClock.elapsedRealtime();
        perf("load 起点");
        final String networkId = this.networkId;
        final String label = this.label;
        final int round = ++loading;
        failed = false;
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
                // 内核常驻，点节点只动态加转发；等 gate 唤醒且走到「已接到」再加载，避免抢在转发起来之前。
                int seen = NodeService.gateVersion;
                for (int i = 0; i < 120 && !gone && round == loading; i++) {
                    if (NodeService.isCurrent(networkId) && NodeService.stage.equals(ready)) {
                        perf("转发就绪");
                        final String url = "http://127.0.0.1:" + NodeCore.FORWARD_PORT + "/?token=" + token;
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                if (round == loading) {
                                    perf("发起 loadUrl");
                                    web.loadUrl(url);
                                }
                            }
                        });
                        return;
                    }
                    try {
                        synchronized (NodeService.gate) {
                            if (NodeService.gateVersion == seen) NodeService.gate.wait(100);
                            seen = NodeService.gateVersion;
                        }
                    } catch (InterruptedException stop) {
                        return;
                    }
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
        if (failed) return;
        if (veil.getVisibility() == View.VISIBLE) veil.setVisibility(View.GONE);
    }

    /** 整页打不开时只报一句连不上和状态码。 */
    void showFailed(int status) {
        failed = true;
        veil.setText("连不上这个节点（" + status + "）");
        veil.setTextColor(Ui.BAD);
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
