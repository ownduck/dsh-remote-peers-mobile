package com.dsh.peers;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

/** 下拉刷新：越拉越紧，松手够深才刷新，刷新时箭头转圈。 */
class RefreshPane extends FrameLayout {

    private final ListView list;
    private final LinearLayout header;
    private final TextView arrow;
    private final TextView hint;
    private final int threshold;
    private final int max;
    private final int slop;
    private final float density;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Runnable onPull;
    private ObjectAnimator spin;

    private float downY;
    private float pull;
    private boolean tracking;
    private boolean refreshing;

    RefreshPane(Context ctx, ListView list) {
        super(ctx);
        this.list = list;
        density = ctx.getResources().getDisplayMetrics().density;
        threshold = Math.round(56 * density);
        max = Math.round(110 * density);
        slop = ViewConfiguration.get(ctx).getScaledTouchSlop();

        header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER);

        arrow = new TextView(ctx);
        arrow.setText("↓");
        arrow.setTextSize(14);
        arrow.setTextColor(0xFF8A8A8A);
        arrow.setPadding(0, 0, Math.round(6 * density), 0);
        arrow.setPivotX(arrow.getPaint().measureText("↓") / 2f);
        header.addView(arrow);

        hint = new TextView(ctx);
        hint.setText("下拉刷新");
        hint.setTextSize(12);
        hint.setTextColor(0xFF8A8A8A);
        header.addView(hint);

        addView(header, new LayoutParams(LayoutParams.MATCH_PARENT, 0));

        list.setOverScrollMode(OVER_SCROLL_NEVER);
        addView(list, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    void setOnPull(Runnable work) {
        onPull = work;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        if (refreshing) return false;
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            downY = event.getY();
            tracking = atTop();
            return false;
        }
        if (tracking && event.getActionMasked() == MotionEvent.ACTION_MOVE
                && event.getY() - downY > slop) {
            downY += slop;
            return true;
        }
        return false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                dragTo(event.getY() - downY);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                tracking = false;
                if (pull >= threshold) start(); else glideTo(0, 220);
                return true;
            default:
                return true;
        }
    }

    boolean atTop() {
        return list.getChildCount() == 0
                || (list.getFirstVisiblePosition() == 0 && list.getChildAt(0).getTop() >= 0);
    }

    /** 手指走多远，内容只跟一半，越往后越拉不动。 */
    void dragTo(float dy) {
        pull = Math.max(0, Math.min(dy * 0.55f, max));
        applyPull();
    }

    void glideTo(float target, long ms) {
        ValueAnimator glide = ValueAnimator.ofFloat(pull, target);
        glide.setDuration(ms);
        glide.setInterpolator(new DecelerateInterpolator());
        glide.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                pull = (Float) a.getAnimatedValue();
                applyPull();
            }
        });
        glide.start();
    }

    void applyPull() {
        LayoutParams lp = (LayoutParams) header.getLayoutParams();
        lp.height = (int) pull;
        header.setLayoutParams(lp);
        list.setTranslationY(pull);
        float progress = Math.min(1f, pull / threshold);
        if (spin == null) arrow.setRotation(180f * progress);
        hint.setText(pull >= threshold ? "松手刷新" : "下拉刷新");
        header.setAlpha(0.3f + 0.7f * progress);
    }

    void start() {
        refreshing = true;
        hint.setText("正在刷新");
        header.setAlpha(1f);
        glideTo(threshold, 150);
        spin = ObjectAnimator.ofFloat(arrow, "rotation", arrow.getRotation(),
                arrow.getRotation() + 360f);
        spin.setDuration(700);
        spin.setRepeatCount(ObjectAnimator.INFINITE);
        spin.setInterpolator(new LinearInterpolator());
        spin.start();
        new Thread(new Runnable() {
            @Override
            public void run() {
                if (onPull != null) onPull.run();
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        finish();
                    }
                });
            }
        }, "pull-refresh").start();
    }

    void finish() {
        if (spin != null) {
            spin.cancel();
            spin = null;
        }
        refreshing = false;
        arrow.setRotation(0);
        hint.setText("下拉刷新");
        glideTo(0, 240);
    }
}
