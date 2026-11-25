package com.yjx.launcher.ui.view;

import com.yjx.launcher.ui.config.UiTheme;
import javafx.animation.PauseTransition;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;
import javafx.util.Duration;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 删除版本确认弹窗：整窗遮罩变暗，黄色警告块，确认按钮 3 秒倒计时。
 *
 * <p>倒计时期间按钮是<b>灰色禁用态</b>（颜色本身就在说“点不动”），3 秒后变<b>红色</b>可点。
 * 弹窗覆盖整个启动器窗口（无边框透明 Stage + 半透明遮罩），关掉后不影响主窗口。</p>
 *
 * <p>用 {@link #showAndWait()} 拿结果：true = 用户确认删除，false = 取消/关闭。</p>
 */
public final class DeleteVersionDialog {

    private final Stage stage = new Stage();
    private final Button confirmButton = new Button("请先看警告（3 秒）");
    private final AtomicBoolean confirmed = new AtomicBoolean(false);

    public DeleteVersionDialog(Window owner, String versionId) {
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.initStyle(StageStyle.TRANSPARENT);
        stage.setTitle("删除版本");

        if (owner instanceof Stage ownerStage) {
            stage.initOwner(ownerStage);
            // 盖住整个启动器窗口：位置和大小跟 owner 一致
            stage.setX(ownerStage.getX());
            stage.setY(ownerStage.getY());
            stage.setWidth(ownerStage.getWidth());
            stage.setHeight(ownerStage.getHeight());
        } else {
            stage.initOwner(owner);
        }

        StackPane root = buildRoot(versionId);
        Scene scene = new Scene(root);
        String css = UiTheme.stylesheet();
        if (css != null) {
            scene.getStylesheets().add(css);
        }
        UiTheme.decorate(root);
        stage.setScene(scene);

        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                stage.close();
            }
        });

        // 3 秒倒计时：灰色禁用 → 红色可点
        PauseTransition wait = new PauseTransition(Duration.seconds(3));
        wait.setOnFinished(e -> {
            confirmButton.setText("确认删除");
            confirmButton.setDisable(false);
        });
        wait.play();
    }

    /** 显示并等待：true = 确认删除。 */
    public boolean showAndWait() {
        stage.showAndWait();
        return confirmed.get();
    }

    // ===== UI =====

    private StackPane buildRoot(String versionId) {
        Region backdrop = new Region();
        backdrop.getStyleClass().add("dialog-backdrop");

        Label title = new Label("删除版本");
        title.getStyleClass().add("dialog-title");

        Label warn = new Label("将永久删除版本「" + versionId + "」的整个目录：\n"
                + "存档、Mod、配置数据全部在里面，删除后无法恢复。\n"
                + "如果只是暂时不玩，建议先去「打开版本文件夹」备份。");
        warn.getStyleClass().add("dialog-warn");
        warn.setWrapText(true);
        warn.setMaxWidth(430);

        Button cancel = new Button("取消");
        cancel.getStyleClass().add("ghost-button");
        cancel.setOnAction(e -> stage.close());

        confirmButton.getStyleClass().add("danger-button");
        confirmButton.setDisable(true);
        confirmButton.setMinWidth(150);
        confirmButton.setOnAction(e -> {
            confirmed.set(true);
            stage.close();
        });

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox buttons = new HBox(10, spacer, cancel, confirmButton);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        VBox card = new VBox(14, title, warn, buttons);
        card.getStyleClass().add("dialog-root");
        card.setPadding(new Insets(22, 24, 18, 24));
        card.setMaxWidth(470);
        card.setMaxHeight(Region.USE_PREF_SIZE);

        StackPane root = new StackPane(backdrop, card);
        StackPane.setAlignment(card, Pos.CENTER);
        return root;
    }
}
