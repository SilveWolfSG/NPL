package com.yjx.launcher.ui;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 定位「导出启动脚本」要调用的启动器可执行入口。
 *
 * <p>脚本不再绕过启动器直接调用 java.exe，而是调用打包后的启动器本身（NPL.exe）并带上
 * 脚本专用参数；运行期由启动器入口解析账号、组装真实启动命令。jpackage 的应用启动器会把
 * 自身路径写进系统属性 {@code jpackage.app-path}，这里只认这个值并确认它确实存在。</p>
 *
 * <p>拿不到（例如直接用开发环境的 gradle 运行）或路径不存在时明确失败，不猜一个可能
 * 指向错误程序的命令写进脚本。</p>
 */
public final class ScriptLaunchEntry {

    /** jpackage 启动器注入的系统属性名。 */
    public static final String APP_PATH_PROPERTY = "jpackage.app-path";

    private ScriptLaunchEntry() {
    }

    /** 读取当前启动器的可执行入口；不可用时抛带原因的 {@link IOException}。 */
    public static Path resolve() throws IOException {
        return resolve(System.getProperty(APP_PATH_PROPERTY));
    }

    /** 同 {@link #resolve()}，但显式传入属性值，便于验证各种不可用情况。 */
    static Path resolve(String appPathProperty) throws IOException {
        if (appPathProperty == null || appPathProperty.isBlank()) {
            throw new IOException("无法定位启动器程序入口（jpackage.app-path 不可用）。"
                    + "请使用打包后的 NPL.exe 运行启动器，再在版本设置里导出启动脚本");
        }
        Path path;
        try {
            path = Paths.get(appPathProperty.strip());
        } catch (InvalidPathException e) {
            throw new IOException("启动器程序入口路径无效：" + e.getReason());
        }
        if (!path.isAbsolute()) {
            throw new IOException("启动器程序入口不是绝对路径：" + path);
        }
        Path normalized = path.toAbsolutePath().normalize();
        if (!Files.isRegularFile(normalized)) {
            throw new IOException("找不到启动器程序入口：" + normalized + "，请从打包后的 NPL.exe 重新导出启动脚本");
        }
        return normalized;
    }
}
