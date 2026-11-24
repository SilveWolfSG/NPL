package com.yjx.launcher.ui;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.ui.background.BackgroundManager;
import com.yjx.launcher.ui.background.BackgroundView;
import com.yjx.launcher.ui.model.GameVersion;
import com.yjx.launcher.ui.view.AccountPane;
import com.yjx.launcher.ui.view.LaunchBar;
import com.yjx.launcher.ui.view.VersionListPane;
import javafx.application.Application;
import javafx.scene.Scene;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;

import java.nio.file.Path;
import java.util.List;

/**
 * YLauncher 主界面入口：底层背景图 + 左账号区 / 中版本列表 / 底启动条。
 * 版本列表、下载与启动全部接到 core 的 {@link LauncherService}。
 */
public class LauncherApp extends Application {

    private LaunchController controller;

    @Override
    public void start(Stage stage) {
        Path gameDir = resolveGameDir();
        controller = new LaunchController(gameDir);

        AccountPane account = new AccountPane();
        account.setOfflineUser(controller.username());
        account.setGameDir(gameDir.toString());

        VersionListPane versions = new VersionListPane();
        LaunchBar launchBar = new LaunchBar(controller);

        BackgroundView background = new BackgroundView();
        BackgroundManager backgroundManager = new BackgroundManager(background, account::setHint);

        versions.listView().getSelectionModel().selectedItemProperty()
                .addListener((obs, oldValue, newValue) -> launchBar.onSelectionChanged(newValue));
        launchBar.onSelectionChanged(versions.selected());

        BorderPane content = new BorderPane();
        content.getStyleClass().add("app-content");
        content.setLeft(account);
        content.setCenter(versions);
        content.setBottom(launchBar);

        StackPane root = new StackPane(background, content);
        root.getStyleClass().add("app-root");

        account.setOnChangeBackground(() -> backgroundManager.change(stage));
        account.setOnResetBackground(backgroundManager::reset);
        backgroundManager.loadInitial();

        Scene scene = new Scene(root, 1000, 640);
        var css = LauncherApp.class.getResource("/com/yjx/launcher/ui/launcher.css");
        if (css != null) {
            scene.getStylesheets().add(css.toExternalForm());
        }

        stage.setTitle("YLauncher · Minecraft 启动器");
        stage.setMinWidth(880);
        stage.setMinHeight(560);
        stage.setScene(scene);
        // 关闭窗口时释放后台线程（core 的下载线程本身是 daemon，不会拖住 JVM）
        stage.setOnHidden(e -> {
            if (controller != null) {
                controller.close();
            }
        });
        stage.show();

        versions.showLoading();
        controller.loadVersions(
                entries -> versions.setVersions(toGameVersions(entries)),
                versions::showError);
    }

    /**
     * 游戏目录：默认 ~/.ylauncher/.minecraft，可用 -Dylauncher.gameDir=... 覆盖。
     */
    private static Path resolveGameDir() {
        String override = System.getProperty("ylauncher.gameDir");
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }
        return Path.of(System.getProperty("user.home"), ".ylauncher", ".minecraft");
    }

    private static List<GameVersion> toGameVersions(List<LauncherService.VersionEntry> entries) {
        return entries.stream().map(GameVersion::from).toList();
    }

    public static void main(String[] args) {
        launch(args);
    }
}
