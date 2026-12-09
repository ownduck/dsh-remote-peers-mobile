package com.dsh.peers;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.net.Socket;

/** 壳：把所选节点的网页装进 WebView。 */
public class ShellActivity extends Activity {

    public static final String EXTRA_NETWORK = "network";
    public static final String EXTRA_NAME = "name";

    private WebView web;
    private TextView veil;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean gone = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String networkId = getIntent().getStringExtra(EXTRA_NETWORK);
        String label = getIntent().getStringExtra(EXTRA_NAME);

        FrameLayout page = new FrameLayout(this);
        page.setBackgroundColor(Color.WHITE);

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
        });
        page.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        veil = new TextView(this);
        veil.setText("正在打开 " + label + "…");
        veil.setTextSize(14);
        veil.setTextColor(0xFF666666);
        veil.setGravity(android.view.Gravity.CENTER);
        veil.setBackgroundColor(Color.WHITE);
        page.addView(veil, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(page);

        load(networkId, label);
    }

    void load(final String networkId, final String label) {
        JSONObject network = NodeService.find(new NetworkStore(this).list(), networkId);
        if (network == null) {
            veil.setText("这个网络已经不在了");
            return;
        }
        final String token = ConnectionCode.gatewayToken(network.optString("secret"));
        new Thread(new Runnable() {
            @Override
            public void run() {
                // 转发端口要等内核重启后才通，先守住再加载。
                for (int i = 0; i < 60 && !gone; i++) {
                    try {
                        Socket probe = new Socket("127.0.0.1", NodeCore.FORWARD_PORT);
                        probe.close();
                        final String url = "http://127.0.0.1:" + NodeCore.FORWARD_PORT + "/?token=" + token;
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                web.loadUrl(url);
                            }
                        });
                        return;
                    } catch (Exception e) {
                        try { Thread.sleep(400); } catch (InterruptedException stop) { return; }
                    }
                }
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
        if (veil.getVisibility() == View.VISIBLE) veil.setVisibility(View.GONE);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && web.canGoBack()) {
            web.goBack();
            return true;
        }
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
}
