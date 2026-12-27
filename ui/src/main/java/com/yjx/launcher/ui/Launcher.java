package com.yjx.launcher.ui;

import com.yjx.launcher.launch.LaunchScript;
import javafx.application.Application;

/**
 * 打包用启动入口。
 *
 * <p>JavaFX 有这么一个限制：如果带 {@code main} 的类本身是 {@link Application} 的子类，
 * 且 JavaFX 只作为 classpath 依赖（没有放在 module-path 上），JVM 会直接拒绝启动并报
 * 「JavaFX runtime components are missing」。jpackage 打出来的应用正是这种形态。</p>
 *
 * <p>所以外面套一层不继承 Application 的类，由它去调 {@link Application#launch}，
 * 检查就被绕过去了。开发期 {@code gradle :ui:run} 走 module-path，用不到它。</p>
 *
 * <p>「导出启动脚本」生成的 launch.bat 也调用这个入口，但带脚本专用参数
 * （{@link LaunchScript#FLAG}）。这种调用在进入 JavaFX 之前就被识别并交给
 * {@link ScriptLaunchRunner} 无界面执行，不创建窗口。</p>
 */
public final class Launcher {

    private Launcher() {
    }

    public static void main(String[] args) {
        if (LaunchScript.isScriptLaunch(args)) {
            System.exit(ScriptLaunchRunner.run(args));
            return;
        }
        Application.launch(LauncherApp.class, args);
    }
}
