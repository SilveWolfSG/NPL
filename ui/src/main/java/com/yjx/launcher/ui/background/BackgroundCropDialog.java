package com.yjx.launcher.ui.background;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.Locale;
import java.util.Optional;

/**
 * 背景裁剪对话框：让用户自己框选要显示在右侧背景区的那一块。
 *
 * <p>选框宽高比锁定为「右侧背景区」的宽高比（打开时传入 {@code (窗口宽-左栏宽):窗口高}）。
 * 支持拖动移动、滚轮或滑杆等比缩放，框外半透明压暗。确定后<b>不切图</b>，只返回
 * {@code (focusX, focusY, zoom)} 三个参数，由 {@link BackgroundView} 每次布局时
 * 按当前窗口尺寸重新计算。</p>
 *
 * <p>换算：<br>
 * focusX = (选框中心 x / 图片宽)，focusY 同理；<br>
 * zoom = cover 基准下的框宽 / 当前框宽（下限 1，小于 1 会露底）。</p>
 */
public final class BackgroundCropDialog {

    /** 显示的图片区域上限（对话框里怎么缩都不超过它）。 */
    private static final double MAX_VIEW_WIDTH = 820;
    private static final double MAX_VIEW_HEIGHT = 440;

    /** 选框在显示坐标下的最小边长。 */
    private static final double MIN_SELECTION = 60;

    private final Image image;
    private final double aspect;
    private final double areaWidth;
    private final double areaHeight;

    private final double displayScale;
    private final double displayWidth;
    private final double displayHeight;

    private final Stage stage = new Stage();
    private final Pane canvas = new Pane();
    private final Rectangle dimTop = dim();
    private final Rectangle dimBottom = dim();
    private final Rectangle dimLeft = dim();
    private final Rectangle dimRight = dim();
    private final Rectangle selectionRect = new Rectangle();
    private final Slider sizeSlider = new Slider(0, 1, 1);
    private final Label sizeLabel = new Label();
    private final Label warnLabel = new Label();

    private final double maxSelWidth;
    private final double minSelWidth;
    private double selX;
    private double selY;
    private double selWidth;
    private double selHeight;
    private double dragOffsetX;
    private double dragOffsetY;
    private boolean syncingSlider;
    private Optional<Focus> result = Optional.empty();

    /** 背景显示参数：焦点归一化坐标 + 额外缩放（>= 1）。 */
    public record Focus(double focusX, double focusY, double zoom) {
    }

    private static Rectangle dim() {
        Rectangle rectangle = new Rectangle();
        rectangle.setFill(Color.rgb(0, 0, 0, 0.55));
        return rectangle;
    }

    public BackgroundCropDialog(Window owner, Image image, double aspect,
                                double areaWidth, double areaHeight) {
        this.image = image;
        this.aspect = aspect > 0 ? aspect : 16.0 / 9.0;
        this.areaWidth = Math.max(1, areaWidth);
        this.areaHeight = Math.max(1, areaHeight);

        double imageWidth = Math.max(1, image.getWidth());
        double imageHeight = Math.max(1, image.getHeight());
        this.displayScale = Math.min(MAX_VIEW_WIDTH / imageWidth, MAX_VIEW_HEIGHT / imageHeight);
        this.displayWidth = Math.round(imageWidth * displayScale);
        this.displayHeight = Math.round(imageHeight * displayScale);

        this.maxSelWidth = Math.min(displayWidth, displayHeight * this.aspect);
        this.minSelWidth = Math.min(maxSelWidth, MIN_SELECTION);
        this.selWidth = maxSelWidth;
        this.selHeight = selWidth / this.aspect;
        this.selX = (displayWidth - selWidth) / 2;
        this.selY = (displayHeight - selHeight) / 2;

        buildUi();
        stage.initOwner(owner);
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.setTitle("选择背景显示区域");
        Scene scene = new Scene(buildRoot(), Math.max(720, displayWidth + 48), displayHeight + 200);
        var css = BackgroundCropDialog.class.getResource("/com/yjx/launcher/ui/launcher.css");
        if (css != null) {
            scene.getStylesheets().add(css.toExternalForm());
        }
        stage.setScene(scene);
        com.yjx.launcher.ui.config.UiTheme.decorate(scene.getRoot());
        stage.setResizable(false);
        stage.setOnCloseRequest(e -> result = Optional.empty());
        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                result = Optional.empty();
                stage.close();
            }
        });
        applySelection();
    }

    // ===== 对外 =====

    /** 模态打开，确定后返回焦点/缩放；取消/关闭返回空。 */
    public Optional<Focus> showAndWait() {
        stage.showAndWait();
        return result;
    }

    /** 预览脚本用：非阻塞打开并留着截图。 */
    public void showForPreview() {
        stage.show();
    }

    public Stage stage() {
        return stage;
    }

    public Optional<Focus> result() {
        return result;
    }

    // ===== UI =====

    private void buildUi() {
        ImageView imageView = new ImageView(image);
        imageView.setFitWidth(displayWidth);
        imageView.setFitHeight(displayHeight);
        imageView.setPreserveRatio(false);
        imageView.setSmooth(true);

        selectionRect.setFill(Color.TRANSPARENT);
        selectionRect.setStroke(Color.web("#7fb0ff"));
        selectionRect.setStrokeWidth(2);
        selectionRect.setArcWidth(6);
        selectionRect.setArcHeight(6);

        canvas.getChildren().addAll(imageView, dimTop, dimBottom, dimLeft, dimRight, selectionRect);
        canvas.setPrefSize(displayWidth, displayHeight);
        canvas.setMinSize(displayWidth, displayHeight);
        canvas.setMaxSize(displayWidth, displayHeight);
        canvas.getStyleClass().add("crop-canvas");

        selectionRect.setOnMousePressed(e -> {
            dragOffsetX = e.getX();
            dragOffsetY = e.getY();
        });
        selectionRect.setOnMouseDragged(e -> {
            var point = canvas.sceneToLocal(e.getSceneX(), e.getSceneY());
            selX = clamp(point.getX() - dragOffsetX, 0, displayWidth - selWidth);
            selY = clamp(point.getY() - dragOffsetY, 0, displayHeight - selHeight);
            applySelection();
        });
        canvas.setOnScroll(e -> {
            if (e.getDeltaY() == 0) {
                return;
            }
            double factor = e.getDeltaY() > 0 ? 1.06 : 1 / 1.06;
            resizeSelection(selWidth * factor);
            e.consume();
        });
    }

    private VBox buildRoot() {
        Label title = new Label("选择背景显示区域");
        title.getStyleClass().add("crop-title");

        Label hint = new Label("拖动选框移动 · 滚轮或下方滑杆调整显示范围 · 选框比例已锁定为右侧背景区比例");
        hint.getStyleClass().add("crop-hint");
        hint.setWrapText(true);

        StackPane canvasBox = new StackPane(canvas);
        canvasBox.getStyleClass().add("crop-canvas-box");
        canvasBox.setAlignment(Pos.CENTER);

        Label sizeTitle = new Label("显示范围");
        sizeTitle.getStyleClass().add("crop-hint");
        sizeSlider.setPrefWidth(320);
        sizeSlider.valueProperty().addListener((obs, oldValue, value) -> {
            if (syncingSlider) {
                return;
            }
            resizeSelection(minSelWidth + (maxSelWidth - minSelWidth) * value.doubleValue());
        });
        sizeLabel.getStyleClass().add("crop-size");
        HBox sizeRow = new HBox(10, sizeTitle, sizeSlider, sizeLabel);
        sizeRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(sizeSlider, Priority.ALWAYS);

        warnLabel.getStyleClass().add("crop-warn");
        warnLabel.setWrapText(true);

        Button cancel = new Button("取消");
        cancel.getStyleClass().add("ghost-button");
        cancel.setOnAction(e -> {
            result = Optional.empty();
            stage.close();
        });
        Button confirm = new Button("确定");
        confirm.getStyleClass().add("crop-confirm");
        confirm.setOnAction(e -> confirmSelection());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox buttons = new HBox(10, spacer, cancel, confirm);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        VBox root = new VBox(12, title, hint, canvasBox, sizeRow, warnLabel, buttons);
        root.getStyleClass().add("crop-root");
        root.setPadding(new Insets(18));
        VBox.setVgrow(canvasBox, Priority.ALWAYS);
        return root;
    }

    // ===== 选区 =====

    private void resizeSelection(double width) {
        double centerX = selX + selWidth / 2;
        double centerY = selY + selHeight / 2;
        double newWidth = clamp(width, minSelWidth, maxSelWidth);
        double newHeight = newWidth / aspect;
        selWidth = newWidth;
        selHeight = newHeight;
        selX = clamp(centerX - newWidth / 2, 0, displayWidth - newWidth);
        selY = clamp(centerY - newHeight / 2, 0, displayHeight - newHeight);
        applySelection();
    }

    private void applySelection() {
        dimTop.setX(0);
        dimTop.setY(0);
        dimTop.setWidth(displayWidth);
        dimTop.setHeight(selY);

        dimBottom.setX(0);
        dimBottom.setY(selY + selHeight);
        dimBottom.setWidth(displayWidth);
        dimBottom.setHeight(Math.max(0, displayHeight - (selY + selHeight)));

        dimLeft.setX(0);
        dimLeft.setY(selY);
        dimLeft.setWidth(selX);
        dimLeft.setHeight(selHeight);

        dimRight.setX(selX + selWidth);
        dimRight.setY(selY);
        dimRight.setWidth(Math.max(0, displayWidth - (selX + selWidth)));
        dimRight.setHeight(selHeight);

        selectionRect.setX(selX);
        selectionRect.setY(selY);
        selectionRect.setWidth(selWidth);
        selectionRect.setHeight(selHeight);

        Focus focus = toFocus();
        sizeLabel.setText(String.format(Locale.ROOT, "缩放 %.2fx · 焦点 %.0f%%, %.0f%%",
                focus.zoom(), focus.focusX() * 100, focus.focusY() * 100));

        if (maxSelWidth > minSelWidth) {
            syncingSlider = true;
            sizeSlider.setValue((selWidth - minSelWidth) / (maxSelWidth - minSelWidth));
            syncingSlider = false;
        }

        double imageWidth = Math.max(1, image.getWidth());
        double imageHeight = Math.max(1, image.getHeight());
        double base = Math.max(areaWidth / imageWidth, areaHeight / imageHeight);
        double effective = base * focus.zoom();
        if (effective > 1.2) {
            warnLabel.setText(String.format(Locale.ROOT,
                    "原图偏小，铺满右侧区域要放大 %.2f 倍，可能略显模糊", effective));
        } else {
            warnLabel.setText("");
        }
    }

    private void confirmSelection() {
        result = Optional.of(toFocus());
        stage.close();
    }

    /**
     * 显示坐标 → (focusX, focusY, zoom)。
     *
     * <p>选框中心归一化即焦点；zoom = cover 基准框宽 / 当前框宽（换算到原图坐标后比较，
     * 与显示缩放无关），下限 1 保证永远铺满。</p>
     */
    private Focus toFocus() {
        double imageWidth = Math.max(1, image.getWidth());
        double imageHeight = Math.max(1, image.getHeight());

        double selImageX = selX / displayScale;
        double selImageY = selY / displayScale;
        double selImageWidth = selWidth / displayScale;

        double focusX = (selImageX + selImageWidth / 2.0) / imageWidth;
        double focusY = (selImageY + (selHeight / displayScale) / 2.0) / imageHeight;

        double coverWidth = imageWidth / imageHeight > aspect ? imageHeight * aspect : imageWidth;
        double zoom = coverWidth / Math.max(1e-6, selImageWidth);

        return new Focus(clamp(focusX, 0, 1), clamp(focusY, 0, 1), Math.max(1.0, zoom));
    }

    private static double clamp(double value, double min, double max) {
        if (max < min) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }
}
