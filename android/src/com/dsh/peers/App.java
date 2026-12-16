package com.dsh.peers;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;

/** 进程入口：进会话前先把 Chromium 内核预热好，省掉首次创建 WebView 的一次性开销。 */
public class App extends Application {

    /** 预热实例：仅用于触发 Chromium 加载与初始化，保持引用防止被回收。 */
    public static volatile WebView warmedWeb;

    @Override
    public void onCreate() {
        super.onCreate();
        // WebView 必须在主线程创建；App 一启动就后台预热，等真正进会话时内核已热。
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                try {
                    warmedWeb = new WebView(App.this);
                } catch (Throwable ignored) {
                }
            }
        });
    }
}
