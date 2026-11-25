package com.yjx.launcher.ui;

import com.yjx.launcher.ui.background.BackgroundManager;
import com.yjx.launcher.ui.config.LauncherConfig;
import com.yjx.launcher.ui.preview.PreviewCapture;
import com.yjx.launcher.ui.view.AccountPane;
import javafx.application.Application;
import javafx.scene.Scene;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;

import java.nio.file.Path;

/**
 * YLauncher 主界面入口：底层背景图 + 左账号区 / 中间启动页（整页可切到下载中心）/ 底状态条。
 * 已安装版本、下载与启动全部接到 core 的 {@code LauncherService}。
 */
public class LauncherApp extends Application {

    private LaunchController controller;
    private AppShell shell;

    @Override
    public void start(Stage stage) {
        Path gameDir = LauncherConfig.resolveGameDir();
        int memoryMb = LauncherConfig.savedMemoryMb(LaunchController.DEFAULT_MEMORY_MB);
        controller = new LaunchController(gameDir, System.getProperty("user.name", "Player"), memoryMb);

        AccountPane account = new AccountPane();
        account.setOfflineUser(controller.username());
        account.setGameDir(gameDir.toString());

        shell = new AppShell(controller, account);

        // 背景图铺在 AppShell 的右侧区域里（左栏是独立纯色），这里只负责加载/更换
        BackgroundManager backgroundManager = new BackgroundManager(shell.backgroundView(), account::setHint,
                shell.backgroundAreaSize());
        shell.bindBackgroundManager(backgroundManager);

        StackPane root = new StackPane(shell);
        root.getStyleClass().add("app-root");

        // 背景设置从左侧栏搬进了设置面板，逻辑仍然是 BackgroundManager
        shell.settingsOverlay().setOnChangeBackground(() -> backgroundManager.change(stage));
        shell.settingsOverlay().setOnResetBackground(backgroundManager::reset);
        backgroundManager.loadInitial();

        Scene scene = new Scene(root, 1180, 720);
        var css = LauncherApp.class.getResource("/com/yjx/launcher/ui/launcher.css");
        if (css != null) {
            scene.getStylesheets().add(css.toExternalForm());
        }

        stage.setTitle("YLauncher · Minecraft 启动器");
        stage.setMinWidth(1000);
        stage.setMinHeight(660);
        stage.setScene(scene);
        // 关闭窗口时释放后台线程（core 的下载线程本身是 daemon，不会拖住 JVM）
        stage.setOnHidden(e -> {
            if (controller != null) {
                controller.close();
            }
        });
        stage.show();

        shell.start();

        if (PreviewCapture.switchEnabled()) {
            PreviewCapture.runSwitch(stage, shell, PreviewCapture.outputDir());
        } else if (PreviewCapture.popupEnabled()) {
            PreviewCapture.runPopupTest(stage, shell, PreviewCapture.outputDir());
        } else if (PreviewCapture.resetThemeEnabled()) {
            PreviewCapture.runThemeReset(stage, shell, PreviewCapture.outputDir());
        } else if (PreviewCapture.modEnabled()) {
            PreviewCapture.runModPreview(stage, shell, PreviewCapture.outputDir());
        } else if (PreviewCapture.loginEnabled()) {
            PreviewCapture.runLoginPreview(stage, shell, PreviewCapture.outputDir());
        } else if (PreviewCapture.enabled()) {
            PreviewCapture.run(stage, shell, PreviewCapture.outputDir());
        }
    }

    public static void main(String[] args) {
        launch(args);
    }
}
