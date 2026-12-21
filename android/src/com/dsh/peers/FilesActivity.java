package com.dsh.peers;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 远程文件目录浏览（原生列表）：目录/导航/面包屑/盘符在原生侧渲染，触摸由系统列表直接接管；
 * 文件预览仍交给 {@link ShellActivity} 的 WebView 预览壳（preview.html）。
 *
 * 数据直调 {@link FileBridge} 的复用 SFTP 连接，不经本地 HTTP 桥；列表/根信息走 Java，
 * 预览字节流（/fm/raw、/fm/office-pdf、/asset）仍由回环桥供 WebView。
 */
public class FilesActivity extends Activity {

    public static final String EXTRA_NETWORK = "network";
    public static final String EXTRA_NAME = "name";
    /** 预览文件的绝对路径与文件名，由列表页带给预览壳。 */
    public static final String EXTRA_PATH = "path";
    public static final String EXTRA_FILE = "file";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private PeerStore peers;

    private String networkId = "";
    private String label = "";
    private volatile boolean gone = false;
    private int round = 0;

    // 目录浏览状态：当前目录、上级、工作目录、平台与权限档。
    private String current = "/";
    private String currentParent = "";
    private String home = "";
    private String platform = "";
    private String access = "workspace";
    private final List<JSONObject> driveRoots = new ArrayList<JSONObject>();
    private final List<String> history = new ArrayList<String>();
    private int historyAt = -1;
    private boolean loading = false;
    private final List<JSONObject> entries = new ArrayList<JSONObject>();
    private boolean spinnerProgrammatic = false;

    private ListView list;
    private LinearLayout veilWrap;
    private TextView veilTitle;
    private TextView veilDetail;
    private TextView titleView;
    private TextView tagView;
    private TextView btnBack;
    private TextView btnForward;
    private TextView btnUp;
    private TextView btnHome;
    private Spinner driveSpinner;
    private LinearLayout crumbBox;
    private HorizontalScrollView crumbScroll;
    private TextView btnCopy;
    private TextView btnRefresh;
    private FilesAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        peers = new PeerStore(this);
        networkId = getIntent().getStringExtra(EXTRA_NETWORK);
        label = getIntent().getStringExtra(EXTRA_NAME);
        if (label == null) label = "";

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Ui.BG);

        page.addView(bar(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        page.addView(navRow(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        list = new ListView(this);
        list.setDivider(new android.graphics.drawable.ColorDrawable(0x00000000));
        list.setDividerHeight(0);
        list.setClipToPadding(false);
        adapter = new FilesAdapter();
        list.setAdapter(adapter);
        body.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        veilWrap = new LinearLayout(this);
        veilWrap.setOrientation(LinearLayout.VERTICAL);
        veilWrap.setGravity(Gravity.CENTER);
        veilWrap.setVisibility(View.GONE);
        veilTitle = Ui.body(this, "", Ui.TEXT);
        veilTitle.setGravity(Gravity.CENTER);
        veilDetail = Ui.body(this, "", Ui.FAINT);
        veilDetail.setTextSize(12);
        veilDetail.setGravity(Gravity.CENTER);
        veilDetail.setPadding(0, dp(6), 0, 0);
        veilWrap.addView(veilTitle);
        veilWrap.addView(veilDetail);
        body.addView(veilWrap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        page.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        Bars.pad(page, 0, 0, 0, 0);
        setContentView(page);

        titleView.setText(displayText(findNode(label)));
        waitReady();
    }

    /** 顶部栏：退出 + 节点名 + 权限标签。 */
    private View bar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Ui.PANEL);

        TextView exit = new TextView(this);
        exit.setText("‹ 退出");
        exit.setTextSize(15);
        exit.setTextColor(Ui.ACCENT);
        exit.setPadding(dp(16), dp(10), dp(10), dp(10));
        exit.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { finish(); }
        });
        bar.addView(exit);

        titleView = Ui.body(this, "", Ui.TEXT);
        titleView.setTextSize(15);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleView.setMaxLines(1);
        bar.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        tagView = Ui.chip(this, "", Ui.SUB);
        bar.addView(tagView);
        return bar;
    }

    /** 导航行：后退/前进/上级/回工作目录 + 盘符 + 面包屑 + 复制 + 刷新。 */
    private View navRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(Ui.PANEL);
        row.setPadding(dp(10), dp(4), dp(10), dp(8));

        btnBack = navButton("‹", new View.OnClickListener() {
            @Override public void onClick(View v) { goHistory(historyAt - 1); }
        });
        btnForward = navButton("›", new View.OnClickListener() {
            @Override public void onClick(View v) { goHistory(historyAt + 1); }
        });
        btnUp = navButton("↑", new View.OnClickListener() {
            @Override public void onClick(View v) { goUp(); }
        });
        btnHome = navButton("⌂", new View.OnClickListener() {
            @Override public void onClick(View v) { goHome(); }
        });
        row.addView(btnBack);
        row.addView(btnForward);
        row.addView(btnUp);
        row.addView(btnHome);

        driveSpinner = new Spinner(this, Spinner.MODE_DROPDOWN);
        driveSpinner.setVisibility(View.GONE);
        row.addView(driveSpinner, new LinearLayout.LayoutParams(dp(80),
                ViewGroup.LayoutParams.WRAP_CONTENT));

        crumbBox = new LinearLayout(this);
        crumbBox.setOrientation(LinearLayout.HORIZONTAL);
        crumbBox.setGravity(Gravity.CENTER_VERTICAL);
        crumbScroll = new HorizontalScrollView(this);
        crumbScroll.setHorizontalScrollBarEnabled(false);
        crumbScroll.setFillViewport(false);
        crumbScroll.addView(crumbBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(crumbScroll, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        btnCopy = new TextView(this);
        btnCopy.setText("⧉");
        btnCopy.setTextSize(15);
        btnCopy.setTextColor(Ui.SUB);
        btnCopy.setPadding(dp(8), dp(6), dp(6), dp(6));
        btnCopy.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { copyPath(); }
        });
        row.addView(btnCopy);

        btnRefresh = new TextView(this);
        btnRefresh.setText("刷新");
        btnRefresh.setTextSize(13);
        btnRefresh.setTextColor(Ui.SUB);
        btnRefresh.setPadding(dp(8), dp(6), dp(8), dp(6));
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { load(current); }
        });
        row.addView(btnRefresh);
        return row;
    }

    private TextView navButton(String glyph, View.OnClickListener listener) {
        TextView b = new TextView(this);
        b.setText(glyph);
        b.setTextSize(16);
        b.setGravity(Gravity.CENTER);
        b.setTextColor(Ui.TEXT);
        b.setPadding(dp(8), dp(6), dp(8), dp(6));
        b.setOnClickListener(listener);
        return b;
    }

    /** 等内核转发就绪（与 ShellActivity 同一 gate 口径），再拉根信息进首目录。 */
    private void waitReady() {
        final String ready = "已接到 " + label;
        final int myRound = ++round;
        new Thread(new Runnable() {
            @Override
            public void run() {
                int seen = NodeService.gateVersion;
                for (int i = 0; i < 120 && !gone && myRound == round; i++) {
                    if (NodeService.isCurrent(networkId) && NodeService.stage.equals(ready)) {
                        ui.post(new Runnable() {
                            @Override public void run() { enterRoots(); }
                        });
                        return;
                    }
                    try {
                        synchronized (NodeService.gate) {
                            if (NodeService.gateVersion == seen) NodeService.gate.wait(100);
                            seen = NodeService.gateVersion;
                        }
                    } catch (InterruptedException stop) { return; }
                }
                if (myRound == round) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            String msg = NodeService.error.isEmpty()
                                    ? "连不上 " + label + "，退回去再试一次" : NodeService.error;
                            showNotice("连不上这个节点", msg);
                        }
                    });
                }
            }
        }, "files-wait").start();
    }

    /** 后台拉对端元信息（权限档/平台/盘符/工作目录），失败兜底占位，不阻断浏览。 */
    private void enterRoots() {
        final int myRound = ++round;
        showNotice("正在打开 " + label + "…", "");
        new Thread(new Runnable() {
            @Override
            public void run() {
                FileBridge bridge = NodeService.activeBridge();
                if (bridge == null) {
                    ui.post(new Runnable() {
                        @Override public void run() { showNotice("文件桥还没就绪", "退回去再试一次"); }
                    });
                    return;
                }
                try {
                    JSONObject meta = bridge.meta();
                    access = meta.optString("access", "workspace");
                    if (!"readonly".equals(access) && !"full".equals(access)) access = "workspace";
                    platform = meta.optString("platform", "");
                    home = meta.optString("home", "");
                    driveRoots.clear();
                    JSONArray roots = meta.optJSONArray("roots");
                    if (roots != null) {
                        for (int i = 0; i < roots.length(); i++) {
                            JSONObject r = roots.optJSONObject(i);
                            if (r != null) driveRoots.add(r);
                        }
                    }
                    final String start = home.isEmpty() ? "/" : home;
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (myRound == round) load(start);
                        }
                    });
                } catch (Exception e) {
                    final String msg = String.valueOf(e.getMessage() == null ? e : e.getMessage());
                    ui.post(new Runnable() {
                        @Override public void run() { showNotice("连不上这个目录", msg); }
                    });
                }
            }
        }, "files-meta").start();
    }

    /** 列目录：后台直调桥，主线程刷新列表与导航态。 */
    private void load(final String path, final Integer at) {
        if (loading) return;
        loading = true;
        hideNotice();
        final FileBridge bridge = NodeService.activeBridge();
        if (bridge == null) {
            loading = false;
            showNotice("文件桥还没就绪", "退回去再试一次");
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    JSONArray arr = bridge.listEntries(path);
                    final List<JSONObject> list = new ArrayList<JSONObject>();
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject item = arr.optJSONObject(i);
                        if (item != null) list.add(item);
                    }
                    final String dir = FileBridge.normalize(path);
                    ui.post(new Runnable() {
                        @Override public void run() {
                            current = dir;
                            currentParent = FileBridge.parentOf(dir);
                            if (at != null) {
                                historyAt = at;
                            } else if (history.isEmpty() || historyAt < 0
                                    || historyAt >= history.size()
                                    || !current.equals(history.get(historyAt))) {
                                if (historyAt + 1 < history.size()) {
                                    history.subList(historyAt + 1, history.size()).clear();
                                }
                                history.add(current);
                                historyAt = history.size() - 1;
                            }
                            entries.clear();
                            entries.addAll(list);
                            loading = false;
                            render();
                        }
                    });
                } catch (Exception e) {
                    final String msg = String.valueOf(e.getMessage() == null ? e : e.getMessage());
                    ui.post(new Runnable() {
                        @Override public void run() {
                            loading = false;
                            showNotice("连不上这个目录", msg);
                        }
                    });
                }
            }
        }, "files-list").start();
    }

    private void load(String path) { load(path, null); }

    private void goHistory(int at) {
        if (at == historyAt || at < 0 || at >= history.size()) return;
        load(history.get(at), at);
    }

    private void goUp() {
        if (current.isEmpty() || "/".equals(current)) return;
        if ("full".equals(access) && current.matches("^[A-Za-z]:\\/?$")) return;
        if (currentParent.isEmpty()) return;
        load(currentParent);
    }

    private void goHome() {
        if (home.isEmpty() || current.equals(home)) return;
        load(home);
    }

    private boolean showDrivePicker() {
        return platform.startsWith("win") && "full".equals(access) && !driveRoots.isEmpty();
    }

    /** 当前路径最长匹配的盘符根，用于下拉默认选中。 */
    private String driveHere() {
        String here = "";
        String cur = current.replace('\\', '/');
        for (JSONObject root : driveRoots) {
            String p = root.optString("path", "").replace('\\', '/');
            if (!p.isEmpty() && cur.startsWith(p) && p.length() > here.length()) here = p;
        }
        return here;
    }

    private void render() {
        renderTag();
        renderNav();
        renderCrumb();
        if (entries.isEmpty()) {
            veilTitle.setText("这个目录是空的。");
            veilDetail.setText("");
            veilWrapVisible(true);
        } else {
            veilWrapVisible(false);
        }
        adapter.notifyDataSetChanged();
    }

    private void renderTag() {
        tagView.setText("readonly".equals(access) ? "仅可查看"
                : "full".equals(access) ? "完全权限" : "工作区内");
    }

    private void renderNav() {
        boolean atHome = !home.isEmpty() && current.equals(home);
        boolean atDriveRoot = current.matches("^[A-Za-z]:\\/?$");
        boolean canUp = !currentParent.isEmpty()
                && ("full".equals(access) ? !atDriveRoot : !atHome);
        setNav(btnBack, historyAt > 0);
        setNav(btnForward, historyAt >= 0 && historyAt < history.size() - 1);
        setNav(btnUp, canUp);
        setNav(btnHome, !home.isEmpty() && !atHome);

        boolean showDrive = showDrivePicker();
        driveSpinner.setVisibility(showDrive ? View.VISIBLE : View.GONE);
        if (showDrive) {
            List<String> labels = new ArrayList<String>();
            final String here = driveHere();
            int selected = 0;
            for (int i = 0; i < driveRoots.size(); i++) {
                JSONObject r = driveRoots.get(i);
                labels.add(r.optString("label", r.optString("path", "")));
                if (r.optString("path", "").equals(here)) selected = i;
            }
            driveSpinner.setOnItemSelectedListener(null);
            ArrayAdapter<String> adapter = new ArrayAdapter<String>(this,
                    android.R.layout.simple_spinner_dropdown_item, labels);
            driveSpinner.setDropDownWidth(dp(84));
            driveSpinner.setAdapter(adapter);
            spinnerProgrammatic = true;
            driveSpinner.setSelection(selected);
            driveSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                    if (spinnerProgrammatic) { spinnerProgrammatic = false; return; }
                    JSONObject root = driveRoots.get(position);
                    String target = root.optString("path");
                    if (!target.isEmpty() && !target.equals(current)) load(target);
                }
                @Override public void onNothingSelected(AdapterView<?> parent) { }
            });
        }
    }

    private void setNav(TextView btn, boolean enabled) {
        btn.setEnabled(enabled);
        btn.setTextColor(enabled ? Ui.TEXT : Ui.FAINT);
        btn.setAlpha(enabled ? 1f : 0.4f);
    }

    /** 面包屑层级栈：完全权限按绝对路径分段；其余以工作目录为根，只露相对层级。 */
    private List<Crumb> crumbStack() {
        String cur = normalizeP(current);
        List<Crumb> out = new ArrayList<Crumb>();
        if ("full".equals(access)) {
            String[] parts = cur.split("/");
            String t = "";
            for (int i = 0; i < parts.length; i++) {
                if (parts[i].isEmpty()) continue;
                t = i == 0 ? parts[i] : t + "/" + parts[i];
                String target = parts[i].matches("^[A-Za-z]:$") ? parts[i] + "/" : t;
                out.add(new Crumb(parts[i], target));
            }
            return out;
        }
        String hm = normalizeP(home);
        if (!hm.isEmpty() && (cur.equals(hm) || cur.startsWith(hm + "/"))) {
            String[] homeParts = hm.split("/");
            String homeLast = homeParts.length > 0 ? homeParts[homeParts.length - 1] : "/";
            out.add(new Crumb(homeLast.isEmpty() ? "/" : homeLast, hm));
            String rel = cur.substring(hm.length());
            String rt = hm;
            String[] relParts = rel.split("/");
            for (String part : relParts) {
                if (part.isEmpty()) continue;
                rt = rt + "/" + part;
                out.add(new Crumb(part, rt));
            }
            return out;
        }
        String[] parts = cur.split("/");
        String last = parts.length > 0 ? parts[parts.length - 1] : "/";
        out.add(new Crumb(last.isEmpty() ? "/" : last, cur.isEmpty() ? "/" : cur));
        return out;
    }

    private void renderCrumb() {
        crumbBox.removeAllViews();
        List<Crumb> items = crumbStack();
        if (items.isEmpty()) {
            TextView slash = Ui.body(this, "/", Ui.SUB);
            crumbBox.addView(slash);
            return;
        }
        for (int i = 0; i < items.size(); i++) {
            final Crumb item = items.get(i);
            boolean isLast = i == items.size() - 1;
            if (i > 0) {
                TextView sep = Ui.body(this, " / ", Ui.FAINT);
                crumbBox.addView(sep);
            }
            TextView el = new TextView(this);
            el.setText(item.label);
            el.setTextSize(13);
            el.setTextColor(isLast ? Ui.TEXT : Ui.SUB);
            el.setTypeface(isLast ? TypefaceBold() : TypefaceNormal());
            el.setMaxLines(1);
            el.setEllipsize(android.text.TextUtils.TruncateAt.END);
            if (!isLast) {
                el.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { load(item.target); }
                });
            }
            crumbBox.addView(el);
        }
        crumbScroll.post(new Runnable() {
            @Override public void run() {
                crumbScroll.fullScroll(View.FOCUS_LEFT);
            }
        });
    }

    private void copyPath() {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("path", current));
        Toast.makeText(this, "已复制路径", Toast.LENGTH_SHORT).show();
    }

    /** 文件点击：目录进入下级；文件跳 WebView 预览壳。 */
    private void openEntry(JSONObject item) {
        if (item.optBoolean("directory")) {
            load(item.optString("path"));
            return;
        }
        Intent i = new Intent(this, ShellActivity.class);
        i.putExtra(EXTRA_NETWORK, networkId);
        i.putExtra(EXTRA_NAME, label);
        i.putExtra(ShellActivity.EXTRA_MODE, "files");
        i.putExtra(EXTRA_PATH, item.optString("path"));
        i.putExtra(EXTRA_FILE, item.optString("name"));
        startActivity(i);
    }

    private void showNotice(String title, String detail) {
        veilTitle.setText(title);
        veilDetail.setText(detail == null ? "" : detail);
        veilWrapVisible(true);
    }

    private void hideNotice() {
        veilWrapVisible(false);
    }

    private void veilWrapVisible(boolean visible) {
        list.setVisibility(visible ? View.GONE : View.VISIBLE);
        veilWrap.setVisibility(visible ? View.VISIBLE : View.GONE);
        veilTitle.setVisibility(visible ? View.VISIBLE : View.GONE);
        veilDetail.setVisibility(visible && !veilDetail.getText().toString().isEmpty()
                ? View.VISIBLE : View.GONE);
    }

    private PeerList.Node findNode(String name) {
        for (PeerList.Node n : NodeService.nodes()) {
            if (n.name.equals(name)) return n;
        }
        return null;
    }

    private String displayText(PeerList.Node node) {
        if (node == null) return label;
        String note = peers.noteOf(PeerStore.key(node));
        if (note.isEmpty()) return node.shortName();
        return note + "（" + node.shortName() + "）";
    }

    private static String normalizeP(String p) {
        String v = p == null ? "" : p.replace('\\', '/');
        while (v.length() > 1 && v.endsWith("/")) v = v.substring(0, v.length() - 1);
        return v;
    }

    private static String formatBytes(long bytes) {
        if (bytes <= 0) return "";
        String[] units = { "B", "KB", "MB", "GB", "TB" };
        int at = 0;
        double left = bytes;
        while (left >= 1024 && at < units.length - 1) { left /= 1024; at++; }
        return at == 0 ? Math.round(left) + " B"
                : (left >= 100 ? Math.round(left) : String.format(Locale.ROOT, "%.1f", left)) + " " + units[at];
    }

    private static String formatTime(long ms) {
        if (ms <= 0) return "";
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT);
        return f.format(new Date(ms));
    }

    private static android.graphics.Typeface TypefaceBold() {
        return android.graphics.Typeface.DEFAULT_BOLD;
    }

    private static android.graphics.Typeface TypefaceNormal() {
        return android.graphics.Typeface.DEFAULT;
    }

    @Override
    public void onBackPressed() {
        finish();
    }

    @Override
    protected void onDestroy() {
        gone = true;
        super.onDestroy();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /** 目录/文件条目行。 */
    class FilesAdapter extends android.widget.BaseAdapter {
        @Override public int getCount() { return entries.size(); }
        @Override public Object getItem(int position) { return entries.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View recycle, ViewGroup parent) {
            final JSONObject item = entries.get(position);
            boolean dir = item.optBoolean("directory");

            LinearLayout row = new LinearLayout(FilesActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundColor(Ui.PANEL_2);
            row.setPadding(dp(14), dp(11), dp(14), dp(11));

            TextView glyph = new TextView(FilesActivity.this);
            glyph.setText(dir ? "▸" : "·");
            glyph.setTextSize(15);
            glyph.setTextColor(Ui.SUB);
            glyph.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(dp(18), ViewGroup.LayoutParams.WRAP_CONTENT);
            gLp.rightMargin = dp(10);
            row.addView(glyph, gLp);

            LinearLayout meta = new LinearLayout(FilesActivity.this);
            meta.setOrientation(LinearLayout.VERTICAL);

            TextView name = Ui.body(FilesActivity.this, item.optString("name"), Ui.TEXT);
            name.setTextSize(14);
            name.setMaxLines(1);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            meta.addView(name);

            List<String> bits = new ArrayList<String>();
            if (!dir) {
                String size = formatBytes(item.optLong("size", 0));
                if (!size.isEmpty()) bits.add(size);
            }
            String time = formatTime(item.optLong("mtime", 0));
            if (!time.isEmpty()) bits.add(time);
            if (!bits.isEmpty()) {
                TextView sub = Ui.body(FilesActivity.this, join(bits, " · "), Ui.FAINT);
                sub.setTextSize(12);
                meta.addView(sub);
            }
            row.addView(meta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openEntry(item); }
            });
            return row;
        }
    }

    private static String join(List<String> parts, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (sb.length() > 0) sb.append(sep);
            sb.append(p);
        }
        return sb.toString();
    }

    private static final class Crumb {
        final String label;
        final String target;
        Crumb(String label, String target) { this.label = label; this.target = target; }
    }
}
