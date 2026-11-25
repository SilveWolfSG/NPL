package com.yjx.launcher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;

/**
 * 启动器的本地数据目录。
 *
 * <p>正式名为 NullPointer Launcher，所以目录是 {@code ~/.nullpointer}。
 * 早期版本用的是 {@code ~/.ylauncher}，这里做一次性迁移：
 * 新目录不存在、旧目录存在时，把旧目录整棵拷过去，用户的游戏目录、
 * 选中版本、背景参数、账号都保留。</p>
 */
public final class AppPaths {

    private static final String NEW_DIR = ".nullpointer";
    private static final String LEGACY_DIR = ".ylauncher";

    private AppPaths() {
    }

    /** 配置根目录（自动创建，含旧目录迁移）。 */
    public static Path configDir() {
        Path home = Paths.get(System.getProperty("user.home"));
        Path dir = home.resolve(NEW_DIR);
        Path legacy = home.resolve(LEGACY_DIR);

        if (!Files.exists(dir) && Files.isDirectory(legacy)) {
            migrate(legacy, dir);
        }
        try {
            Files.createDirectories(dir);
        } catch (IOException ignored) {
            // 建不出来时调用方各自兜底
        }
        return dir;
    }

    /** 旧目录（迁移后仍保留，不删，免得用户意外丢东西）。 */
    public static Path legacyDir() {
        return Paths.get(System.getProperty("user.home"), LEGACY_DIR);
    }

    private static void migrate(Path from, Path to) {
        try {
            Files.createDirectories(to);
            Files.walk(from).forEach(src -> {
                try {
                    Path rel = from.relativize(src);
                    Path dst = to.resolve(rel.toString());
                    if (Files.isDirectory(src)) {
                        Files.createDirectories(dst);
                    } else {
                        Files.createDirectories(dst.getParent());
                        Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (IOException ignored) {
                    // 单个文件失败不阻断整体迁移
                }
            });
        } catch (IOException ignored) {
            // 迁移失败就让新目录以空配置启动
        }
    }
}
