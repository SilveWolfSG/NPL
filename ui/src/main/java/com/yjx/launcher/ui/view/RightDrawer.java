package com.yjx.launcher.ui.view;

import javafx.animation.Interpolator;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.Timeline;
import javafx.animation.TranslateTransition;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;
import javafx.util.Duration;

/**
 * 右侧抽屉：占满右侧内容区（壁纸那块），左上角是「‹ 返回」。
 *
 * <p>三种出现/消失方式：</p>
 * <ul>
 *   <li>{@link #open(String)}：首次打开——从右滑入，带一点回弹的果冻感；</li>
 *   <li>{@link #wipeIn(String)}：顶替出现——从左上角向右下角展开；</li>
 *   <li>{@link #wipeOut()}：被顶替消失——从左上角向右下角收起（旧内容一边消失，
 *       新内容一边从左上补上）。</li>
 * </ul>
 * <p>{@link #close()} 是正常关闭（滑回右侧）。</p>
 */
public final class RightDrawer extends StackPane {

    private final Label title = new Label();
    private final Button back = new Button("‹");
    private final StackPane contentHost = new StackPane();
    private final VBox layout;

    private Runnable onClose = () -> {
    };
    private javafx.animation.Animation anim;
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

    /** 首次打开：从右滑入，带一点回弹的果冻感。 */
    public void open(String titleText) {
        if (titleText != null) {
            title.setText(titleText);
        }
        prepareOpen();
        double width = getWidth() > 0 ? getWidth() : 900;
        setTranslateX(width);
        TranslateTransition slide = new TranslateTransition(Duration.millis(300), this);
        slide.setToX(-28);
        slide.setInterpolator(Interpolator.EASE_OUT);
        slide.setOnFinished(e -> {
            TranslateTransition back = new TranslateTransition(Duration.millis(170), this);
            back.setToX(0);
            back.setInterpolator(Interpolator.EASE_BOTH);
            anim = back;
            back.play();
        });
        anim = slide;
        slide.play();
    }

    /** 顶替出现：底板常驻，只让内容从左上角向右下角展开。 */
    public void wipeIn(String titleText) {
        if (titleText != null) {
            title.setText(titleText);
        }
        prepareOpen();
        setTranslateX(0);
        double w = getWidth() > 0 ? getWidth() : 900;
        double h = getHeight() > 0 ? getHeight() : 640;
        Rectangle clip = new Rectangle(0, 0, 0, 0);
        layout.setClip(clip);
        Timeline t = new Timeline(new KeyFrame(Duration.millis(360),
                new KeyValue(clip.widthProperty(), w, Interpolator.EASE_OUT),
                new KeyValue(clip.heightProperty(), h, Interpolator.EASE_OUT)));
        t.setOnFinished(e -> layout.setClip(null));
        anim = t;
        t.play();
    }

    /** 被顶替消失：底板常驻，只让内容从左上角向右下角收起，结束后隐藏。 */
    public void wipeOut() {
        if (!isVisible() || closing) {
            return;
        }
        stopAnim();
        closing = true;
        double w = getWidth() > 0 ? getWidth() : 900;
        double h = getHeight() > 0 ? getHeight() : 640;
        Rectangle clip = new Rectangle(0, 0, w, h);
        layout.setClip(clip);
        Timeline t = new Timeline(new KeyFrame(Duration.millis(360),
                new KeyValue(clip.xProperty(), w, Interpolator.EASE_IN),
                new KeyValue(clip.yProperty(), h, Interpolator.EASE_IN),
                new KeyValue(clip.widthProperty(), 0, Interpolator.EASE_IN),
                new KeyValue(clip.heightProperty(), 0, Interpolator.EASE_IN)));
        t.setOnFinished(e -> {
            layout.setClip(null);
            setVisible(false);
            setTranslateX(0);
            closing = false;
            onClose.run();
        });
        anim = t;
        t.play();
    }

    /** 正常关闭：滑回右侧。 */
    public void close() {
        if (!isVisible() || closing) {
            return;
        }
        closing = true;
        stopAnim();
        double width = getWidth() > 0 ? getWidth() : 900;
        TranslateTransition t = new TranslateTransition(Duration.millis(220), this);
        t.setToX(width);
        t.setOnFinished(e -> {
            setVisible(false);
            setTranslateX(0);
            closing = false;
            onClose.run();
        });
        anim = t;
        t.play();
    }

    /** 立即隐藏（切换时作兜底，不播动画）。 */
    public void hideImmediately() {
        stopAnim();
        closing = false;
        setClip(null);
        setVisible(false);
        setTranslateX(0);
    }

    private void prepareOpen() {
        stopAnim();
        closing = false;
        setClip(null);
        setVisible(true);
        toFront();
    }

    private void stopAnim() {
        if (anim != null) {
            anim.stop();
            anim = null;
        }
    }
}
