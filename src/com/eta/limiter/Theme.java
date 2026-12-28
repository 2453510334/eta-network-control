package com.eta.limiter;

import android.content.Context;
import android.content.res.Configuration;

/**
 * 一套颜色，深浅两套值。
 * 在 Activity.onCreate 里调 init()，之后所有页面读静态字段。
 * 系统切深色模式会重建 Activity，init 会重新跑一遍，颜色自然跟着变。
 */
public final class Theme {

    public static boolean dark;

    public static int bg;
    public static int card;
    public static int text;
    public static int sub;
    public static int line;

    public static int primary;
    public static int primaryBg;

    public static int red;
    public static int redBg;

    public static int amber;
    public static int amberBg;

    public static int green;
    public static int grey;

    /** 预设胶囊：未选中 */
    public static int chipBorder;
    public static int chipText;

    /** 输入框底 */
    public static int inputBg;

    /** 次级按钮：浅灰底，不能和白卡同色 */
    public static int btnSecondary;
    public static int btnSecondaryText;
    public static int btnBorder;

    public static void init(Context c) {
        int mode = c.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        dark = mode == Configuration.UI_MODE_NIGHT_YES;
        if (dark) {
            bg = 0xFF0F172A;
            card = 0xFF1E293B;
            text = 0xFFF1F5F9;
            sub = 0xFF94A3B8;
            line = 0xFF334155;

            primary = 0xFF3B82F6;
            primaryBg = 0x1F3B82F6;

            red = 0xFFF87171;
            redBg = 0xFF3B1D1D;

            amber = 0xFFFBBF24;
            amberBg = 0xFF3B2E14;

            green = 0xFF34D399;
            grey = 0xFF64748B;

            chipBorder = 0xFF475569;
            chipText = 0xFFCBD5E1;

            inputBg = 0xFF0B1220;
            btnSecondary = 0xFF334155;
            btnSecondaryText = 0xFFCBD5E1;
            btnBorder = 0xFF475569;
        } else {
            bg = 0xFFF3F4F6;
            card = 0xFFFFFFFF;
            text = 0xFF111827;
            sub = 0xFF6B7280;
            line = 0xFFE5E7EB;

            primary = 0xFF2563EB;
            primaryBg = 0xFFEEF2FF;

            red = 0xFFDC2626;
            redBg = 0xFFFEF2F2;

            amber = 0xFFB45309;
            amberBg = 0xFFFFFBEB;

            green = 0xFF10B981;
            grey = 0xFF9CA3AF;

            chipBorder = 0xFFCBD5E1;
            chipText = 0xFF475569;

            inputBg = 0xFFF9FAFB;
            btnSecondary = 0xFFE8EDF3;
            btnSecondaryText = 0xFF475569;
            btnBorder = 0xFFD8DFE8;
        }
    }

    /** 系统栏图标颜色：深色模式要浅色图标 */
    public static int sysUiFlags() {
        return dark ? 0 : android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
    }
}
