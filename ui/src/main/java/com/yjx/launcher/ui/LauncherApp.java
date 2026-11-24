package com.yjx.launcher.ui;

import com.yjx.launcher.ui.background.BackgroundManager;
import com.yjx.launcher.ui.background.BackgroundView;
import com.yjx.launcher.ui.view.AccountPane;
import com.yjx.launcher.ui.view.LaunchBar;
import com.yjx.launcher.ui.view.VersionListPane;
import javafx.application.Application;
import javafx.scene.Scene;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;

/**
 * YLauncher 主界面入口：底层背景图 + 左账号区 / 中版本列表 / 底启动条。
 * 纯 UI 骨架，版本与下载均为演示数据。
 */
public class LauncherApp extends Application {

    @Override
    public void start(Stage stage) {
        AccountPane account = new AccountPane();
        VersionListPane versions = new VersionListPane();
        LaunchBar launchBar = new LaunchBar();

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
        stage.show();
    }

    public static void main(String[] args) {
        launch(args);
    }
}
