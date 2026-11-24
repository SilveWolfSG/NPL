package com.yjx.launcher.ui.view;

import com.yjx.launcher.ui.LaunchController;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * 底部状态条：进度条 + 百分比 + 一行状态文字 + 终止/取消按钮。
 *
 * <p>安装/启动的入口在主界面的大按钮和下载中心的「开始下载」上，
 * 这里只统一展示进度（实现 {@link LaunchController.LaunchUi}），
 * 并通过 {@link #busyProperty()} 让各入口在任务进行中自动禁用。</p>
 *
 * <p>任务进行中出现「取消」；游戏已拉起后变成「终止游戏」，点一下就结束进程。</p>
 */
public final class LaunchBar extends HBox implements LaunchController.LaunchUi {

    public static final String IDLE_STATUS = "就绪 · 选择版本后点击「启动游戏」";

    private final ProgressBar progress = new ProgressBar(0);
    private final Label status = new Label(IDLE_STATUS);
    private final Label percent = new Label("0%");
    private final Button terminateButton = new Button("取消");

    private final BooleanProperty busy = new SimpleBooleanProperty(false);
    /** 游戏进程是否已拉起（区别于「正在下载/安装」）。 */
    private final BooleanProperty running = new SimpleBooleanProperty(false);

    private Runnable onIdle = () -> {
    };
    private Runnable onTerminate = () -> {
    };

    public LaunchBar() {
        getStyleClass().add("launch-bar");
        setAlignment(Pos.CENTER_LEFT);
        setSpacing(14);

        progress.getStyleClass().add("launch-progress");
        progress.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(progress, Priority.ALWAYS);
        status.getStyleClass().add("launch-status");
        percent.getStyleClass().add("launch-status");

        VBox info = new VBox(status, progress);
        info.setSpacing(8);
        HBox.setHgrow(info, Priority.ALWAYS);

        VBox percentBox = new VBox(percent);
        percentBox.setAlignment(Pos.CENTER);
        percent.setMinWidth(44);

        terminateButton.getStyleClass().add("terminate-button");
        terminateButton.setFocusTraversable(false);
        terminateButton.setOnAction(e -> onTerminate.run());
        terminateButton.setVisible(false);
        terminateButton.setManaged(false);

        busy.addListener((o, a, b) -> refreshTerminateButton());
        running.addListener((o, a, b) -> refreshTerminateButton());

        getChildren().addAll(info, terminateButton, percentBox);
    }

    private void refreshTerminateButton() {
        boolean show = busy.get();
        terminateButton.setVisible(show);
        terminateButton.setManaged(show);
        terminateButton.setText(running.get() ? "终止游戏" : "取消");
    }

    public ReadOnlyBooleanProperty busyProperty() {
        return busy;
    }

    public boolean isBusy() {
        return busy.get();
    }

    public boolean isRunning() {
        return running.get();
    }

    /** 任务结束后（成功或失败）回调一次，界面用它刷新已安装列表。 */
    public void setOnIdle(Runnable onIdle) {
        this.onIdle = onIdle == null ? () -> {
        } : onIdle;
    }

    /** 点「取消 / 终止游戏」时的回调。 */
    public void setOnTerminate(Runnable onTerminate) {
        this.onTerminate = onTerminate == null ? () -> {
        } : onTerminate;
    }

    public void setStatus(String text) {
        status.setText(text);
    }

    /** 任务开始：清进度、进入不确定态、置 busy。 */
    public void begin(String text) {
        running.set(false);
        busy.set(true);
        progress.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
        percent.setText("…");
        status.setText(text);
    }

    /** 外部强制复位（例如切换游戏目录后）。 */
    public void reset(String text) {
        running.set(false);
        busy.set(false);
        progress.setProgress(0);
        percent.setText("0%");
        status.setText(text);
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

    /**
     * 游戏已在运行：保持 busy（按钮禁用、不允许重复启动），进度条归零，
     * 不触发 onIdle —— 否则状态文字会被刷回「点击启动」，让人误以为没启动。
     */
    @Override
    public void showRunning(String text) {
        running.set(true);
        busy.set(true);
        progress.setProgress(0);
        percent.setText("");
        status.setText(text);
    }

    @Override
    public void showFinished(String text, boolean success) {
        running.set(false);
        busy.set(false);
        progress.setProgress(success ? 1.0 : 0.0);
        percent.setText(success ? "100%" : "0%");
        status.setText(text);
        onIdle.run();
    }
}
