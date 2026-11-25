package com.yjx.launcher.ui.view;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.stage.Stage;

/**
 * 自绘标题栏（无边框窗口用）：左侧图标 + 标题，右侧最小化 / 关闭。
 *
 * <p>拖动 = 记录按下时的场景坐标，拖动时用屏幕坐标减偏移改 stage 位置；
 * 双击 = 最大化/还原。最大化状态下不拖拽（Windows 原生行为也是这样）。</p>
 */
public final class TitleBar extends HBox {

    public static final double HEIGHT = 40;

    private final Stage stage;
    private double dragOffsetX;
    private double dragOffsetY;

    public TitleBar(Stage stage, String title) {
        this.stage = stage;
        getStyleClass().add("title-bar");
        setPrefHeight(HEIGHT);
        setMinHeight(HEIGHT);
        setMaxHeight(HEIGHT);
        setAlignment(Pos.CENTER_LEFT);
        setSpacing(10);
        setPadding(new Insets(0, 8, 0, 12));

        Label titleLabel = new Label(title);
        titleLabel.getStyleClass().add("title-bar-title");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button minimize = windowButton("—", "title-bar-min");
        minimize.setTooltip(new javafx.scene.control.Tooltip("最小化"));
        minimize.setOnAction(e -> stage.setIconified(true));

        Button close = windowButton("✕", "title-bar-close");
        close.setTooltip(new javafx.scene.control.Tooltip("关闭"));
        close.setOnAction(e -> stage.close());

        getChildren().addAll(buildLogo(), titleLabel, spacer, minimize, close);

        setOnMousePressed(e -> {
            if (e.getButton() != MouseButton.PRIMARY || stage.isMaximized()) {
                return;
            }
            dragOffsetX = e.getScreenX() - stage.getX();
            dragOffsetY = e.getScreenY() - stage.getY();
        });
        setOnMouseDragged(e -> {
            if (e.getButton() != MouseButton.PRIMARY || stage.isMaximized()) {
                return;
            }
            stage.setX(e.getScreenX() - dragOffsetX);
            stage.setY(e.getScreenY() - dragOffsetY);
        });
        setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.PRIMARY && e.getClickCount() == 2 && !isOverButton(e.getTarget())) {
                stage.setMaximized(!stage.isMaximized());
            }
        });
    }

    private static ImageView buildLogo() {
        ImageView logo = new ImageView();
        try {
            var resource = TitleBar.class.getResource("/com/yjx/launcher/ui/logo.png");
            if (resource != null) {
                logo.setImage(new Image(resource.toExternalForm(), true));
                logo.setFitWidth(22);
                logo.setFitHeight(22);
                logo.setPreserveRatio(true);
                logo.setSmooth(true);
            }
        } catch (RuntimeException ignored) {
            // 图标加载失败不影响标题栏
        }
        logo.getStyleClass().add("title-bar-logo");
        return logo;
    }

    private static Button windowButton(String text, String styleClass) {
        Button button = new Button(text);
        button.getStyleClass().addAll("title-bar-button", styleClass);
        button.setFocusTraversable(false);
        return button;
    }

    private static boolean isOverButton(Object target) {
        return target instanceof javafx.scene.Node node
                && node.getStyleClass().contains("title-bar-button");
    }
}
