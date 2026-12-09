package com.dsh.peers;

import android.view.View;
import android.view.WindowInsets;

/** 系统强制贴边后，由页面自己让开状态栏和导航栏。 */
class Bars {

    static void pad(final View view, final int left, final int top, final int right, final int bottom) {
        view.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int t = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout()).top;
                int b = insets.getInsets(WindowInsets.Type.systemBars()).bottom;
                v.setPadding(left, top + t, right, bottom + b);
                return insets;
            }
        });
    }
}
