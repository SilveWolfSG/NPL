package com.yjx.launcher.ui.background;

import javafx.scene.image.Image;
import javafx.stage.FileChooser;
import javafx.stage.Window;

import java.io.File;
import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * 背景切换逻辑：启动加载、用户自选（FileChooser + 持久化）、恢复默认。
 * 任何一步失败都回退内置背景，只通过 statusSink 报告中文提示，不抛异常。
 */
public final class BackgroundManager {

    private final BackgroundView view;
    private final Consumer<String> statusSink;

    public BackgroundManager(BackgroundView view, Consumer<String> statusSink) {
        this.view = view;
        this.statusSink = statusSink;
    }

    /** 启动时调用：配置存在且图片可读就用自定义，否则回退内置默认背景。 */
    public void loadInitial() {
        Path saved = BackgroundStore.savedCustomPath();
        Image custom = saved == null ? null : BackgroundStore.loadFile(saved);
        if (custom != null) {
            view.setImage(custom);
            return;
        }
        boolean hasDefault = applyDefault();
        if (saved != null) {
            report(hasDefault ? "自定义背景不可用，已回退默认背景" : "背景图加载失败");
        }
    }

    /** 弹出文件选择框，选中后立即替换并写入配置。 */
    public void change(Window owner) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("选择背景图片");
        chooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("图片文件 (*.jpg, *.jpeg, *.png, *.webp)",
                        "*.jpg", "*.jpeg", "*.png", "*.webp"),
                new FileChooser.ExtensionFilter("所有文件", "*.*"));

        Path current = BackgroundStore.savedCustomPath();
        if (current != null && current.getParent() != null && current.getParent().toFile().isDirectory()) {
            chooser.setInitialDirectory(current.getParent().toFile());
        }

        File file = chooser.showOpenDialog(owner);
        if (file == null) {
            return;
        }
        Path path = file.toPath();
        BackgroundStore.saveCustomPath(path);

        Image loaded = BackgroundStore.loadFile(path);
        if (loaded != null) {
            view.setImage(loaded);
            report("背景已更换：" + file.getName());
        } else {
            applyDefault();
            report("该图片无法加载（格式不支持或文件损坏），已使用默认背景");
        }
    }

    /** 清掉配置并回到内置背景。 */
    public void reset() {
        BackgroundStore.clearCustomPath();
        applyDefault();
        report("已恢复默认背景");
    }

    private boolean applyDefault() {
        Image image = BackgroundStore.defaultImage();
        if (image == null) {
            return false;
        }
        view.setImage(image);
        return true;
    }

    private void report(String message) {
        if (statusSink != null) {
            statusSink.accept(message);
        }
    }
}
