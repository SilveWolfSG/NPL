package com.yjx.launcher.ui.view;

import javafx.animation.TranslateTransition;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

/**
 * 右侧全屏抽屉：从右往左滑入、占满右侧内容区（背景图所在整块）。
 *
 * <p>和「下载进度抽屉」的区别：这个不带胶囊，左上角是「← 返回」按钮，
 * 点返回 / 外部遮罩都没设计——它本身就是整块内容，返回就是滑出去。
 * 每个功能（版本选择 / 下载中心 / 版本设置）各开一个自己的抽屉。</p>
 */
public final class RightDrawer extends StackPane {

    private final Label title = new Label();
    private final Button back = new Button("‹");
    private final StackPane contentHost = new StackPane();
    private final VBox layout;

    private Runnable onClose = () -> {
    };
    private TranslateTransition anim;
    private boolean closing;

    public RightDrawer() {
        getStyleClass().add("right-drawer");
        setVisible(false);
        setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);

        back.getStyleClass().add("drawer-back-button");
        back.setFocusTraversable(false);
        back.setOnAction(e -> close());

        title.getStyleClass().add("drawer-title");
        title.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(title, Priority.ALWAYS);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox header = new HBox(10, back, title);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("drawer-header");

        contentHost.getStyleClass().add("drawer-content");
        VBox.setVgrow(contentHost, Priority.ALWAYS);

        layout = new VBox(header, contentHost);
        getChildren().add(layout);
    }

    /** 固定内容（下载中心 / 版本设置这类常驻页）。 */
    public void setContent(Node content, String titleText) {
        contentHost.getChildren().setAll(content);
        title.setText(titleText);
    }

    /** 动态内容（版本选择这类每次打开重建的列表）。 */
    public void setContent(Node content) {
        contentHost.getChildren().setAll(content);
    }

    public void setOnClose(Runnable action) {
        this.onClose = action == null ? () -> {
        } : action;
    }

    public boolean isOpen() {
        return isVisible();
    }

    /** 打开：从右侧滑入。 */
    public void open(String titleText) {
        if (titleText != null) {
            title.setText(titleText);
        }
        stopAnim();
        closing = false;
        setVisible(true);
        double width = getWidth() > 0 ? getWidth() : 900;
        setTranslateX(width);
        anim = new TranslateTransition(Duration.millis(280), this);
        anim.setToX(0);
        anim.play();
    }

    /**
     * 打开（顶替切换专用）：从右侧滑入，带一点回弹的「果冻」感——
     * 先冲过头一点（-12px），再弹回 0，最后完全静止。
     */
    public void openWithJelly(String titleText) {
        if (titleText != null) {
            title.setText(titleText);
        }
        stopAnim();
        closing = false;
        setVisible(true);
        double width = getWidth() > 0 ? getWidth() : 900;
        setTranslateX(width);

        TranslateTransition slide = new TranslateTransition(Duration.millis(260), this);
        slide.setToX(-12);
        slide.setInterpolator(javafx.animation.Interpolator.EASE_OUT);
        slide.setOnFinished(e -> {
            TranslateTransition back = new TranslateTransition(Duration.millis(130), this);
            back.setToX(0);
            back.setInterpolator(javafx.animation.Interpolator.EASE_BOTH);
            anim = back;
            back.play();
        });
        anim = slide;
        slide.play();
    }

    /** 关闭：滑回右侧。 */
    public void close() {
        if (!isVisible() || closing) {
            return;
        }
        closing = true;
        stopAnim();
        double width = getWidth() > 0 ? getWidth() : 900;
        anim = new TranslateTransition(Duration.millis(220), this);
        anim.setToX(width);
        anim.setOnFinished(e -> {
            setVisible(false);
            setTranslateX(0);
            closing = false;
            onClose.run();
        });
        anim.play();
    }

    /** 立即隐藏（切换抽屉时用，不播滑出动画，避免两个动画交错）。 */
    public void hideImmediately() {
        stopAnim();
        closing = false;
        setVisible(false);
        setTranslateX(0);
    }

    private void stopAnim() {
        if (anim != null) {
            anim.stop();
            anim = null;
        }
    }
}
