package com.yjx.launcher.ui.view;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

/**
 * 删除版本确认遮罩层：直接叠在主窗口上（不是独立窗口），背景压暗、卡片居中。
 *
 * <p>用主窗口内遮罩而不是 TRANSPARENT Stage：透明窗口在部分环境下会退化成不透明白底，
 * 遮罩层则跟设置面板同一套机制，稳定且能正确透出被压暗的界面。</p>
 *
 * <p>确认按钮 3 秒倒计时：倒计时期间灰色禁用、按钮上显示剩余秒数（3→2→1），
 * 结束后变红色可点。取消 / 点遮罩都关闭。</p>
 */
public final class DeleteVersionOverlay extends StackPane {

    private final Label warn = new Label();
    private final Button cancelButton = new Button("取消");
    private final Button confirmButton = new Button();
    private final Region backdrop = new Region();

    private Runnable onConfirm = () -> {
    };
    private Timeline countdown;
    private int remaining;

    public DeleteVersionOverlay() {
        getStyleClass().add("delete-overlay");
        setVisible(false);
        setManaged(false);

        backdrop.getStyleClass().add("dialog-backdrop");
        // 点遮罩不关闭：删除是不可撤销操作，必须明确点「取消」或「确认删除」，
        // 避免把“点空白关弹窗”误当成确认（或误以为已经删了）
        backdrop.setOnMouseClicked(e -> e.consume());

        buildCard();
    }

    private void buildCard() {
        Label title = new Label("删除版本");
        title.getStyleClass().add("dialog-title");

        warn.getStyleClass().add("dialog-warn");
        warn.setWrapText(true);
        warn.setMaxWidth(430);

        cancelButton.getStyleClass().add("ghost-button");
        cancelButton.setOnAction(e -> hide());

        confirmButton.getStyleClass().add("danger-button");
        confirmButton.setDisable(true);
        confirmButton.setMinWidth(150);
        confirmButton.setOnAction(e -> {
            Runnable action = onConfirm;
            hide();
            action.run();
        });

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox buttons = new HBox(10, spacer, cancelButton, confirmButton);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        VBox card = new VBox(14, title, warn, buttons);
        card.getStyleClass().add("dialog-root");
        card.setPadding(new Insets(22, 24, 18, 24));
        card.setMaxWidth(470);
        card.setMaxHeight(Region.USE_PREF_SIZE);

        getChildren().addAll(backdrop, card);
        StackPane.setAlignment(card, Pos.CENTER);
    }

    // ===== 对外 =====

    /** 显示确认层；用户点「确认删除」后执行 {@code onConfirm}。 */
    public void show(String versionId, Runnable onConfirm) {
        this.onConfirm = onConfirm == null ? () -> {
        } : onConfirm;
        warn.setText("将永久删除版本「" + versionId + "」的整个目录：\n"
                + "存档、Mod、配置数据全部在里面，删除后无法恢复。\n"
                + "如果只是暂时不玩，建议先去「打开版本文件夹」备份。");
        stopCountdown();
        remaining = 3;
        updateCountdownButton();
        setVisible(true);
        setManaged(true);
        toFront();
        startCountdown();
    }

    public void hide() {
        stopCountdown();
        setVisible(false);
        setManaged(false);
    }

    public boolean isOpen() {
        return isVisible();
    }

    // ===== 倒计时 =====

    private void startCountdown() {
        countdown = new Timeline(new KeyFrame(Duration.seconds(1), e -> {
            remaining--;
            if (remaining > 0) {
                updateCountdownButton();
            } else {
                confirmButton.setText("确认删除");
                confirmButton.setDisable(false);
            }
        }));
        countdown.setCycleCount(3);
        countdown.play();
    }

    private void stopCountdown() {
        if (countdown != null) {
            countdown.stop();
            countdown = null;
        }
    }

    private void updateCountdownButton() {
        confirmButton.setText("请先看警告（" + remaining + " 秒）");
        confirmButton.setDisable(true);
    }
}
