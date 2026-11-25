package com.yjx.launcher.ui.view;

import javafx.animation.PauseTransition;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;
import javafx.util.Duration;

/**
 * 空指针彩蛋：先装成真的崩溃（等宽字体的 NPE 堆栈、暗红色调），2 秒后自动变成玩笑。
 *
 * <p>触发点是左栏头像连点 7 次（见 {@code AccountPane}）。对话框无系统标题栏，
 * 整块卡片可拖动；2 秒计时不能让内容一直装成崩溃，所以用 {@link PauseTransition}
 * 在固定时间点切换文案和配色。</p>
 */
public final class EasterEggDialog {

    private static final String TRACE = String.join("\n",
            "java.lang.NullPointerException: Cannot invoke \"com.mojang.authlib.GameProfile.getName()\" because \"profile\" is null",
            "\tat com.yjx.launcher.ui.AccountPane.renderAvatar(AccountPane.java:214)",
            "\tat com.yjx.launcher.ui.LaunchController.launchSelected(LaunchController.java:131)",
            "\tat javafx.event.EventHandler.handle(EventHandler.java:1)",
            "\tat javafx.scene.control.Button.fire(Button.java:203)",
            "\tat com.sun.javafx.scene.control.behavior.ButtonBehavior.mouseReleased(ButtonBehavior.java:206)",
            "\tat javafx.scene.Scene$MouseHandler.process(Scene.java:3983)",
            "\tat javafx.scene.Scene.processMouseEvent(Scene.java:1880)",
            "\tat javafx.stage.Window$1.handle(Window.java:265)",
            "\tat javafx.event.Event.fireEvent(Event.java:198)",
            "\tat javafx.scene.control.ButtonBase$2.handle(ButtonBase.java:875)",
            "\tat com.sun.javafx.scene.control.inputmap.InputMap.handle(InputMap.java:274)",
            "\tat javafx.event.CompositeEventHandler.dispatchBubblingEvent(CompositeEventHandler.java:86)",
            "\tat com.sun.javafx.tk.quantum.QuantumToolkit.runWithoutRenderLock(QuantumToolkit.java:424)");

    private final Stage stage = new Stage();
    private final VBox card = new VBox(14);
    private final Label titleLabel = new Label("NullPointerException");
    private final Label bodyLabel = new Label(TRACE);
    private final Label signatureLabel = new Label("-- NullPointer Launcher");
    private final PauseTransition revealTimer = new PauseTransition(Duration.seconds(2));

    private double dragOffsetX;
    private double dragOffsetY;

    public EasterEggDialog(Window owner) {
        titleLabel.getStyleClass().add("egg-title");
        bodyLabel.getStyleClass().add("egg-trace");
        bodyLabel.setWrapText(true);
        bodyLabel.setMaxWidth(660);
        signatureLabel.getStyleClass().add("egg-signature");
        signatureLabel.setVisible(false);
        signatureLabel.setManaged(false);

        card.getStyleClass().addAll("egg-card", "egg-crash");
        card.setPadding(new Insets(20, 22, 16, 22));
        card.setMaxWidth(720);

        Button ok = new Button("确定");
        ok.getStyleClass().add("ghost-button");
        ok.setOnAction(e -> close());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox footer = new HBox(spacer, ok);
        footer.setAlignment(Pos.CENTER_RIGHT);

        card.getChildren().addAll(titleLabel, bodyLabel, signatureLabel, footer);

        StackPane root = new StackPane(card);
        root.getStyleClass().add("egg-root");
        root.setPadding(new Insets(16));
        root.setPickOnBounds(true);

        Scene scene = new Scene(root, 760, 400);
        scene.setFill(Color.TRANSPARENT);
        var css = EasterEggDialog.class.getResource("/com/yjx/launcher/ui/launcher.css");
        if (css != null) {
            scene.getStylesheets().add(css.toExternalForm());
        }

        stage.initOwner(owner);
        stage.initStyle(StageStyle.TRANSPARENT);
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.setTitle("NullPointerException");
        stage.setResizable(false);
        stage.setScene(scene);
        com.yjx.launcher.ui.config.UiTheme.decorate(scene.getRoot());

        // 整块卡片可拖动（没有系统标题栏）
        card.setOnMousePressed(e -> {
            dragOffsetX = e.getSceneX();
            dragOffsetY = e.getSceneY();
        });
        card.setOnMouseDragged(e -> {
            stage.setX(e.getScreenX() - dragOffsetX);
            stage.setY(e.getScreenY() - dragOffsetY);
        });

        revealTimer.setOnFinished(e -> revealJoke());
    }

    /** 打开并开始 2 秒倒计时。 */
    public void show() {
        stage.show();
        revealTimer.playFromStart();
    }

    public Stage stage() {
        return stage;
    }

    public void close() {
        revealTimer.stop();
        if (stage.isShowing()) {
            stage.close();
        }
    }

    // ===== 内部 =====

    private void revealJoke() {
        card.getStyleClass().remove("egg-crash");
        card.getStyleClass().add("egg-joke");
        titleLabel.getStyleClass().remove("egg-title");
        titleLabel.getStyleClass().add("egg-joke-title");

        titleLabel.setText("😏 逗你的");
        bodyLabel.setText("你也被空指针骗到了吧？");
        bodyLabel.getStyleClass().remove("egg-trace");
        bodyLabel.getStyleClass().add("egg-joke-body");
        signatureLabel.setVisible(true);
        signatureLabel.setManaged(true);
    }
}
