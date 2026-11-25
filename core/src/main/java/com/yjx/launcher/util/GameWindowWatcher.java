package com.yjx.launcher.util;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef;

/**
 * 游戏窗口检测（Windows）：枚举顶层窗口，找出属于某个进程的 Minecraft 主窗口。
 *
 * <p>规则对齐 PCL 的 {@code TryGetMinecraftWindow}：</p>
 * <ul>
 *   <li>窗口类名必须是 {@code GLFW30} / {@code SDL_app} / {@code LWJGL} / {@code SunAwtFrame}
 *       （GLFW 是新版本、LWJGL 是 1.12 及以前、SDL 是部分移植/工具）；</li>
 *   <li>{@code SDL_app} 会先创建一个隐藏窗口，必须等它可见；</li>
 *   <li>排除标题为空、{@code SDL_app}、{@code PopupMessageWindow}、
 *       以 {@code GLFW} 开头（GLFW message window）、以 {@code Hidden Utility Window} 结尾的窗口；</li>
 *   <li>窗口所属进程必须就是游戏进程。</li>
 * </ul>
 *
 * <p>非 Windows 或 JNA 加载失败时 {@link #isAvailable()} 返回 false，调用方回退到日志判断。</p>
 */
public final class GameWindowWatcher {

    private static final String[] WINDOW_CLASSES = {"GLFW30", "SDL_app", "LWJGL", "SunAwtFrame"};

    private static Boolean available;

    private GameWindowWatcher() {
    }

    /** 当前环境能不能用窗口检测（Windows + JNA 可用）。 */
    public static boolean isAvailable() {
        if (available != null) {
            return available;
        }
        boolean ok = false;
        if (System.getProperty("os.name", "").toLowerCase().contains("win")) {
            try {
                Class.forName("com.sun.jna.platform.win32.User32");
                ok = true;
            } catch (Throwable ignored) {
                // JNA 缺失或加载失败：回退日志判断
            }
        }
        available = ok;
        return ok;
    }

    /** 该进程是否已经有可见的 Minecraft 主窗口。 */
    public static boolean hasGameWindow(long pid) {
        if (!isAvailable()) {
            return false;
        }
        WinDef.HWND[] found = {null};
        try {
            User32.INSTANCE.EnumWindows((hwnd, data) -> {
                if (found[0] != null) {
                    return false;
                }
                if (!isMinecraftWindow(hwnd)) {
                    return true;
                }
                com.sun.jna.ptr.IntByReference processId = new com.sun.jna.ptr.IntByReference();
                User32.INSTANCE.GetWindowThreadProcessId(hwnd, processId);
                if (processId.getValue() != pid) {
                    return true;
                }
                found[0] = hwnd;
                return false;
            }, (Pointer) null);
        } catch (Throwable ignored) {
            return false;
        }
        return found[0] != null;
    }

    private static boolean isMinecraftWindow(WinDef.HWND hwnd) {
        char[] className = new char[256];
        User32.INSTANCE.GetClassName(hwnd, className, className.length);
        String cls = Native.toString(className);
        boolean known = false;
        for (String candidate : WINDOW_CLASSES) {
            if (candidate.equals(cls)) {
                known = true;
                break;
            }
        }
        if (!known) {
            return false;
        }
        // SDL 会先创建隐藏窗口，初始化完成才显示
        if ("SDL_app".equals(cls) && !User32.INSTANCE.IsWindowVisible(hwnd)) {
            return false;
        }
        char[] title = new char[512];
        User32.INSTANCE.GetWindowText(hwnd, title, title.length);
        String text = Native.toString(title).strip();
        return !text.isEmpty()
                && !"SDL_app".equals(text)
                && !"PopupMessageWindow".equals(text)
                && !text.startsWith("GLFW")
                && !text.endsWith("Hidden Utility Window");
    }
}
