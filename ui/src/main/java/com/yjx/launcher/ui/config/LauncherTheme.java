package com.yjx.launcher.ui.config;

import javafx.scene.paint.Color;

/**
 * 主题模型：两套基础主题（浅色 / 深色）× 一个用户自选强调色。
 *
 * <p>配色不走「两套样式类」，而是 <b>CSS 变量式</b>：整套界面在 launcher.css 里只用
 * {@code -np-*} 系列 looked-up color，{@link #variables(Mode, Color)} 把当前主题翻译成
 * 一段内联样式字符串，挂到场景根（{@link UiTheme} 负责）后所有子节点立刻重算颜色，
 * 所以切换主题不用重启、也不用重新加载样式表。</p>
 *
 * <p>浅色是默认主题（白 / 浅灰底 + 深色文字）；深色保留之前那套深紫。</p>
 */
public final class LauncherTheme {

    /** 两套基础主题。 */
    public enum Mode {
        LIGHT("light"),
        DARK("dark");

        private final String key;

        Mode(String key) {
            this.key = key;
        }

        /** 写进 launcher.properties 的值：light / dark。 */
        public String key() {
            return key;
        }

        public boolean isLight() {
            return this == LIGHT;
        }

        /** 解析配置值；无法识别返回 null（交给调用方决定默认值）。 */
        public static Mode ofKey(String value) {
            if (value == null || value.isBlank()) {
                return null;
            }
            String key = value.strip().toLowerCase(java.util.Locale.ROOT);
            if ("light".equals(key)) {
                return LIGHT;
            }
            if ("dark".equals(key)) {
                return DARK;
            }
            return null;
        }
    }

    /** 默认基础主题：浅色。 */
    public static final Mode DEFAULT_MODE = Mode.LIGHT;

    /** 浅色主题默认强调色。 */
    public static final String LIGHT_ACCENT_HEX = "#2F6BE4";

    /** 深色主题默认强调色（延伸自之前那套深紫）。 */
    public static final String DARK_ACCENT_HEX = "#8B6BFF";

    /** 兼容旧字段：现在的「默认主题色」就是默认强调色。 */
    public static final String DEFAULT_HEX = LIGHT_ACCENT_HEX;

    public static final Color DEFAULT_COLOR = Color.web(LIGHT_ACCENT_HEX);

    /** 强调色预设：两套主题都适用（按钮 / 高亮 / 选中边框统一走 accent）。 */
    public static final String[] ACCENT_PRESET_HEX = {
            "#2F6BE4", // 蓝（浅色默认）
            "#8B6BFF", // 紫（深色默认 / 之前选的那套）
            "#0E9F6E", // 绿
            "#E07B00", // 橙
            "#D64545", // 红
            "#0E9AA7"  // 青
    };

    /** 兼容旧引用（老的「左栏底色」预设），现在等同于强调色预设。 */
    public static final String[] PRESET_HEX = ACCENT_PRESET_HEX;

    private LauncherTheme() {
    }

    /** 某套主题的默认强调色。 */
    public static Color accentFor(Mode mode) {
        return fromHex(mode == Mode.DARK ? DARK_ACCENT_HEX : LIGHT_ACCENT_HEX);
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
            return LIGHT_ACCENT_HEX;
        }
        int r = (int) Math.round(color.getRed() * 255);
        int g = (int) Math.round(color.getGreen() * 255);
        int b = (int) Math.round(color.getBlue() * 255);
        return String.format(java.util.Locale.ROOT, "#%02X%02X%02X", r, g, b);
    }

    /** 该底色上是否应该用深色文字（感知亮度 0.299R + 0.587G + 0.114B）。 */
    public static boolean prefersDarkText(Color color) {
        return luminance(color) > 0.6;
    }

    /** 感知亮度 0~1；用于判断一个颜色能不能当强调色。 */
    public static double luminance(Color color) {
        if (color == null) {
            return 0.0;
        }
        return 0.299 * color.getRed() + 0.587 * color.getGreen() + 0.114 * color.getBlue();
    }

    /** 强调色是否够醒目（太黑/太白都不适合当强调色，迁移旧配置时用）。 */
    public static boolean isUsableAccent(String hex) {
        if (hex == null || hex.isBlank()) {
            return false;
        }
        double l = luminance(fromHex(hex));
        return l >= 0.30 && l <= 0.75;
    }

    // ===== 生成 CSS 变量 =====

    /**
     * 当前主题 → 一整段内联样式（{@code -np-*} looked-up color）。
     *
     * <p>挂到场景根即可让整棵子树换肤；launcher.css 里所有颜色都引用这些变量。</p>
     */
    public static String variables(Mode mode, Color accent) {
        Mode m = mode == null ? DEFAULT_MODE : mode;
        Color a = accent == null ? accentFor(m) : accent;

        StringBuilder sb = new StringBuilder(1024);
        if (m.isLight()) {
            lightPalette(sb);
        } else {
            darkPalette(sb);
        }
        accentPalette(sb, m, a);
        return sb.toString();
    }

    /** 浅色：白 / 浅灰底 + 深色文字，细边框可见但不突兀。 */
    private static void lightPalette(StringBuilder sb) {
        put(sb, "-np-bg", "#F2F3F6");                 // 右侧兜底底色
        put(sb, "-np-panel", "#FFFFFF");              // 左栏
        put(sb, "-np-panel-border", "rgba(15, 20, 30, 0.08)");
        put(sb, "-np-card", "#FFFFFF");               // 卡片
        put(sb, "-np-card-2", "#F7F8FA");             // 次级面（输入框 / 行 / 代码块）
        put(sb, "-np-card-3", "#EFF1F5");             // 悬停面
        put(sb, "-np-border", "rgba(15, 20, 30, 0.10)");
        put(sb, "-np-border-strong", "rgba(15, 20, 30, 0.24)");
        put(sb, "-np-text", "#1B1F27");
        put(sb, "-np-text-muted", "#5B6270");
        put(sb, "-np-text-dim", "#8B92A0");
        put(sb, "-np-titlebar", "#ECEEF2");
        put(sb, "-np-titlebar-text", "#2A2F3A");
        put(sb, "-np-titlebar-border", "rgba(15, 20, 30, 0.10)");
        put(sb, "-np-overlay", "rgba(23, 27, 34, 0.42)");
        put(sb, "-np-scroll-thumb", "#C7CCD6");
        put(sb, "-np-track", "#E3E6EC");
        put(sb, "-np-mask", "rgba(255, 255, 255, 0.18)"); // 右侧背景图遮罩（浅色下提亮）
        put(sb, "-np-code-bg", "#F2F4F8");
        put(sb, "-np-success", "#1E9E5A");
        put(sb, "-np-success-soft", "rgba(30, 158, 90, 0.14)");
        put(sb, "-np-success-text", "#15784A");
        put(sb, "-np-warn-text", "#A96A00");
        put(sb, "-np-warn-soft", "rgba(224, 123, 0, 0.14)");
        put(sb, "-np-danger", "#C4342D");
        put(sb, "-np-danger-text", "#C4342D");
        put(sb, "-np-danger-soft", "rgba(214, 69, 69, 0.12)");
        put(sb, "-np-egg-bg", "#FDF0F0");
        put(sb, "-np-egg-border", "#F2BCBC");
        put(sb, "-np-egg-title", "#C4342D");
        put(sb, "-np-egg-trace", "#9E5252");
    }

    /** 深色：保留之前用户选的深紫那套。 */
    private static void darkPalette(StringBuilder sb) {
        put(sb, "-np-bg", "#0E0B16");
        put(sb, "-np-panel", "#171226");
        put(sb, "-np-panel-border", "rgba(255, 255, 255, 0.08)");
        put(sb, "-np-card", "#1B1630");
        put(sb, "-np-card-2", "#221B3A");
        put(sb, "-np-card-3", "#2A2244");
        put(sb, "-np-border", "rgba(255, 255, 255, 0.10)");
        put(sb, "-np-border-strong", "rgba(255, 255, 255, 0.26)");
        put(sb, "-np-text", "#ECEAF5");
        put(sb, "-np-text-muted", "#A9A2C0");
        put(sb, "-np-text-dim", "#6E6885");
        put(sb, "-np-titlebar", "#120E1E");
        put(sb, "-np-titlebar-text", "#D6D2E6");
        put(sb, "-np-titlebar-border", "rgba(255, 255, 255, 0.08)");
        put(sb, "-np-overlay", "rgba(6, 5, 12, 0.66)");
        put(sb, "-np-scroll-thumb", "#3A3352");
        put(sb, "-np-track", "#2A2440");
        put(sb, "-np-mask", "rgba(8, 6, 16, 0.22)");
        put(sb, "-np-code-bg", "#120F20");
        put(sb, "-np-success", "#4ADE80");
        put(sb, "-np-success-soft", "rgba(34, 197, 94, 0.16)");
        put(sb, "-np-success-text", "#4ADE80");
        put(sb, "-np-warn-text", "#F5B34B");
        put(sb, "-np-warn-soft", "rgba(245, 158, 11, 0.16)");
        put(sb, "-np-danger", "#E0453E");
        put(sb, "-np-danger-text", "#FCA5A5");
        put(sb, "-np-danger-soft", "rgba(239, 68, 68, 0.16)");
        put(sb, "-np-egg-bg", "#170F12");
        put(sb, "-np-egg-border", "#5A2028");
        put(sb, "-np-egg-title", "#FF6B6B");
        put(sb, "-np-egg-trace", "#C98B8B");
    }

    /** 强调色派生：主色 / 悬停 / 半透明底 / 渐变第二色 / 文字色 / 上面的文字色。 */
    private static void accentPalette(StringBuilder sb, Mode mode, Color accent) {
        Color base = accent == null ? accentFor(mode) : accent;
        Color hover = mode.isLight()
                ? base.interpolate(Color.BLACK, 0.16)
                : base.interpolate(Color.WHITE, 0.16);
        Color second = mode.isLight()
                ? base.interpolate(Color.web("#7C5CFF"), 0.55)
                : base.interpolate(Color.web("#C4B5FD"), 0.45);
        Color textOn = prefersDarkText(base) ? Color.web("#101418") : Color.WHITE;
        Color linkText = mode.isLight()
                ? base.interpolate(Color.BLACK, 0.18)
                : base.interpolate(Color.WHITE, 0.28);

        put(sb, "-np-accent", toHex(base));
        put(sb, "-np-accent-hover", toHex(hover));
        put(sb, "-np-accent-2", toHex(second));
        put(sb, "-np-accent-text", toHex(linkText));
        put(sb, "-np-on-accent", toHex(textOn));
        put(sb, "-np-accent-soft", rgba(base, 0.14));
        put(sb, "-np-accent-softer", rgba(base, 0.08));
        put(sb, "-np-accent-border", rgba(base, 0.55));

        // 默认背景渐变（去掉内置壁纸后的兜底）：颜色必须跟主题走 ——
        // 浅色：浅灰底 → 强调色混出的浅蓝紫（和之前那版浅色渐变一致）；
        // 深色：深紫黑底 → 压暗后的强调色（绝不能用亮色 second 铺满，会发白发蓝像白墙）
        if (mode.isLight()) {
            put(sb, "-np-bg-grad-1", "#F2F3F6");
            put(sb, "-np-bg-grad-2", toHex(second));
        } else {
            Color deep = Color.web("#0E0B16");
            put(sb, "-np-bg-grad-1", "#0E0B16");
            put(sb, "-np-bg-grad-2", toHex(deep.interpolate(base, 0.36)));
        }
    }

    private static String rgba(Color color, double alpha) {
        int r = (int) Math.round(color.getRed() * 255);
        int g = (int) Math.round(color.getGreen() * 255);
        int b = (int) Math.round(color.getBlue() * 255);
        return String.format(java.util.Locale.ROOT, "rgba(%d, %d, %d, %.2f)", r, g, b, alpha);
    }

    private static void put(StringBuilder sb, String name, String value) {
        sb.append(name).append(": ").append(value).append("; ");
    }
}
