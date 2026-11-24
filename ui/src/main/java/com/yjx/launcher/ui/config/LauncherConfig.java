package com.yjx.launcher.ui.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.List;

/**
 * 启动器自身配置：当前使用的游戏目录。
 *
 * <p>配置写在 {@code ~/.ylauncher/launcher.properties}，UTF-8 明文 {@code key=value}
 * （刻意不走 {@link java.util.Properties} 的 ISO-8859-1 转义，含中文的目录不会乱码）。</p>
 *
 * <p>游戏目录优先级：{@code -Dylauncher.gameDir=...} &gt; 配置文件 &gt; 默认 {@code ~/.ylauncher/.minecraft}。
 * 配置里记录的路径已经不存在时视为无效，回退默认目录（自动创建）。</p>
 */
public final class LauncherConfig {

    private static final String CONFIG_DIR = ".ylauncher";
    private static final String CONFIG_FILE = "launcher.properties";
    private static final String KEY_GAME_DIR = "gameDir";
    private static final String SYSTEM_PROPERTY = "ylauncher.gameDir";

    private LauncherConfig() {
    }

    public static Path configPath() {
        return Paths.get(System.getProperty("user.home"), CONFIG_DIR, CONFIG_FILE);
    }

    /** 默认游戏目录：{@code ~/.ylauncher/.minecraft}。 */
    public static Path defaultGameDir() {
        return Paths.get(System.getProperty("user.home"), CONFIG_DIR, ".minecraft")
                .toAbsolutePath().normalize();
    }

    /** 配置里记录的游戏目录；没有配置、读取失败或路径不存在时返回 null。 */
    public static Path savedGameDir() {
        Path config = configPath();
        if (!Files.isRegularFile(config)) {
            return null;
        }
        try {
            List<String> lines = Files.readAllLines(config, StandardCharsets.UTF_8);
            for (String raw : lines) {
                String line = raw.strip();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                int eq = line.indexOf('=');
                if (eq <= 0 || !KEY_GAME_DIR.equals(line.substring(0, eq).strip())) {
                    continue;
                }
                String value = line.substring(eq + 1).strip();
                if (value.isEmpty()) {
                    return null;
                }
                Path path = Paths.get(value);
                return Files.isDirectory(path) ? path.toAbsolutePath().normalize() : null;
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
        return null;
    }

    /** 记录游戏目录；写入失败只影响下次启动，不打扰调用方。 */
    public static void saveGameDir(Path dir) {
        if (dir == null) {
            return;
        }
        Path config = configPath();
        String content = "# YLauncher 启动器配置（UTF-8）\n"
                + KEY_GAME_DIR + "=" + dir.toAbsolutePath().normalize() + "\n";
        try {
            Files.createDirectories(config.getParent());
            Files.writeString(config, content, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        } catch (IOException | RuntimeException ignored) {
            // 配置写不进去时本次会话仍然用新目录，只是下次启动会回退
        }
    }

    /**
     * 启动时解析游戏目录：-D 覆盖 &gt; 配置文件（路径必须存在）&gt; 默认目录。
     * 默认目录会被自动创建。
     */
    public static Path resolveGameDir() {
        String override = System.getProperty(SYSTEM_PROPERTY);
        if (override != null && !override.isBlank()) {
            return Paths.get(override.strip()).toAbsolutePath().normalize();
        }
        Path saved = savedGameDir();
        if (saved != null) {
            return saved;
        }
        Path fallback = defaultGameDir();
        try {
            Files.createDirectories(fallback);
        } catch (IOException | RuntimeException ignored) {
            // 创建失败留给 LauncherService 在安装时报错
        }
        return fallback;
    }
}
