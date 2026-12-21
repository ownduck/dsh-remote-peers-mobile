package com.dsh.peers;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.database.Cursor;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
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
import android.widget.Toast;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.List;
import java.util.Locale;

/** 壳：把所选节点的网页装进 WebView，顶上这栏是本 App 自己的，跟网页无关。 */
public class ShellActivity extends Activity {

    public static final String EXTRA_NETWORK = "network";
    public static final String EXTRA_NAME = "name";
    public static final String EXTRA_MODE = "mode";

    private WebView web;
    private TextView veil;
    private LinearLayout titleBox;
    private TextView nodeName;
    private TextView titleChip;
    private PeerStore peers;
    private String networkId = "";
    private String label = "";
    private String mode = "session";
    /** watch：直连本地复现的观看页，横屏沉浸式；files：内置 SFTP 文件浏览页；session：进对端主应用会话页。 */
    private boolean watch;
    private boolean files;
    private LinearLayout expandRow;
    private TextView actionToggle;
    private boolean actionsOpen = false;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean gone = false;
    private int loading = 0;
    private boolean failed = false;
    private PopupWindow openPopup;

    /** 兜底注入：锁死 html/body/#root 高度与溢出，全局关闭过度滚动回弹（内部消息区自身的滚动不受影响）。 */
    static final String FIX_CSS_JS = "(function(){var css='html,body,#root{height:100vh!important;max-height:100vh!important;overflow:hidden!important}body>*,#root>*{max-height:100vh!important}*{overscroll-behavior:none!important}';var st=document.createElement('style');st.textContent=css;(document.head||document.documentElement).appendChild(st);})();";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        networkId = getIntent().getStringExtra(EXTRA_NETWORK);
        label = getIntent().getStringExtra(EXTRA_NAME);
        mode = getIntent().getStringExtra(EXTRA_MODE);
        if (mode == null || mode.isEmpty()) mode = "session";
        watch = "watch".equals(mode);
        files = "files".equals(mode);
        peers = new PeerStore(this);

        if (watch) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            applyImmersive();
        } else {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        }

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Ui.BG);

        if (!watch && !files) {
            page.addView(bar(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            page.addView(actionRow(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        FrameLayout body = new FrameLayout(this);
        body.setBackgroundColor(Color.WHITE);
        web = new WebView(this);
        // 网页自身一屏铺满、内部消息区自己滚：关掉 WebView 过度滚动回弹与常驻竖条，避免整页被轻微拖动。
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setVerticalScrollBarEnabled(false);
        // 文件/观看页不需要长按选文本：关掉原生长按手势，避免长按判定与纵向滚动起手竞争。
        if (files || watch) {
            web.setLongClickable(false);
        }
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setSupportZoom(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        // WebRTC 画面是静音自动播放，不等用户手势。
        settings.setMediaPlaybackRequiresUserGesture(false);
        // WebView 调试只在可调试构建里开，release 包自动关闭。
        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            WebView.setWebContentsDebuggingEnabled(true);
        }
        // 静态 JS/CSS 走浏览器缓存，二次进入不再重复拉取。
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void exit() { finish(); }
        }, "AppBridge");
        web.setWebChromeClient(new WebChromeClient());
        web.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent, String contentDisposition, String mimetype, long contentLength) {
                if (!files || url == null || !url.contains("/fm/raw")) return;
                String path = queryParam(url, "path");
                if (path.isEmpty()) return;
                String name = path.contains("/") ? path.substring(path.lastIndexOf('/') + 1) : path;
                downloadToPublic(path, sanitize(name));
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                if (!watch) view.evaluateJavascript(FIX_CSS_JS, null);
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

        if (!watch && !files) showName();
        load();
    }

    /** 沉浸式横屏：隐藏系统状态栏与导航条，观看页铺满。 */
    void applyImmersive() {
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (watch) applyImmersive();
        else setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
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

        actionToggle = new TextView(this);
        actionToggle.setText("操作  ▾");
        actionToggle.setTextSize(13);
        actionToggle.setTextColor(Ui.ACCENT);
        actionToggle.setPadding(dp(10), dp(10), dp(10), dp(10));
        actionToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleActions();
            }
        });
        bar.addView(actionToggle);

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

    /** 顶栏下方的操作展开行：观看 / 访问，默认收起。 */
    View actionRow() {
        expandRow = new LinearLayout(this);
        expandRow.setOrientation(LinearLayout.HORIZONTAL);
        expandRow.setBackgroundColor(Ui.PANEL);
        expandRow.setPadding(dp(16), dp(8), dp(16), dp(8));
        expandRow.setVisibility(View.GONE);

        TextView watch = actionPill("观看桌面", false);
        watch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                android.content.Intent i = new android.content.Intent(ShellActivity.this, ShellActivity.class);
                i.putExtra(EXTRA_NETWORK, networkId);
                i.putExtra(EXTRA_NAME, label);
                i.putExtra(EXTRA_MODE, "watch");
                startActivity(i);
                finish();
            }
        });
        TextView access = actionPill("访问文件", false);
        access.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                android.content.Intent f = new android.content.Intent(ShellActivity.this, FilesActivity.class);
                f.putExtra(FilesActivity.EXTRA_NETWORK, networkId);
                f.putExtra(FilesActivity.EXTRA_NAME, label);
                startActivity(f);
                finish();
            }
        });
        expandRow.addView(watch, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams accLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        accLp.leftMargin = dp(8);
        expandRow.addView(access, accLp);
        return expandRow;
    }

    void toggleActions() {
        actionsOpen = !actionsOpen;
        updateActions();
    }

    void updateActions() {
        expandRow.setVisibility(actionsOpen ? View.VISIBLE : View.GONE);
        actionToggle.setText(actionsOpen ? "操作  ▴" : "操作  ▾");
    }

    /** 远程操作展开后的大按钮：描边胶囊；禁用态灰边灰字。 */
    TextView actionPill(String text, boolean disabled) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(14);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setTextColor(disabled ? Ui.FAINT : Ui.ACCENT);
        GradientDrawable g = new GradientDrawable();
        g.setColor(0x00000000);
        g.setStroke(dp(1), disabled ? Ui.EDGE : Ui.ACCENT);
        g.setCornerRadius(dp(8));
        b.setBackground(g);
        b.setPadding(dp(12), dp(10), dp(12), dp(10));
        return b;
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
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                if (round != loading) return;
                                if (watch) {
                                    loadWatch(token);
                                } else if (files) {
                                    loadPreview(token);
                                } else {
                                    String url = "http://127.0.0.1:" + NodeCore.FORWARD_PORT + "/?token=" + token;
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

    /** watch 模式：直接加载 App 内置的观看页，不经过对端主应用。 */
    void loadWatch(String token) {
        String vip = NodeService.targetVip == null ? "" : NodeService.targetVip;
        String name = NodeService.targetName == null ? "" : NodeService.targetName;
        String display = displayText(findNode(label));
        String base = "http://127.0.0.1:" + NodeCore.FORWARD_PORT + "/watch.html?"
                + "token=" + enc(token) + "&vip=" + enc(vip) + "&name=" + enc(name)
                + "&display=" + enc(display);
        web.loadDataWithBaseURL(base, readAsset("watch.html"), "text/html", "UTF-8", "about:blank");
    }

    /** files 模式：纯预览壳，加载内置 preview.html，按 query 指定的文件经本地桥调 Java 侧封装。 */
    void loadPreview(String token) {
        String vip = NodeService.targetVip == null ? "" : NodeService.targetVip;
        String name = NodeService.targetName == null ? "" : NodeService.targetName;
        String display = displayText(findNode(label));
        String path = getIntent().getStringExtra(FilesActivity.EXTRA_PATH);
        String file = getIntent().getStringExtra(FilesActivity.EXTRA_FILE);
        String base = "http://127.0.0.1:" + NodeCore.BRIDGE_PORT + "/preview.html?"
                + "token=" + enc(token) + "&vip=" + enc(vip) + "&name=" + enc(name)
                + "&display=" + enc(display) + "&path=" + enc(path) + "&file=" + enc(file);
        web.loadDataWithBaseURL(base, readAsset("preview.html"), "text/html", "UTF-8", "about:blank");
    }

    static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return ""; }
    }

    /** files 模式下载：经本地桥复用 SFTP 连接，写入公共 Download 集合，系统下载管理器/文件管理器可见。 */
    void downloadToPublic(String path, String name) {
        final String mime = mimeOf(name);
        new Thread(new Runnable() {
            @Override
            public void run() {
                InputStream in = null;
                OutputStream out = null;
                Uri saved = null;
                try {
                    FileBridge b = NodeService.activeBridge();
                    if (b == null) throw new Exception("文件桥还没就绪");
                    deleteExistingDownload(name);
                    in = b.openDownload(path);
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, name);
                    values.put(MediaStore.Downloads.MIME_TYPE, mime);
                    values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    saved = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (saved == null) throw new Exception("建不了下载条目");
                    out = getContentResolver().openOutputStream(saved);
                    if (out == null) throw new Exception("写不了下载文件");
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    out.flush();
                    final Uri savedUri = saved;
                    final String savedName = name;
                    ui.post(new Runnable() {
                        @Override
                        public void run() { openWithSystem(savedUri, mime, savedName); }
                    });
                } catch (Exception e) {
                    // 半成品条目清掉，避免下载目录留下空壳。
                    if (saved != null) {
                        try { getContentResolver().delete(saved, null, null); } catch (Exception ignored) { }
                    }
                    final String msg = String.valueOf(e.getMessage() == null ? e : e.getMessage());
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            Toast.makeText(ShellActivity.this, "下载失败：" + msg, Toast.LENGTH_LONG).show();
                        }
                    });
                } finally {
                    try { if (out != null) out.close(); } catch (Exception ignored) { }
                    try { if (in != null) in.close(); } catch (Exception ignored) { }
                }
            }
        }, "fm-download").start();
    }

    /** 同名覆盖：删掉下载目录里已有的同名条目，避免重复下载留下 (1)/(2) 副本。 */
    private void deleteExistingDownload(String name) {
        android.content.ContentResolver resolver = getContentResolver();
        try (Cursor c = resolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{ MediaStore.Downloads._ID },
                MediaStore.Downloads.DISPLAY_NAME + " = ?",
                new String[]{ name }, null)) {
            if (c == null) return;
            while (c.moveToNext()) {
                long id = c.getLong(0);
                try {
                    resolver.delete(ContentUris.withAppendedId(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI, id), null, null);
                } catch (Exception ignored) { }
            }
        }
    }

    /** 写完弹系统选择器交给对应应用打开；无可处理应用时提示已落到下载目录。 */
    void openWithSystem(Uri uri, String mime, String name) {
        Toast.makeText(this, "已保存：" + name, Toast.LENGTH_LONG).show();
        android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_VIEW);
        intent.setDataAndType(uri, mime);
        intent.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(android.content.Intent.createChooser(intent, "打开方式"));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "没有可打开「" + name + "」的应用，文件已保存到下载目录", Toast.LENGTH_LONG).show();
        }
    }

    /** 扩展名 → MIME；归档/未知类型交系统按通用类型兜底。 */
    static String mimeOf(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".pdf")) return "application/pdf";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".bmp")) return "image/bmp";
        if (n.endsWith(".svg")) return "image/svg+xml";
        if (n.endsWith(".mp4")) return "video/mp4";
        if (n.endsWith(".webm")) return "video/webm";
        if (n.endsWith(".ogv")) return "video/ogg";
        if (n.endsWith(".mov")) return "video/quicktime";
        if (n.endsWith(".m4v")) return "video/x-m4v";
        if (n.endsWith(".mkv")) return "video/x-matroska";
        if (n.endsWith(".avi")) return "video/x-msvideo";
        if (n.endsWith(".mp3")) return "audio/mpeg";
        if (n.endsWith(".wav")) return "audio/wav";
        if (n.endsWith(".m4a")) return "audio/mp4";
        if (n.endsWith(".flac")) return "audio/flac";
        if (n.endsWith(".ogg") || n.endsWith(".oga")) return "audio/ogg";
        if (n.endsWith(".aac")) return "audio/aac";
        if (n.endsWith(".opus")) return "audio/ogg";
        if (n.endsWith(".doc")) return "application/msword";
        if (n.endsWith(".docx")) return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        if (n.endsWith(".ppt")) return "application/vnd.ms-powerpoint";
        if (n.endsWith(".pptx")) return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
        if (n.endsWith(".xls")) return "application/vnd.ms-excel";
        if (n.endsWith(".xlsx")) return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        if (n.endsWith(".csv")) return "text/csv";
        if (n.endsWith(".txt") || n.endsWith(".log") || n.endsWith(".ini") || n.endsWith(".conf")) return "text/plain";
        if (n.endsWith(".html") || n.endsWith(".htm")) return "text/html";
        if (n.endsWith(".md")) return "text/markdown";
        if (n.endsWith(".zip")) return "application/zip";
        if (n.endsWith(".rar")) return "application/x-rar-compressed";
        if (n.endsWith(".7z")) return "application/x-7z-compressed";
        if (n.endsWith(".tar")) return "application/x-tar";
        if (n.endsWith(".gz")) return "application/gzip";
        return "*/*";
    }

    static String queryParam(String url, String key) {
        int q = url.indexOf('?');
        if (q < 0) return "";
        for (String part : url.substring(q + 1).split("&")) {
            int eq = part.indexOf('=');
            if (eq < 0 || !part.substring(0, eq).equals(key)) continue;
            try { return URLDecoder.decode(part.substring(eq + 1), "UTF-8"); }
            catch (Exception ignored) { return ""; }
        }
        return "";
    }

    /** 文件名去掉文件系统非法字符，空名兜底。 */
    static String sanitize(String name) {
        String cleaned = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        return cleaned.isEmpty() ? "下载文件" : cleaned;
    }

    String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            byte[] buf = new byte[in.available()];
            int n = in.read(buf);
            return new String(buf, 0, n, "UTF-8");
        } catch (Exception e) {
            return "<body style=\"background:#0f1115;color:#fff\">观看页资源缺失</body>";
        }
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
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            // 观看/文件页只结束本页：文件预览回上一层文件列表，观看回节点列表；会话页由顶栏入口退出。
            if (watch || files) finish();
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

    int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
