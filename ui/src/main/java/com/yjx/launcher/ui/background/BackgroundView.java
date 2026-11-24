package com.yjx.launcher.ui.background;

import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.scene.shape.Rectangle;

/**
 * 主窗口底层背景：ImageView 等比缩放裁剪铺满（等价 CSS background-size: cover），
 * 上面盖一层半透明深色遮罩保证文字可读。
 */
public final class BackgroundView extends Pane {

    private final ImageView imageView = new ImageView();
    private final Region mask = new Region();

    public BackgroundView() {
        getStyleClass().add("background-view");
        setMinSize(0, 0);

        imageView.setManaged(false);
        imageView.setPreserveRatio(true);
        imageView.setSmooth(true);
        imageView.setMouseTransparent(true);

        mask.getStyleClass().add("background-mask");
        mask.setManaged(false);

        // 超出窗口的部分裁掉，避免图片溢出
        Rectangle clip = new Rectangle();
        clip.widthProperty().bind(widthProperty());
        clip.heightProperty().bind(heightProperty());
        setClip(clip);

        widthProperty().addListener((obs, oldValue, newValue) -> requestLayout());
        heightProperty().addListener((obs, oldValue, newValue) -> requestLayout());

        getChildren().addAll(imageView, mask);
    }

    public void setImage(Image image) {
        imageView.setImage(image);
        requestLayout();
    }

    public Image getImage() {
        return imageView.getImage();
    }

    @Override
    protected void layoutChildren() {
        double width = getWidth();
        double height = getHeight();
        mask.resizeRelocate(0, 0, width, height);

        Image image = imageView.getImage();
        if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0 || width <= 0 || height <= 0) {
            return;
        }
        // cover：取长边比例作为缩放系数，短边溢出部分被裁剪
        double scale = Math.max(width / image.getWidth(), height / image.getHeight());
        double shownWidth = image.getWidth() * scale;
        double shownHeight = image.getHeight() * scale;
        imageView.setFitWidth(shownWidth);
        imageView.setFitHeight(shownHeight);
        imageView.relocate((width - shownWidth) / 2.0, (height - shownHeight) / 2.0);
    }
}
