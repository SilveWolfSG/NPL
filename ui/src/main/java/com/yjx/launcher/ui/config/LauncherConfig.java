package com.yjx.launcher.ui.config;

import javafx.scene.paint.Color;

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

    private static final String CONFIG_FILE = "launcher.properties";
    private static final String KEY_GAME_DIR = "gameDir";
    /** 已添加进启动器的游戏目录（最近添加/切换的在前，{@code |} 分隔）。 */
    private static final String KEY_GAME_DIR_HISTORY = "gameDirHistory";
    /** 收藏的版本 id（{@code |} 分隔）。 */
    private static final String KEY_FAVORITES = "favorites";
    private static final String KEY_SELECTED_VERSION = "selectedVersion";
    private static final String KEY_MEMORY = "memoryMb";
    /** 强调色（旧版本里是「左栏底色」，现在语义改成强调色，见 {@link #migrateTheme()}）。 */
    private static final String KEY_THEME = "themeColor";
    /** 基础主题：light / dark。 */
    private static final String KEY_THEME_MODE = "themeMode";
    /** 离线用户名（没配置时回退 {@code user.name}）。 */
    private static final String KEY_OFFLINE_USERNAME = "offlineUsername";
    private static final String KEY_MICROSOFT_CLIENT_ID = "microsoftClientId";
    /** 原版下载源模式：auto / official / custom（见 core 的 DownloadSource）。 */
    private static final String KEY_MOJANG_SOURCE_MODE = "mojangSourceMode";
    /** 原版自定义镜像根（仅 custom 模式用）。 */
    private static final String KEY_MOJANG_SOURCE_BASE = "mojangSourceBase";
    /** Mod 下载源模式：auto / official / custom。 */
    private static final String KEY_MOD_SOURCE_MODE = "modSourceMode";
    /** Mod 自定义镜像根（仅 custom 模式用）。 */
    private static final String KEY_MOD_SOURCE_BASE = "modSourceBase";
    private static final String SYSTEM_PROPERTY = "ylauncher.gameDir";

    private LauncherConfig() {
    }

    public static Path configPath() {
        return com.yjx.launcher.AppPaths.configDir().resolve(CONFIG_FILE);
    }

    /** 默认游戏目录：{@code ~/.nullpointer/.minecraft}。 */
    public static Path defaultGameDir() {
        return com.yjx.launcher.AppPaths.configDir().resolve(".minecraft")
                .toAbsolutePath().normalize();
    }

    // ===== 通用 key/value 读写（保留未知键，避免相互覆盖）=====

    /** 配置键值全量读取（同包的其他配置类直接复用，保留未知键）。 */
    static Map<String, String> readAll() {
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

    /** 全量写回（同包的其他配置类直接复用）。 */
    static void writeAll(Map<String, String> map) {
        List<String> lines = new ArrayList<>();
        lines.add("# NullPointer 启动器配置（UTF-8）");
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (e.getValue() != null && !e.getValue().isBlank()) {
                lines.add(e.getKey() + "=" + e.getValue());
            }
        }
        try {
            Path config = configPath();
            Files.createDirectories(config.getParent());
            // 原子写：避免写到一半断电/杀进程把 launcher.properties 写坏
            com.yjx.launcher.util.AtomicFile.writeString(config, String.join("\n", lines) + "\n");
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

    /** 记录游戏目录；写入失败只影响下次启动。同时记入「最近使用」历史。 */
    public static void saveGameDir(Path dir) {
        if (dir == null) {
            return;
        }
        Path normalized = dir.toAbsolutePath().normalize();
        put(KEY_GAME_DIR, normalized.toString());
        recordGameDirHistory(normalized);
    }

    /**
     * 已添加进启动器的游戏目录（最近添加/切换的在前，最多 8 个，只保留仍然存在的）。
     *
     * <p>切换目录时不用再每次去文件选择器里翻——尤其是同时有几个
     * {.minecraft}（自己的整合包 / 测试目录）的情况。</p>
     */
    public static List<Path> gameDirHistory() {
        List<Path> result = new ArrayList<>();
        String raw = readAll().get(KEY_GAME_DIR_HISTORY);
        if (raw == null || raw.isBlank()) {
            return result;
        }
        for (String part : raw.split("\\|")) {
            if (part.isBlank()) {
                continue;
            }
            try {
                Path path = Paths.get(part).toAbsolutePath().normalize();
                if (Files.isDirectory(path) && !result.contains(path)) {
                    result.add(path);
                }
            } catch (RuntimeException ignored) {
                // 非法路径直接忽略
            }
        }
        return result;
    }

    /** 把目录记入历史（去重、移到最前、上限 8 个）。 */
    private static void recordGameDirHistory(Path dir) {
        List<Path> history = gameDirHistory();
        history.remove(dir);
        history.add(0, dir);
        while (history.size() > 8) {
            history.remove(history.size() - 1);
        }
        StringBuilder sb = new StringBuilder();
        for (Path path : history) {
            if (sb.length() > 0) {
                sb.append('|');
            }
            sb.append(path);
        }
        put(KEY_GAME_DIR_HISTORY, sb.toString());
    }

    // ===== 收藏的版本 =====

    /** 收藏的版本 id 列表。 */
    public static List<String> favorites() {
        String raw = readAll().get(KEY_FAVORITES);
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (String part : raw.split("\\|")) {
            if (!part.isBlank() && !result.contains(part)) {
                result.add(part);
            }
        }
        return result;
    }

    public static boolean isFavorite(String versionId) {
        return versionId != null && favorites().contains(versionId);
    }

    /** 切换收藏状态，返回切换后是否已收藏。 */
    public static boolean toggleFavorite(String versionId) {
        if (versionId == null) {
            return false;
        }
        List<String> list = new ArrayList<>(favorites());
        boolean nowFavorite;
        if (list.remove(versionId)) {
            nowFavorite = false;
        } else {
            list.add(versionId);
            nowFavorite = true;
        }
        put(KEY_FAVORITES, list.isEmpty() ? null : String.join("|", list));
        return nowFavorite;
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

    // ===== 主题：基础主题（light/dark） + 强调色 =====

    /** 配置里的主题色（#RRGGBB，语义 = 强调色）；没有配置返回 null。 */
    public static String themeColor() {
        String value = readAll().get(KEY_THEME);
        return (value == null || value.isBlank()) ? null : value.strip();
    }

    /** 记录强调色；传 null 表示清掉（回到当前主题的默认强调色）。 */
    public static void saveThemeColor(String hex) {
        put(KEY_THEME, hex);
    }

    /** 恢复默认配色：删掉强调色键，其他键（gameDir/selectedVersion/memoryMb…）保持不动。 */
    public static void clearThemeColor() {
        put(KEY_THEME, null);
    }

    /** 配置里的基础主题（light / dark）；没配置返回 null。 */
    public static String themeModeKey() {
        String value = readAll().get(KEY_THEME_MODE);
        return (value == null || value.isBlank()) ? null : value.strip();
    }

    /** 记录基础主题（light / dark）。 */
    public static void saveThemeMode(String key) {
        put(KEY_THEME_MODE, key);
    }

    /**
     * 旧配置迁移：老版本的 {@code themeColor} 是「左栏底色」，没有 {@code themeMode}。
     *
     * <ul>
     *   <li>没有 themeMode：按旧底色的明暗决定基础主题（浅底 → light，深底 → dark）；</li>
     *   <li>旧底色不适合当强调色（太黑 / 太白）：清掉 themeColor，用该主题的默认强调色。</li>
     * </ul>
     *
     * <p>只写一次（themeMode 落盘后就不会再迁移），并且只动这两个键，不覆盖其他配置。</p>
     */
    public static void migrateTheme() {
        String modeKey = themeModeKey();
        String legacy = themeColor();
        if (modeKey == null) {
            String target;
            if (legacy != null) {
                target = LauncherTheme.prefersDarkText(LauncherTheme.fromHex(legacy)) ? "light" : "dark";
            } else {
                target = LauncherTheme.DEFAULT_MODE.key();
            }
            saveThemeMode(target);
        }
        if (legacy != null && !LauncherTheme.isUsableAccent(legacy)) {
            clearThemeColor();
        }
    }

    /** 启动时解析基础主题（配置无效就用默认浅色）。 */
    public static LauncherTheme.Mode resolveThemeMode() {
        LauncherTheme.Mode mode = LauncherTheme.Mode.ofKey(themeModeKey());
        return mode == null ? LauncherTheme.DEFAULT_MODE : mode;
    }

    /** 启动时解析强调色：配置有效就用它，否则用该主题默认强调色。 */
    public static Color resolveAccent(LauncherTheme.Mode mode) {
        String hex = themeColor();
        if (hex == null) {
            return LauncherTheme.accentFor(mode);
        }
        Color color = LauncherTheme.fromHex(hex);
        return LauncherTheme.isUsableAccent(hex) ? color : LauncherTheme.accentFor(mode);
    }

    // ===== 离线用户名 =====

    /** 配置里的离线用户名；没配置返回 null（调用方回退 {@code user.name}）。 */
    public static String offlineUsername() {
        String value = readAll().get(KEY_OFFLINE_USERNAME);
        return (value == null || value.isBlank()) ? null : value.strip();
    }

    /** 记录离线用户名；传 null 表示清掉（回到 {@code user.name}）。 */
    public static void saveOfflineUsername(String name) {
        put(KEY_OFFLINE_USERNAME, name);
    }

    /**
     * 首次运行：配置里还没有游戏目录 / 历史 / 离线用户名（全新安装）。
     *
     * <p>启动器会先弹「欢迎」向导，让用户自己选游戏目录、自己起离线名，
     * 而不是直接拿 Windows 用户名 + 往 C 盘塞一个隐藏目录。</p>
     */
    public static boolean isFirstRun() {
        Map<String, String> all = readAll();
        return !all.containsKey(KEY_GAME_DIR)
                && !all.containsKey(KEY_GAME_DIR_HISTORY)
                && !all.containsKey(KEY_OFFLINE_USERNAME);
    }

    /** 记录最大内存（MB）；写入失败只影响下次启动。 */
    public static void saveMemoryMb(int mb) {
        if (mb > 0) {
            put(KEY_MEMORY, String.valueOf(mb));
        }
    }

    // ===== 微软登录 client_id =====

    /** Azure 公共客户端应用 ID；没配置返回 null。 */
    /**
     * 内置默认 client_id（作者注册的 Azure 公共客户端应用）。
     *
     * <p>留空时要求用户自己在设置里填；填上之后就是「开箱即用」：别人下载启动器直接点正版登录
     * 就能用，不需要各自注册。</p>
     *
     * <p><b>注意：这个值不要写死进源码仓库</b>（会公开泄露）。打包脚本 build-exe.ps1 会在
     * 「构建时」把 ID 注入到 classpath 资源 {@code com/yjx/launcher/ui/client-id.properties}，
     * 源码里只保留空常量。解析顺序：设置里填的 → 构建注入的资源 → 这里的常量。</p>
     */
    public static final String DEFAULT_MICROSOFT_CLIENT_ID = "";

    /** 读取构建时注入的 client_id（打包脚本生成，不存在于源码仓库）。 */
    private static String clientIdFromBuild() {
        try (java.io.InputStream in = LauncherConfig.class.getResourceAsStream(
                "/com/yjx/launcher/ui/client-id.properties")) {
            if (in == null) {
                return null;
            }
            java.util.Properties properties = new java.util.Properties();
            properties.load(in);
            String value = properties.getProperty("clientId");
            return value == null || value.isBlank() ? null : value.strip();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 启动器版本号（远程更新提示用）。
     */
    public static final String APP_VERSION = "0.1.1";

    /** 远程配置地址（公开 JSON）；为空表示不检查。 */
    private static final String KEY_REMOTE_CONFIG_URL = "remoteConfigUrl";

    /** 账号身份偏好：true = 正版账号已登录但当前用离线身份（热切换）。 */
    private static final String KEY_PREFER_OFFLINE = "preferOffline";

    /** 当前是否偏好离线身份（正版令牌仍然保留，可随时切回）。 */
    public static boolean preferOffline() {
        String value = readAll().get(KEY_PREFER_OFFLINE);
        return value != null && "true".equalsIgnoreCase(value.strip());
    }

    public static void savePreferOffline(boolean preferOffline) {
        put(KEY_PREFER_OFFLINE, preferOffline ? "true" : null);
    }

    /** 新下载版本默认简体中文（默认开启：默认值就是「开」，只有关掉才写 false）。 */
    private static final String KEY_DEFAULT_CHINESE = "defaultChinese";

    /** 新下载的版本是否自动设成简体中文（写 gameDir 的 options.txt）。 */
    public static boolean defaultChinese() {
        String value = readAll().get(KEY_DEFAULT_CHINESE);
        return value == null || !"false".equalsIgnoreCase(value.strip());
    }

    public static void saveDefaultChinese(boolean enabled) {
        put(KEY_DEFAULT_CHINESE, enabled ? null : "false");
    }

    /** 远程配置地址：用户设置里填的非空值优先（方便测试），否则用代码里的常量。 */
    public static String remoteConfigUrl() {
        String value = readAll().get(KEY_REMOTE_CONFIG_URL);
        if (value != null && !value.isBlank()) {
            return value.strip();
        }
        return REMOTE_CONFIG_URL.isBlank() ? "" : REMOTE_CONFIG_URL.strip();
    }

    public static void saveRemoteConfigUrl(String url) {
        put(KEY_REMOTE_CONFIG_URL, url == null ? null : url.strip());
    }

    /**
     * 内置远程配置地址（公开的 JSON，放公告 / 新版本信息）。
     *
     * <p>留空时不在启动器里检查；填上之后所有用户共享同一份配置。
     * 建议放一个公开仓库的 raw 地址（如 GitHub 的 raw.githubusercontent.com）。</p>
     */
    public static final String REMOTE_CONFIG_URL = "";

    public static String microsoftClientId() {
        String value = readAll().get(KEY_MICROSOFT_CLIENT_ID);
        if (value != null && !value.isBlank()) {
            return value.strip();
        }
        String built = clientIdFromBuild();
        if (built != null) {
            return built;
        }
        return DEFAULT_MICROSOFT_CLIENT_ID.isBlank() ? null : DEFAULT_MICROSOFT_CLIENT_ID.strip();
    }

    /** 记录 client_id；传 null / 空串表示清除。 */
    public static void saveMicrosoftClientId(String clientId) {
        put(KEY_MICROSOFT_CLIENT_ID, clientId == null ? null : clientId.strip());
    }

    // ===== 下载源（原版 / Mod 各自一套）=====

    /** 原版下载源模式键（auto / official / custom）；没配置返回 {@code "auto"}。 */
    public static String mojangSourceModeKey() {
        String value = readAll().get(KEY_MOJANG_SOURCE_MODE);
        return (value == null || value.isBlank()) ? "auto" : value.strip();
    }

    /** 记录原版下载源模式；传 null / 空串表示回到默认（auto）。 */
    public static void saveMojangSourceMode(String key) {
        put(KEY_MOJANG_SOURCE_MODE, key == null ? null : key.strip());
    }

    /** 原版自定义镜像根；没配置返回空串。 */
    public static String mojangSourceBase() {
        String value = readAll().get(KEY_MOJANG_SOURCE_BASE);
        return (value == null) ? "" : value.strip();
    }

    /** 记录原版自定义镜像根；传 null / 空串表示清掉。 */
    public static void saveMojangSourceBase(String base) {
        put(KEY_MOJANG_SOURCE_BASE, base == null ? null : base.strip());
    }

    /** Mod 下载源模式键（auto / official / custom）；没配置返回 {@code "auto"}。 */
    public static String modSourceModeKey() {
        String value = readAll().get(KEY_MOD_SOURCE_MODE);
        return (value == null || value.isBlank()) ? "auto" : value.strip();
    }

    /** 记录 Mod 下载源模式；传 null / 空串表示回到默认（auto）。 */
    public static void saveModSourceMode(String key) {
        put(KEY_MOD_SOURCE_MODE, key == null ? null : key.strip());
    }

    /** Mod 自定义镜像根；没配置返回空串。 */
    public static String modSourceBase() {
        String value = readAll().get(KEY_MOD_SOURCE_BASE);
        return (value == null) ? "" : value.strip();
    }

    /** 记录 Mod 自定义镜像根；传 null / 空串表示清掉。 */
    public static void saveModSourceBase(String base) {
        put(KEY_MOD_SOURCE_BASE, base == null ? null : base.strip());
    }

    /**
     * 首次运行时的建议游戏目录：**启动器安装目录下的 {@code .minecraft} 子目录**，
     * 自动创建。程序文件（app / runtime / exe）和游戏数据（versions / saves / mods）
     * 分开放，升级覆盖安装时不会混在一起。
     *
     * <p>程序在 C 盘、或取不到安装位置（开发环境）时回退默认目录
     * {@code ~/.nullpointer/.minecraft}。</p>
     */
    public static Path suggestedGameDir() {
        try {
            Path codePath = Paths.get(LauncherConfig.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            Path dir = Files.isDirectory(codePath) ? codePath : codePath.getParent();
            // jpackage app-image 结构：<安装目录>/app/ui-0.1.1.jar（jar 平铺在 app 目录）
            // 老版本 jpackage 是 <安装目录>/app/lib/ui-0.1.1.jar，两种都兼容；
            // 不是这个结构（开发版）就不猜
            Path programDir = null;
            if (dir != null) {
                String dirName = String.valueOf(dir.getFileName()).toLowerCase(java.util.Locale.ROOT);
                if ("app".equals(dirName)) {
                    programDir = dir.getParent();
                } else if ("lib".equals(dirName)) {
                    Path appDir = dir.getParent();
                    programDir = appDir == null ? null : appDir.getParent();
                }
            }
            if (programDir != null) {
                Path root = programDir.getRoot();
                String rootText = root == null ? "" : root.toString().toLowerCase(java.util.Locale.ROOT);
                boolean onC = rootText.startsWith("c:");
                if (!onC) {
                    Path npl = programDir.resolve(".minecraft");
                    Files.createDirectories(npl);
                    return npl;
                }
            }
        } catch (Throwable ignored) {
            // 取不到程序位置（或被安全策略挡了）就回退默认目录
        }
        Path fallback = defaultGameDir();
        try {
            Files.createDirectories(fallback);
        } catch (IOException | RuntimeException ignored) {
            // 创建失败留给 LauncherService 在安装时报错
        }
        return fallback;
    }

    /**
     * 启动时解析游戏目录：-D 覆盖 &gt; 配置文件（路径必须存在）&gt; 历史目录 &gt; 默认目录。
     *
     * <p>没有 {@code gameDir} 键（老配置 / 被手动清理）时优先用 {@code gameDirHistory}
     * 里第一个仍存在的目录：直接退回默认目录会让用户以为版本全丢了，而历史里通常
     * 记着他真正在用的 .minecraft。默认目录只作为最后的兜底（自动创建）。</p>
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
        for (Path historyDir : gameDirHistory()) {
            if (Files.isDirectory(historyDir)) {
                return historyDir;
            }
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
