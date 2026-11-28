package com.yjx.launcher.ui.config;

import com.yjx.launcher.AppPaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 版本级启动设置：某个版本单独覆盖全局启动参数。
 *
 * <p>场景：一个整合包通常固定用一个版本，它的内存 / GC / JVM 参数往往和原版不一样，
 * 而且用户不希望切回别的版本时被这些参数「污染」。所以版本设置是一份<b>完整快照</b>：
 * 一旦启用「单独设置」，就整份写入 {@code ~/.nullpointer/version-settings/<版本 ID>.properties}，
 * 之后全局设置怎么改都不影响它；取消勾选则删掉这份快照，回到跟随全局。</p>
 *
 * <p>合并规则：版本文件里存在的键覆盖全局，不存在的键继承全局（老文件缺键也能正常工作）。
 * 「启动器可见性」是启动器行为而不是游戏参数，不做版本级。</p>
 */
public final class VersionSettings {

    private static final String DIR_NAME = "version-settings";
    /** 与 {@link LauncherConfig} 里的 memoryMb 键保持一致（那边是私有常量）。 */
    private static final String KEY_MEMORY = "memoryMb";

    private VersionSettings() {
    }

    public static Path dir() {
        return AppPaths.configDir().resolve(DIR_NAME);
    }

    /** 版本文件路径（文件名做了 Windows 非法字符替换）。 */
    public static Path fileFor(String versionId) {
        return dir().resolve(sanitize(versionId) + ".properties");
    }

    /** 该版本是否启用了「单独设置」。 */
    public static boolean hasOverrides(String versionId) {
        return versionId != null && Files.isRegularFile(fileFor(versionId));
    }

    /**
     * 用户是否手动选择了「跟随全局」（取消独立设置）。
     *
     * <p>默认行为是「独立设置」：第一次打开版本设置时自动落一份快照。用户点 × 取消后
     * 会写这个标记，之后打开版本设置不会再自动补快照，直到用户手动重新勾选。</p>
     */
    public static boolean isGlobalOnly(String versionId) {
        return versionId != null && Files.isRegularFile(globalOnlyFile(versionId));
    }

    /** 记录 / 清除「跟随全局」标记。 */
    public static void setGlobalOnly(String versionId, boolean globalOnly) {
        if (versionId == null) {
            return;
        }
        try {
            Path flag = globalOnlyFile(versionId);
            if (globalOnly) {
                Files.createDirectories(flag.getParent());
                Files.writeString(flag, "global", StandardCharsets.UTF_8);
            } else {
                Files.deleteIfExists(flag);
            }
        } catch (IOException | RuntimeException ignored) {
            // 标记写不进去最坏情况是下次打开又被自动补快照，不阻塞使用
        }
    }

    private static Path globalOnlyFile(String versionId) {
        return dir().resolve("global-" + sanitize(versionId) + ".flag");
    }

    /**
     * 合并出该版本实际生效的启动设置：版本快照优先，缺键继承全局。
     * 没有单独设置时直接返回全局值。
     */
    public static LaunchSettings.Values resolve(String versionId, LaunchSettings.Values global) {
        LaunchSettings.Values fallback = global == null ? LaunchSettings.load() : global;
        if (versionId == null) {
            return fallback;
        }
        Map<String, String> map = read(versionId);
        if (map.isEmpty()) {
            return fallback;
        }
        return merge(map, fallback);
    }

    /** 写入该版本的完整快照（启用「单独设置」）。 */
    public static void save(String versionId, LaunchSettings.Values values) {
        if (versionId == null || values == null) {
            return;
        }
        write(versionId, toMap(values));
    }

    /** 删除该版本的快照（回到跟随全局）。 */
    public static void clear(String versionId) {
        if (versionId == null) {
            return;
        }
        try {
            Files.deleteIfExists(fileFor(versionId));
        } catch (IOException ignored) {
            // 删不掉最坏情况是下次仍按旧快照启动
        }
    }

    // ===== 合并 =====

    private static LaunchSettings.Values merge(Map<String, String> map, LaunchSettings.Values f) {
        String gpuRaw = map.get(LaunchSettings.KEY_HIGH_PERFORMANCE_GPU);
        return new LaunchSettings.Values(
                map.containsKey(LaunchSettings.KEY_RAM_MODE)
                        ? LaunchSettings.RamMode.ofKey(map.get(LaunchSettings.KEY_RAM_MODE))
                        : f.ramMode(),
                map.containsKey(KEY_MEMORY) ? intOr(map.get(KEY_MEMORY), f.memoryMb()) : f.memoryMb(),
                map.containsKey(LaunchSettings.KEY_GC_MODE)
                        ? LaunchSettings.GcMode.ofValue(
                                intOr(map.get(LaunchSettings.KEY_GC_MODE), f.gcMode().value()))
                        : f.gcMode(),
                map.getOrDefault(LaunchSettings.KEY_JVM_ARGS, f.jvmArgs()),
                map.getOrDefault(LaunchSettings.KEY_GAME_ARGS, f.gameArgs()),
                gpuRaw == null || gpuRaw.isBlank() ? f.highPerformanceGpu()
                        : !"false".equalsIgnoreCase(gpuRaw.strip()),
                map.containsKey(LaunchSettings.KEY_PROCESS_PRIORITY)
                        ? LaunchSettings.Priority.ofKey(map.get(LaunchSettings.KEY_PROCESS_PRIORITY))
                        : f.processPriority(),
                map.containsKey(LaunchSettings.KEY_WINDOW_TYPE)
                        ? LaunchSettings.WindowType.ofKey(map.get(LaunchSettings.KEY_WINDOW_TYPE))
                        : f.windowType(),
                map.containsKey(LaunchSettings.KEY_WINDOW_WIDTH)
                        ? intOr(map.get(LaunchSettings.KEY_WINDOW_WIDTH), f.windowWidth())
                        : f.windowWidth(),
                map.containsKey(LaunchSettings.KEY_WINDOW_HEIGHT)
                        ? intOr(map.get(LaunchSettings.KEY_WINDOW_HEIGHT), f.windowHeight())
                        : f.windowHeight(),
                // 启动器可见性是启动器行为，版本级不覆盖
                f.launcherVisible());
    }

    private static Map<String, String> toMap(LaunchSettings.Values v) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put(LaunchSettings.KEY_RAM_MODE, v.ramMode().key());
        map.put(KEY_MEMORY, String.valueOf(v.memoryMb()));
        map.put(LaunchSettings.KEY_GC_MODE, String.valueOf(v.gcMode().value()));
        map.put(LaunchSettings.KEY_JVM_ARGS, v.jvmArgs() == null ? "" : v.jvmArgs().strip());
        map.put(LaunchSettings.KEY_GAME_ARGS, v.gameArgs() == null ? "" : v.gameArgs().strip());
        map.put(LaunchSettings.KEY_HIGH_PERFORMANCE_GPU, String.valueOf(v.highPerformanceGpu()));
        map.put(LaunchSettings.KEY_PROCESS_PRIORITY, v.processPriority().key());
        map.put(LaunchSettings.KEY_WINDOW_TYPE, v.windowType().key());
        map.put(LaunchSettings.KEY_WINDOW_WIDTH, String.valueOf(v.windowWidth()));
        map.put(LaunchSettings.KEY_WINDOW_HEIGHT, String.valueOf(v.windowHeight()));
        map.put(LaunchSettings.KEY_LAUNCHER_VISIBLE, v.launcherVisible().key());
        return map;
    }

    private static int intOr(String raw, int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            int value = Integer.parseInt(raw.strip());
            return value > 0 ? value : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    // ===== 文件读写（UTF-8 key=value，与 launcher.properties 同格式） =====

    private static Map<String, String> read(String versionId) {
        Map<String, String> map = new LinkedHashMap<>();
        Path file = fileFor(versionId);
        if (!Files.isRegularFile(file)) {
            return map;
        }
        try {
            for (String raw : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String line = raw.strip();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                int eq = line.indexOf('=');
                if (eq > 0) {
                    map.put(line.substring(0, eq).strip(), line.substring(eq + 1).strip());
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // 读不出来当作没有单独设置
        }
        return map;
    }

    private static void write(String versionId, Map<String, String> map) {
        List<String> lines = new ArrayList<>();
        lines.add("# NullPointer 版本级启动设置（UTF-8）：版本 " + versionId);
        for (Map.Entry<String, String> e : map.entrySet()) {
            // 空值也写（key=）：JVM / 游戏参数清空后要能覆盖全局值，
            // 跳过空值会让「清空参数」回填全局值（已被测试发现）
            if (e.getValue() != null) {
                lines.add(e.getKey() + "=" + e.getValue());
            }
        }
        try {
            Path file = fileFor(versionId);
            Files.createDirectories(file.getParent());
            Files.writeString(file, String.join("\n", lines) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        } catch (IOException | RuntimeException ignored) {
            // 写不进去时本次会话照常工作，只是下次启动会丢
        }
    }

    private static String sanitize(String versionId) {
        String safe = versionId == null ? "" : versionId.strip().replaceAll("[<>:\"/\\\\|?*]", "_");
        return safe.isEmpty() ? "default" : safe;
    }
}
