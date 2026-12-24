package com.yjx.launcher.ui.background;

import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.scene.shape.Rectangle;
import javafx.beans.value.ChangeListener;

/**
 * 右侧背景区：按「cover 基准 × 用户缩放」铺图，并让用户框选的焦点恒定居中。
 *
 * <pre>
 * base  = max(W / iw, H / ih)   // 保证铺满
 * scale = base * zoom           // zoom >= 1
 * dw = iw * scale, dh = ih * scale
 * offsetX = W / 2 - focusX * dw
 * offsetY = H / 2 - focusY * dh
 * </pre>
 *
 * <p>每次布局（窗口缩放）都按当前 {@code (W, H)} 重算 base，所以焦点永远在区域中央，
 * 缩放不会露底也不会错位；容器 clip 到自身大小，超出部分自然裁掉。</p>
 */
public final class BackgroundView extends Pane {

    private final ImageView imageView = new ImageView();
    private final Region mask = new Region();
    /** 后台加载的图片尺寸就绪后要重新布局（setImage 时可能还是 0×0）。 */
    private final ChangeListener<Number> imageSizeListener = (obs, oldValue, newValue) -> requestLayout();

    private double focusX = 0.5;
    private double focusY = 0.5;
    private double zoom = 1.0;

    public BackgroundView() {
        getStyleClass().add("background-view");
        setMinSize(0, 0);

        imageView.setManaged(false);
        imageView.setPreserveRatio(false);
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

    /** 默认整图居中（内置背景用）。 */
    public void setImage(Image image) {
        setImage(image, 0.5, 0.5, 1.0);
    }

    /** 设置图片与显示参数；参数越界会自动收敛。 */
    public void setImage(Image image, double focusX, double focusY, double zoom) {
        this.focusX = Math.max(0.0, Math.min(1.0, focusX));
        this.focusY = Math.max(0.0, Math.min(1.0, focusY));
        this.zoom = Math.max(1.0, zoom);
        Image previous = imageView.getImage();
        if (previous != image) {
            if (previous != null) {
                previous.widthProperty().removeListener(imageSizeListener);
                previous.heightProperty().removeListener(imageSizeListener);
            }
            if (image != null) {
                image.widthProperty().addListener(imageSizeListener);
                image.heightProperty().addListener(imageSizeListener);
            }
        }
        imageView.setImage(image);
        requestLayout();
    }

    /** 只换焦点/缩放（背景图不变），立即重算。 */
    public void setFocus(double focusX, double focusY, double zoom) {
        setImage(imageView.getImage(), focusX, focusY, zoom);
    }

    public Image getImage() {
        return imageView.getImage();
    }

    public double focusX() {
        return focusX;
    }

    public double focusY() {
        return focusY;
    }

    public double zoom() {
        return zoom;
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

        double imageWidth = image.getWidth();
        double imageHeight = image.getHeight();
        double base = Math.max(width / imageWidth, height / imageHeight);
        double scale = base * zoom;
        double displayedWidth = imageWidth * scale;
        double displayedHeight = imageHeight * scale;

        imageView.setFitWidth(displayedWidth);
        imageView.setFitHeight(displayedHeight);
        imageView.relocate(width / 2.0 - focusX * displayedWidth,
                height / 2.0 - focusY * displayedHeight);
    }
}
