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
    private TextView nodeName;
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

    /** 采集脚本：读 navigation + resource timing，序列化成 JSON 回传给 ResourceProbe 落盘。 */
    static final String PROBE_JS = "(function(){var p=function(e){return{name:e.name,type:e.initiatorType,start:Math.round(e.startTime),dur:Math.round(e.duration),transfer:e.transferSize||0,encoded:e.encodedBodySize||0,decoded:e.decodedBodySize||0}};var nav=performance.getEntriesByType('navigation').map(p);var res=performance.getEntriesByType('resource').map(p);window.__probe.report(JSON.stringify({url:location.href,count:res.length,nav:nav,resources:res}));})();";

    /** 接收页面回传的资源清单，写到 App 私有外部目录供 adb pull。 */
    final class ResourceProbe {
        @android.webkit.JavascriptInterface
        public void report(String json) {
            try {
                java.io.File dir = getExternalFilesDir(null);
                if (dir != null) {
                    java.io.FileWriter w = new java.io.FileWriter(new java.io.File(dir, "resources.json"));
                    w.write(json);
                    w.close();
                }
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        networkId = getIntent().getStringExtra(EXTRA_NETWORK);
        label = getIntent().getStringExtra(EXTRA_NAME);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Ui.BG);

        page.addView(bar(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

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
        // 静态 JS/CSS 走浏览器缓存，二次进入不再重复拉取。
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.addJavascriptInterface(new ResourceProbe(), "__probe");
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                perf("WebView 开始建连/请求");
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                perf("首屏 onPageFinished");
                try {
                    java.io.File dir = getExternalFilesDir(null);
                    if (dir != null) {
                        java.io.FileWriter w = new java.io.FileWriter(new java.io.File(dir, "infos.json"));
                        w.write(NodeService.rawInfos());
                        w.close();
                    }
                } catch (Exception ignored) {
                }
                view.evaluateJavascript(PROBE_JS, null);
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
        nodeName.setText(label + " ▾");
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

        nodeName = new TextView(this);
        nodeName.setTextSize(15);
        nodeName.setTextColor(Ui.TEXT);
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
            TextView row = new TextView(this);
            row.setText(node.name);
            row.setTextSize(15);
            row.setTextColor(current ? Ui.ACCENT : Ui.TEXT);
            row.setMaxLines(1);
            row.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.setPadding(dp(12), dp(11), dp(12), dp(11));
            row.setBackgroundColor(current ? Ui.PANEL_2 : Ui.PANEL);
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

        ScrollView scroll = new ScrollView(this);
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
