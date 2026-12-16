package com.dsh.peers;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 浅钢底 + 钢蓝主色。颜色集中在这里，页面不自己取色；只保留有意义的数据与状态，不堆装饰线。
 */
public final class Ui {

    /** 页面冷灰底。 */
    public static final int BG = 0xFFD8DEE4;
    /** 白钢面板。 */
    public static final int PANEL = 0xFFF4F6F7;
    public static final int PANEL_2 = 0xFFE9EDF0;
    public static final int EDGE = 0xFFB6C1C9;
    public static final int LINE = 0xFFC4CED5;
    public static final int TEXT = 0xFF222A30;
    public static final int SUB = 0xFF55636C;
    public static final int FAINT = 0xFF8A969E;
    /** 主色：钢蓝，用于按钮、链接、强调。 */
    public static final int ACCENT = 0xFF35689B;
    public static final int ACCENT_EDGE = 0xFF2B567F;
    public static final int OK = 0xFF2E7D5B;
    public static final int BAD = 0xFFB4453A;

    private Ui() {
    }

    public static int dp(Context ctx, int value) {
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }

    /** 页面一级标题：粗体大字。 */
    public static TextView h1(Context ctx, String text) {
        TextView t = new TextView(ctx);
        t.setText(text);
        t.setTextSize(24);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(TEXT);
        return t;
    }

    /** 正文。 */
    public static TextView body(Context ctx, String text, int color) {
        TextView t = new TextView(ctx);
        t.setText(text);
        t.setTextSize(15);
        t.setTextColor(color);
        return t;
    }

    /** 等宽小字：VIP、端口、延迟这类数据。 */
    public static TextView mono(Context ctx, String text, int color, int sp) {
        TextView t = new TextView(ctx);
        t.setText(text);
        t.setTextSize(sp);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextColor(color);
        return t;
    }

    /** 大写小标签：键值行左侧的 NET / ADDRESS 这类字段名。 */
    public static TextView label(Context ctx, String text) {
        return mono(ctx, text.toUpperCase(), FAINT, 10);
    }

    /** 白钢面板卡片。 */
    public static LinearLayout card(Context ctx) {
        LinearLayout v = new LinearLayout(ctx);
        v.setBackground(cardBackground(ctx));
        v.setPadding(dp(ctx, 14), dp(ctx, 13), dp(ctx, 14), dp(ctx, 13));
        return v;
    }

    /** 白钢面板卡片（帧容器）：内容占满，子 View 可按角向叠加定位。 */
    public static android.widget.FrameLayout cardFrame(Context ctx) {
        android.widget.FrameLayout v = new android.widget.FrameLayout(ctx);
        v.setBackground(cardBackground(ctx));
        v.setPadding(dp(ctx, 14), dp(ctx, 13), dp(ctx, 14), dp(ctx, 13));
        return v;
    }

    static GradientDrawable cardBackground(Context ctx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(PANEL);
        g.setStroke(dp(ctx, 1), EDGE);
        g.setCornerRadius(dp(ctx, 10));
        return g;
    }

    /** 状态条卡片：浅灰平涂、无边框，与白钢节点卡区分开。 */
    public static LinearLayout infoCard(Context ctx) {
        LinearLayout v = new LinearLayout(ctx);
        GradientDrawable g = new GradientDrawable();
        g.setColor(PANEL_2);
        g.setCornerRadius(dp(ctx, 10));
        v.setBackground(g);
        v.setPadding(dp(ctx, 14), dp(ctx, 13), dp(ctx, 14), dp(ctx, 13));
        return v;
    }

    /** 8dp 状态圆点（跟随所在行垂直居中，不另加顶部偏移）。 */
    public static View dot(Context ctx, int color) {
        View d = new View(ctx);
        d.setBackground(dotDrawable(color));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(ctx, 8), dp(ctx, 8));
        lp.rightMargin = dp(ctx, 6);
        d.setLayoutParams(lp);
        return d;
    }

    public static void tintDot(View dot, int color) {
        dot.setBackground(dotDrawable(color));
    }

    static GradientDrawable dotDrawable(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        return g;
    }

    /** 端型徽章：电脑 / 手机。 */
    public static TextView chip(Context ctx, String text, int color) {
        TextView t = new TextView(ctx);
        t.setText(text);
        t.setTextSize(11);
        t.setTextColor(color);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable g = new GradientDrawable();
        g.setColor(0x0D000000);
        g.setStroke(dp(ctx, 1), color);
        g.setCornerRadius(dp(ctx, 4));
        t.setBackground(g);
        t.setPadding(dp(ctx, 8), dp(ctx, 2), dp(ctx, 8), dp(ctx, 2));
        return t;
    }

    /** 主按钮：钢蓝实心、白字。 */
    public static TextView primaryButton(Context ctx, String text, View.OnClickListener listener) {
        TextView b = new TextView(ctx);
        b.setText(text);
        b.setTextSize(15);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(0xFFFFFFFF);
        b.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setColor(ACCENT);
        g.setStroke(dp(ctx, 1), ACCENT_EDGE);
        g.setCornerRadius(dp(ctx, 8));
        b.setBackground(g);
        b.setPadding(dp(ctx, 16), dp(ctx, 14), dp(ctx, 16), dp(ctx, 14));
        b.setOnClickListener(listener);
        return b;
    }

    /** 满宽带边框输入框：白底、细边、圆角，多行顶格。 */
    public static android.widget.EditText inputField(Context ctx, String hint, int minLines) {
        android.widget.EditText e = new android.widget.EditText(ctx);
        e.setHint(hint);
        e.setHintTextColor(FAINT);
        e.setTextColor(TEXT);
        e.setTextSize(14);
        e.setMinLines(minLines);
        e.setGravity(Gravity.TOP);
        e.setBackgroundResource(0);
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xFFFFFFFF);
        g.setStroke(dp(ctx, 1), EDGE);
        g.setCornerRadius(dp(ctx, 8));
        e.setBackground(g);
        e.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
        return e;
    }

    /** 卡片右下角「更多」图标按钮：固定见方、不被拉伸，符号靠右下角对齐最后一行。 */
    public static TextView moreButton(Context ctx, View.OnClickListener listener) {
        TextView t = new TextView(ctx);
        t.setText("⋮");
        t.setTextSize(20);
        t.setTextColor(FAINT);
        t.setGravity(Gravity.BOTTOM | Gravity.RIGHT);
        t.setWidth(dp(ctx, 44));
        t.setHeight(dp(ctx, 44));
        t.setPadding(0, 0, dp(ctx, 4), dp(ctx, 3));
        t.setOnClickListener(listener);
        return t;
    }

    /** 键值行：左字段名，右等宽值。 */
    public static LinearLayout keyRow(Context ctx, String label, String value, int valueColor) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(ctx, 5), 0, dp(ctx, 5));
        TextView l = label(ctx, label);
        l.setLayoutParams(new LinearLayout.LayoutParams(dp(ctx, 64), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView v = mono(ctx, value, valueColor, 12);
        row.addView(l);
        row.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return row;
    }
}
