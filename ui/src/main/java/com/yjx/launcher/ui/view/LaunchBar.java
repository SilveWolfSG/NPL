package com.yjx.launcher.ui.view;

import com.yjx.launcher.ui.LaunchController;
import com.yjx.launcher.ui.model.GameVersion;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * 底部启动条：进度条 + 状态文字 + 主按钮。
 * 点击后把工作交给 {@link LaunchController}（后台线程安装/启动），
 * 自身只负责在 JavaFX 线程上渲染状态。
 */
public final class LaunchBar extends HBox implements LaunchController.LaunchUi {

    private static final String IDLE_STATUS = "就绪 · 选择版本后点击「下载并启动」";
    private static final String BUTTON_IDLE = "下载并启动";

    private final ProgressBar progress = new ProgressBar(0);
    private final Label status = new Label(IDLE_STATUS);
    private final Label percent = new Label("0%");
    private final Button launchButton = new Button(BUTTON_IDLE);
    private final LaunchController controller;
    private GameVersion selected;
    private boolean busy;

    public LaunchBar(LaunchController controller) {
        this.controller = controller;
        getStyleClass().add("launch-bar");
        setAlignment(Pos.CENTER_LEFT);
        setSpacing(18);

        progress.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(progress, Priority.ALWAYS);
        status.getStyleClass().add("launch-status");
        percent.getStyleClass().add("launch-status");

        VBox info = new VBox(status, progress);
        info.setSpacing(8);
        HBox.setHgrow(info, Priority.ALWAYS);

        VBox percentBox = new VBox(percent);
        percentBox.setAlignment(Pos.CENTER);

        launchButton.getStyleClass().add("primary-button");
        launchButton.setDisable(true);
        launchButton.setOnAction(e -> requestLaunch());

        getChildren().addAll(info, percentBox, launchButton);
    }

    /** 由 LauncherApp 绑定版本列表选择变化。 */
    public void onSelectionChanged(GameVersion version) {
        this.selected = version;
        launchButton.setDisable(busy || version == null);
        if (busy) {
            return;
        }
        if (version == null) {
            status.setText(IDLE_STATUS);
            return;
        }
        status.setText("已选择 " + version.id() + " · " + version.type().label()
                + (version.installed() ? " · 本地已安装，将直接启动" : " · 需要下载"));
    }

    private void requestLaunch() {
        GameVersion version = selected;
        if (version == null || busy) {
            return;
        }
        busy = true;
        launchButton.setDisable(true);
        launchButton.setText("准备中…");
        progress.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
        percent.setText("…");
        status.setText("正在准备安装 " + version.id() + " …");
        controller.launch(version.id(), this);
    }

    // ===== LaunchController.LaunchUi：均在 JavaFX 线程被调用 =====

    @Override
    public void showIndeterminate(String text) {
        progress.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
        percent.setText("…");
        status.setText(text);
    }

    @Override
    public void showProgress(double fraction, String text) {
        progress.setProgress(fraction);
        percent.setText(Math.round(fraction * 100) + "%");
        status.setText(text);
    }

    @Override
    public void showFinished(String text, boolean success) {
        progress.setProgress(success ? 1.0 : 0.0);
        percent.setText(success ? "100%" : "0%");
        status.setText(text);
        busy = false;
        launchButton.setText(BUTTON_IDLE);
        launchButton.setDisable(selected == null);
    }
}
