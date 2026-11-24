package com.yjx.launcher.ui.config;

import javafx.scene.paint.Color;

/**
 * 左栏主题色：默认深灰，用户可以在设置面板里自选并持久化到 launcher.properties。
 *
 * <p>主题色只作用于左栏底色；如果用户选了浅色，{@link #prefersDarkText(Color)} 会返回 true，
 * 界面给左栏加 {@code light-sidebar} 类把文字/边框切换成深色，保证任何选色下都看得清。</p>
 */
public final class LauncherTheme {

    /** 默认左栏底色。 */
    public static final String DEFAULT_HEX = "#12141A";

    public static final Color DEFAULT_COLOR = Color.web(DEFAULT_HEX);

    /** 预设色块：都偏深，方便快速选一个好看的底色。 */
    public static final String[] PRESET_HEX = {
            "#12141A", // 深灰（默认）
            "#122033", // 深蓝
            "#1E1733", // 深紫
            "#0F2A20", // 深绿
            "#2E1418"  // 深红
    };

    private LauncherTheme() {
    }

    /** 解析 #RRGGBB（也接受带 alpha 的写法）；解析失败回退默认色。 */
    public static Color fromHex(String hex) {
        if (hex == null || hex.isBlank()) {
            return DEFAULT_COLOR;
        }
        try {
            return Color.web(hex.strip());
        } catch (RuntimeException e) {
            return DEFAULT_COLOR;
        }
    }

    /** 统一输出 #RRGGBB，写进配置时用。 */
    public static String toHex(Color color) {
        if (color == null) {
            return DEFAULT_HEX;
        }
        int r = (int) Math.round(color.getRed() * 255);
        int g = (int) Math.round(color.getGreen() * 255);
        int b = (int) Math.round(color.getBlue() * 255);
        return String.format(java.util.Locale.ROOT, "#%02X%02X%02X", r, g, b);
    }

    /**
     * 该底色上是否应该用深色文字。
     * 用感知亮度（0.299R + 0.587G + 0.114B），超过 0.6 视为浅色底。
     */
    public static boolean prefersDarkText(Color color) {
        if (color == null) {
            return false;
        }
        double luminance = 0.299 * color.getRed()
                + 0.587 * color.getGreen()
                + 0.114 * color.getBlue();
        return luminance > 0.6;
    }
}
