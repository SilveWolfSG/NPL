package com.yjx.launcher.ui.config;

import javafx.scene.Parent;
import javafx.scene.paint.Color;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * 全局面板主题状态（浅色 / 深色 + 强调色）。
 *
 * <p>界面里所有场景根都登记到 {@link #decorate(Parent)}：它把当前主题翻译成
 * {@code -np-*} CSS 变量挂到根节点上。{@link #set(Mode, Color)} 之后会重新发给
 * 每个还活着的根（主窗口 + 已打开的对话框），所以换主题是立刻生效的，
 * 不需要重启，也不需要重新加载样式表。</p>
 */
public final class UiTheme {

    private static final String STYLESHEET = "/com/yjx/launcher/ui/launcher.css";

    private static LauncherTheme.Mode mode = LauncherTheme.DEFAULT_MODE;
    private static Color accent = LauncherTheme.accentFor(LauncherTheme.DEFAULT_MODE);

    private static final List<WeakReference<Parent>> ROOTS = new ArrayList<>();
    private static final List<Runnable> LISTENERS = new ArrayList<>();

    private UiTheme() {
    }

    /** 样式表地址（对话框自建 Scene 时用）。 */
    public static String stylesheet() {
        var url = UiTheme.class.getResource(STYLESHEET);
        return url == null ? null : url.toExternalForm();
    }

    public static LauncherTheme.Mode mode() {
        return mode;
    }

    public static Color accent() {
        return accent;
    }

    public static boolean isLight() {
        return mode == LauncherTheme.Mode.LIGHT;
    }

    /** 登记一个场景根：立刻套用当前主题，之后换主题时自动跟着变。 */
    public static void decorate(Parent root) {
        if (root == null) {
            return;
        }
        ROOTS.removeIf(ref -> ref.get() == null);
        boolean known = false;
        for (WeakReference<Parent> ref : ROOTS) {
            if (ref.get() == root) {
                known = true;
                break;
            }
        }
        if (!known) {
            ROOTS.add(new WeakReference<>(root));
        }
        applyTo(root);
    }

    /** 换主题（base + 强调色），立即广播给所有已登记的场景根。 */
    public static void set(LauncherTheme.Mode newMode, Color newAccent) {
        mode = newMode == null ? LauncherTheme.DEFAULT_MODE : newMode;
        accent = newAccent == null ? LauncherTheme.accentFor(mode) : newAccent;
        for (WeakReference<Parent> ref : new ArrayList<>(ROOTS)) {
            Parent root = ref.get();
            if (root != null) {
                applyTo(root);
            }
        }
        ROOTS.removeIf(ref -> ref.get() == null);
        for (Runnable listener : new ArrayList<>(LISTENERS)) {
            listener.run();
        }
    }

    public static void setMode(LauncherTheme.Mode newMode) {
        set(newMode, accent);
    }

    public static void setAccent(Color newAccent) {
        set(mode, newAccent);
    }

    /** 主题变化监听（设置面板用来同步按钮选中态）。 */
    public static void addListener(Runnable listener) {
        if (listener != null) {
            LISTENERS.add(listener);
        }
    }

    private static void applyTo(Parent root) {
        root.setStyle(LauncherTheme.variables(mode, accent));
    }
}
