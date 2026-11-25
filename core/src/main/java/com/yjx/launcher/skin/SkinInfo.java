package com.yjx.launcher.skin;

import java.nio.file.Path;
import java.util.Locale;

/**
 * 皮肤库里的一个皮肤文件。
 *
 * <p>尺寸只有两种合法形态：64×64（1.8+ 的现代皮肤，带左右手臂 / 腿的第二层）
 * 与 64×32（1.7 及以前的旧版皮肤）。模型（宽臂 Steve / 细臂 Alex）不写进文件，
 * 由应用时选择——见 {@link SkinApplier#MODEL_WIDE} / {@link SkinApplier#MODEL_SLIM}。</p>
 *
 * @param name   皮肤名（文件名去掉 .png）
 * @param file   磁盘路径
 * @param width  图片宽（像素）
 * @param height 图片高（像素）
 * @param bytes  文件大小（字节）
 */
public record SkinInfo(String name, Path file, int width, int height, long bytes) {

    /** 64×64 现代皮肤。 */
    public boolean modern() {
        return width == SkinStore.MODERN_SIZE && height == SkinStore.MODERN_SIZE;
    }

    /** 64×32 旧版皮肤。 */
    public boolean legacy() {
        return width == SkinStore.MODERN_SIZE && height == SkinStore.LEGACY_HEIGHT;
    }

    /** 版本形态的中文标注，如「现代 64×64」「旧版 64×32」。 */
    public String shapeLabel() {
        if (modern()) {
            return "现代 64×64";
        }
        if (legacy()) {
            return "旧版 64×32";
        }
        return width + "×" + height;
    }

    /** 文件大小（KB / MB），列表里第二行的说明用。 */
    public String sizeLabel() {
        if (bytes >= 1024L * 1024) {
            return String.format(Locale.ROOT, "%.2f MB", bytes / 1024.0 / 1024.0);
        }
        if (bytes >= 1024L) {
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        }
        return bytes + " B";
    }
}
