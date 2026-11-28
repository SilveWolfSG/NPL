package com.yjx.launcher.ui.background;

import javafx.scene.image.Image;
import javafx.stage.FileChooser;
import javafx.stage.Window;

import java.io.File;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * 背景切换逻辑：启动加载、用户自选（FileChooser → 框选显示区域 → 持久化参数）、恢复默认。
 *
 * <p>不切图：只把「原图路径 + 焦点归一化坐标 + 缩放」写进 {@code background.properties}，
 * {@link BackgroundView} 每次布局时按当前窗口尺寸重新计算，所以窗口怎么缩放焦点都不会错位。</p>
 *
 * <p>任何一步失败都回退内置背景，只通过 statusSink 报告中文提示，不抛异常。</p>
 */
public final class BackgroundManager {

    /** 右侧背景区的像素尺寸（裁剪对话框的选框比例按它算）。 */
    public interface AreaSize {
        double width();

        double height();
    }

    private final BackgroundView view;
    private final Consumer<String> statusSink;
    private final AreaSize areaSize;

    public BackgroundManager(BackgroundView view, Consumer<String> statusSink, AreaSize areaSize) {
        this.view = view;
        this.statusSink = statusSink;
        this.areaSize = areaSize;
    }

    /** 启动时调用：配置存在且图片可读就用「原图 + 焦点 + 缩放」，否则回退内置默认背景。 */
    public void loadInitial() {
        BackgroundStore.FocusSettings settings = BackgroundStore.loadSettings();
        Image custom = settings == null ? null : BackgroundStore.loadFile(settings.imagePath());
        if (custom != null) {
            view.setImage(custom, settings.focusX(), settings.focusY(), settings.zoom());
            return;
        }
        boolean hasDefault = applyDefault();
        if (settings != null) {
            report(hasDefault ? "自定义背景不可用，已回退默认背景" : "背景图加载失败");
        }
    }

    /** 选图 → 框选显示区域 → 记住焦点/缩放并立即应用。 */
    public void change(Window owner) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("选择背景图片");
        chooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("图片文件 (*.jpg, *.jpeg, *.png, *.webp)",
                        "*.jpg", "*.jpeg", "*.png", "*.webp"),
                new FileChooser.ExtensionFilter("所有文件", "*.*"));

        Path current = BackgroundStore.loadSettings() == null
                ? null : BackgroundStore.loadSettings().imagePath();
        if (current != null && current.getParent() != null && current.getParent().toFile().isDirectory()) {
            chooser.setInitialDirectory(current.getParent().toFile());
        }

        File file = chooser.showOpenDialog(owner);
        if (file == null) {
            return;
        }
        Path path = file.toPath();
        if ("webp".equals(extensionOf(path))) {
            report("暂不支持 webp 背景，请换用 png / jpg 图片");
            return;
        }
        Image image = BackgroundStore.loadFile(path);
        if (image == null) {
            report("该图片无法加载（格式不支持或文件损坏），背景未更改");
            return;
        }

        double width = areaSize == null ? 0 : areaSize.width();
        double height = areaSize == null ? 0 : areaSize.height();
        double aspect = (width > 0 && height > 0) ? width / height : 16.0 / 9.0;

        BackgroundCropDialog dialog = new BackgroundCropDialog(owner, image, aspect, width, height);
        Optional<BackgroundCropDialog.Focus> picked = dialog.showAndWait();
        if (picked.isEmpty()) {
            report("已取消更换背景");
            return;
        }
        BackgroundCropDialog.Focus focus = picked.get();

        BackgroundStore.saveSettings(path, focus.focusX(), focus.focusY(), focus.zoom());
        view.setImage(image, focus.focusX(), focus.focusY(), focus.zoom());
        report(String.format(Locale.ROOT, "背景已更换（焦点 %.0f%%, %.0f%% · 缩放 %.2fx）：%s",
                focus.focusX() * 100, focus.focusY() * 100, focus.zoom(), file.getName()));
    }

    /** 清掉配置（含旧版残留文件），回到内置背景。 */
    public void reset() {
        BackgroundStore.clearCustom();
        applyDefault();
        report("已恢复默认背景");
    }

    private boolean applyDefault() {
        Image image = BackgroundStore.defaultImage();
        if (image == null) {
            return false;
        }
        // 默认壁纸人物偏左，往右挪一点让主体更居中（焦点越靠左，图片整体越往右）
        view.setImage(image, 0.36, 0.5, 1.0);
        return true;
    }

    private static String extensionOf(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private void report(String message) {
        if (statusSink != null) {
            statusSink.accept(message);
        }
    }
}
