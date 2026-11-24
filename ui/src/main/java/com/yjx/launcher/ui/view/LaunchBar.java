package com.yjx.launcher.ui.view;

import com.yjx.launcher.ui.model.GameVersion;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

/**
 * 底部启动条：进度条 + 状态文字 + 主按钮。
 * 点击只做进度模拟（Timeline 驱动），不包含任何真实下载逻辑。
 */
public final class LaunchBar extends HBox {

    private static final String IDLE_STATUS = "就绪 · 选择版本后点击「下载并启动」";

    private final ProgressBar progress = new ProgressBar(0);
    private final Label status = new Label(IDLE_STATUS);
    private final Label percent = new Label("0%");
    private final Button launchButton = new Button("下载并启动");
    private Timeline sim;
    private GameVersion selected;

    public LaunchBar() {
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
        launchButton.setOnAction(e -> simulateLaunch());

        getChildren().addAll(info, percentBox, launchButton);
    }

    /** 由 LauncherApp 绑定版本列表选择变化。 */
    public void onSelectionChanged(GameVersion version) {
        this.selected = version;
        if (sim == null || sim.getStatus() != javafx.animation.Animation.Status.RUNNING) {
            status.setText(version == null ? IDLE_STATUS : "已选择 " + version.id() + " · " + version.type().label());
        }
    }

    private void simulateLaunch() {
        if (sim != null && sim.getStatus() == javafx.animation.Animation.Status.RUNNING) {
            return;
        }
        progress.setProgress(0);
        percent.setText("0%");
        launchButton.setDisable(true);
        launchButton.setText("启动中…");

        sim = new Timeline(new KeyFrame(Duration.millis(60), e -> {
            double next = Math.min(1.0, progress.getProgress() + 0.012);
            progress.setProgress(next);
            int pct = (int) Math.round(next * 100);
            percent.setText(pct + "%");
            status.setText(phaseText(next, pct) + (selected == null ? "" : " · " + selected.id()));
            if (next >= 1.0) {
                sim.stop();
                launchButton.setDisable(false);
                launchButton.setText("下载并启动");
                status.setText("演示完成：未接入真实下载与启动流程");
            }
        }));
        sim.setCycleCount(Timeline.INDEFINITE);
        sim.play();
    }

    private static String phaseText(double p, int pct) {
        if (p < 0.15) {
            return "正在校验版本文件 " + pct + "%";
        }
        if (p < 0.60) {
            return "正在下载资源文件 assets " + pct + "%";
        }
        if (p < 0.85) {
            return "正在校验库文件完整性 " + pct + "%";
        }
        return "正在组装启动参数 " + pct + "%";
    }
}
