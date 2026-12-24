package com.yjx.launcher.ui.background;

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
    /** 有选图/解码在进行：防止重复点「更换背景」叠出多个裁剪对话框。 */
    private boolean loading;
    /** 背景加载代次：恢复默认或重新选图后，更早的异步解码结果作废。只在 JavaFX 线程读写。 */
    private long loadGeneration;

    public BackgroundManager(BackgroundView view, Consumer<String> statusSink, AreaSize areaSize) {
        this.view = view;
        this.statusSink = statusSink;
        this.areaSize = areaSize;
    }

    /** 启动时调用：配置存在且图片可读就用「原图 + 焦点 + 缩放」，否则回退内置默认背景。 */
    public void loadInitial() {
        BackgroundStore.FocusSettings settings = BackgroundStore.loadSettings();
        long gen = ++loadGeneration;
        if (settings == null) {
            // 默认壁纸也走后台解码：启动首帧不用等图片解码完
            BackgroundStore.defaultImageAsync(image -> {
                if (image != null && gen == loadGeneration) {
                    view.setImage(image, 0.36, 0.5, 1.0);
                }
            });
            return;
        }
        // 自定义壁纸可能是几千万像素的原图：后台解码，完成后回 JavaFX 线程应用
        BackgroundStore.loadFileAsync(settings.imagePath(), custom -> {
            if (gen != loadGeneration) {
                return;
            }
            if (custom != null) {
                view.setImage(custom, settings.focusX(), settings.focusY(), settings.zoom());
                return;
            }
            BackgroundStore.defaultImageAsync(image -> {
                if (gen != loadGeneration) {
                    return;
                }
                if (image != null) {
                    view.setImage(image, 0.36, 0.5, 1.0);
                    report("自定义背景不可用，已回退默认背景");
                } else {
                    report("背景图加载失败");
                }
            });
        });
    }

    /** 选图 → 框选显示区域 → 记住焦点/缩放并立即应用。 */
    public void change(Window owner) {
        if (loading) {
            return;
        }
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
        loading = true;
        long gen = ++loadGeneration;
        report("正在加载背景图片…");
        // 选图后原图解码放后台线程（大图同步解码会冻住界面），完成再弹裁剪对话框
        BackgroundStore.loadFileAsync(path, image -> {
            if (gen != loadGeneration) {
                return;
            }
            if (image == null) {
                loading = false;
                report("该图片无法加载（格式不支持或文件损坏），背景未更改");
                return;
            }
            try {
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
            } finally {
                loading = false;
            }
        });
    }

    /** 清掉配置（含旧版残留文件），回到内置背景。 */
    public void reset() {
        // 作废还在解码的旧请求，避免它晚到后把默认背景又盖回旧图
        loadGeneration++;
        loading = false;
        BackgroundStore.clearCustom();
        applyDefault();
        report("已恢复默认背景");
    }

    private void applyDefault() {
        long gen = loadGeneration;
        BackgroundStore.defaultImageAsync(image -> {
            if (image == null || gen != loadGeneration) {
                return;
            }
            // 默认壁纸人物偏左，往右挪一点让主体更居中（焦点越靠左，图片整体越往右）
            view.setImage(image, 0.36, 0.5, 1.0);
        });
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
