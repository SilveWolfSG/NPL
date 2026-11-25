package com.yjx.launcher.ui.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 启动器自身配置：游戏目录 + 上次选中的版本。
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
    private static final String KEY_SELECTED_VERSION = "selectedVersion";
    private static final String KEY_MEMORY = "memoryMb";
    private static final String KEY_THEME = "themeColor";
    private static final String KEY_MICROSOFT_CLIENT_ID = "microsoftClientId";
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

    // ===== 通用 key/value 读写（保留未知键，避免相互覆盖）=====

    private static Map<String, String> readAll() {
        Map<String, String> map = new LinkedHashMap<>();
        Path config = configPath();
        if (!Files.isRegularFile(config)) {
            return map;
        }
        try {
            for (String raw : Files.readAllLines(config, StandardCharsets.UTF_8)) {
                String line = raw.strip();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                int eq = line.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                map.put(line.substring(0, eq).strip(), line.substring(eq + 1).strip());
            }
        } catch (IOException | RuntimeException ignored) {
            // 读不出来当作空配置
        }
        return map;
    }

    private static void writeAll(Map<String, String> map) {
        List<String> lines = new ArrayList<>();
        lines.add("# YLauncher 启动器配置（UTF-8）");
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (e.getValue() != null && !e.getValue().isBlank()) {
                lines.add(e.getKey() + "=" + e.getValue());
            }
        }
        try {
            Path config = configPath();
            Files.createDirectories(config.getParent());
            Files.writeString(config, String.join("\n", lines) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        } catch (IOException | RuntimeException ignored) {
            // 写不进去时本次会话照常工作，只是下次启动会丢
        }
    }

    private static void put(String key, String value) {
        Map<String, String> map = readAll();
        if (value == null || value.isBlank()) {
            map.remove(key);
        } else {
            map.put(key, value);
        }
        writeAll(map);
    }

    // ===== 游戏目录 =====

    /** 配置里记录的游戏目录；没有配置、读取失败或路径不存在时返回 null。 */
    public static Path savedGameDir() {
        String value = readAll().get(KEY_GAME_DIR);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            Path path = Paths.get(value);
            return Files.isDirectory(path) ? path.toAbsolutePath().normalize() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 记录游戏目录；写入失败只影响下次启动。 */
    public static void saveGameDir(Path dir) {
        if (dir == null) {
            return;
        }
        put(KEY_GAME_DIR, dir.toAbsolutePath().normalize().toString());
    }

    // ===== 上次选中的版本 =====

    /** 上次启动时选中的版本 id；没有记录返回 null。 */
    public static String savedSelectedVersion() {
        String v = readAll().get(KEY_SELECTED_VERSION);
        return (v == null || v.isBlank()) ? null : v;
    }

    /** 记住用户选中的版本，下次打开自动选中它。 */
    public static void saveSelectedVersion(String versionId) {
        put(KEY_SELECTED_VERSION, versionId);
    }

    // ===== 最大堆内存（-Xmx） =====

    /** 配置里的最大内存（MB）；没有配置或非法时返回 fallback。 */
    public static int savedMemoryMb(int fallback) {
        String value = readAll().get(KEY_MEMORY);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            int mb = Integer.parseInt(value.strip());
            return mb > 0 ? mb : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    // ===== 左栏主题色 =====

    /** 配置里的主题色（#RRGGBB）；没有配置返回 null。 */
    public static String themeColor() {
        String value = readAll().get(KEY_THEME);
        return (value == null || value.isBlank()) ? null : value.strip();
    }

    /** 记录主题色；传 null 表示清掉（回到默认配色）。 */
    public static void saveThemeColor(String hex) {
        put(KEY_THEME, hex);
    }

    /** 恢复默认配色：删掉 themeColor 键，其他键（gameDir/selectedVersion/memoryMb）保持不动。 */
    public static void clearThemeColor() {
        put(KEY_THEME, null);
    }

    /** 记录最大内存（MB）；写入失败只影响下次启动。 */
    public static void saveMemoryMb(int mb) {
        if (mb > 0) {
            put(KEY_MEMORY, String.valueOf(mb));
        }
    }

    // ===== 微软登录 client_id =====

    /** Azure 公共客户端应用 ID；没配置返回 null。 */
    public static String microsoftClientId() {
        String value = readAll().get(KEY_MICROSOFT_CLIENT_ID);
        return (value == null || value.isBlank()) ? null : value.strip();
    }

    /** 记录 client_id；传 null / 空串表示清除。 */
    public static void saveMicrosoftClientId(String clientId) {
        put(KEY_MICROSOFT_CLIENT_ID, clientId == null ? null : clientId.strip());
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
