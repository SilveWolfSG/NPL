package com.yjx.launcher.ui.config;

import com.yjx.launcher.launch.LaunchBuilder;

import java.util.Map;

/**
 * 启动相关的全部设置（PCL 那批「低成本高收益」选项）。
 *
 * <p>持久化和 {@link LauncherConfig} 用同一份 {@code launcher.properties}，
 * 老配置里没有新键时全部走默认值 —— 向后兼容，不需要迁移。</p>
 *
 * <p>所有键都只是<b>记录用户意图</b>：真正的注入发生在启动时
 * （{@code AppShell} 读这里 → 组装 {@link LaunchBuilder.LaunchOptions} → {@code LauncherService}），
 * 所以改完不用重启启动器，下一次点启动就生效。</p>
 */
public final class LaunchSettings {

    // ===== 配置键 =====
    public static final String KEY_JVM_ARGS = "jvmArgs";
    public static final String KEY_GAME_ARGS = "gameArgs";
    public static final String KEY_GC_MODE = "gcMode";
    public static final String KEY_HIGH_PERFORMANCE_GPU = "highPerformanceGpu";
    public static final String KEY_PROCESS_PRIORITY = "processPriority";
    public static final String KEY_WINDOW_TYPE = "windowType";
    public static final String KEY_WINDOW_WIDTH = "windowWidth";
    public static final String KEY_WINDOW_HEIGHT = "windowHeight";
    public static final String KEY_LAUNCHER_VISIBLE = "launcherVisible";
    public static final String KEY_RAM_MODE = "ramMode";

    /**
     * JVM 参数默认值：空串。
     *
     * <p>不抄 PCL 那几条（关 FastThrow 堆栈、放行 ambiguous 参数、忽略 Forge 证书校验）：
     * 它们是 PCL 作者针对自己环境的调优，对不同整合包、不同 Java 版本并不通用，
     * 默认注入反而让用户误以为「官方推荐」。谁需要谁自己填一次。</p>
     */
    public static final String DEFAULT_JVM_ARGS = "";

    /**
     * 新手推荐的一键填入参数：崩溃排查 + Forge 兼容。
     *
     * <p>只保留真正有用的三条：<br>
     * ① {@code -XX:-OmitStackTraceInFastThrow}：异常保留完整堆栈（崩溃时唯一看得懂的线索）；<br>
     * ②/{@code ③} {@code -Dfml.ignoreInvalidMinecraftCertificates} /
     * {@code -Dfml.ignorePatchDiscrepancies}：客户端本体被改过（盗版补丁、预魔改整合包）时
     * Forge 不再因签名/补丁不一致拒绝启动。<br>
     * 刻意不含 {@code -Djdk.lang.Process.allowAmbiguousCommands}：对游戏本体毫无作用。</p>
     */
    public static final String RECOMMENDED_JVM_ARGS =
            "-XX:-OmitStackTraceInFastThrow "
                    + "-Dfml.ignoreInvalidMinecraftCertificates=True "
                    + "-Dfml.ignorePatchDiscrepancies=True";

    public static final int DEFAULT_WINDOW_WIDTH = 854;
    public static final int DEFAULT_WINDOW_HEIGHT = 480;
    public static final int MIN_WINDOW_SIZE = 100;

    /** 内存档位：自动（按物理内存与 Mod 数算） / 自定义。 */
    public enum RamMode {
        AUTO("auto", "自动配置"),
        CUSTOM("custom", "自定义");

        private final String key;
        private final String label;

        RamMode(String key, String label) {
            this.key = key;
            this.label = label;
        }

        public String key() {
            return key;
        }

        public String label() {
            return label;
        }

        @Override
        public String toString() {
            return label;
        }

        public static RamMode ofKey(String key) {
            for (RamMode mode : values()) {
                if (mode.key.equalsIgnoreCase(key == null ? "" : key.strip())) {
                    return mode;
                }
            }
            return CUSTOM;
        }
    }

    /** GC 档位，数值与 PCL 对齐。 */
    public enum GcMode {
        NONE(LaunchBuilder.GC_MODE_NONE, "不指定", "交给 JVM 默认设置"),
        G1_STANDARD(LaunchBuilder.GC_MODE_G1_STANDARD, "标准 G1GC", "G1 + 32M 堆区 + 50ms 停顿目标"),
        G1_TUNED(LaunchBuilder.GC_MODE_G1_TUNED, "调优 G1GC（推荐）", "PCL 同款；Java 12+ 额外压低空闲堆"),
        ZGC(LaunchBuilder.GC_MODE_ZGC, "尽量 ZGC", "需要 Java 15+，低版本自动忽略"),
        ZGC_GENERATIONAL(LaunchBuilder.GC_MODE_ZGC_GENERATIONAL, "尽量分代 ZGC",
                "需要 Java 21+（23+ 默认分代，不再加参数）");

        private final int value;
        private final String label;
        private final String detail;

        GcMode(int value, String label, String detail) {
            this.value = value;
            this.label = label;
            this.detail = detail;
        }

        public int value() {
            return value;
        }

        public String detail() {
            return detail;
        }

        @Override
        public String toString() {
            return label;
        }

        public static GcMode ofValue(int value) {
            for (GcMode mode : values()) {
                if (mode.value == value) {
                    return mode;
                }
            }
            return G1_TUNED;
        }
    }

    /** 启动器在游戏启动后的可见性。 */
    public enum Visibility {
        KEEP("keep", "游戏启动后保持不变"),
        MINIMIZE("minimize", "最小化"),
        HIDE("hide", "隐藏，退出后重新打开");

        private final String key;
        private final String label;

        Visibility(String key, String label) {
            this.key = key;
            this.label = label;
        }

        public String key() {
            return key;
        }

        @Override
        public String toString() {
            return label;
        }

        public static Visibility ofKey(String key) {
            for (Visibility v : values()) {
                if (v.key.equalsIgnoreCase(key == null ? "" : key.strip())) {
                    return v;
                }
            }
            return KEEP;
        }
    }

    /** 游戏进程优先级。 */
    public enum Priority {
        HIGH("high", "高"),
        NORMAL("normal", "中（默认）"),
        LOW("low", "低");

        private final String key;
        private final String label;

        Priority(String key, String label) {
            this.key = key;
            this.label = label;
        }

        public String key() {
            return key;
        }

        @Override
        public String toString() {
            return label;
        }

        public static Priority ofKey(String key) {
            for (Priority p : values()) {
                if (p.key.equalsIgnoreCase(key == null ? "" : key.strip())) {
                    return p;
                }
            }
            return NORMAL;
        }
    }

    /** 窗口大小档位。 */
    public enum WindowType {
        DEFAULT("default", "默认 (" + DEFAULT_WINDOW_WIDTH + "x" + DEFAULT_WINDOW_HEIGHT + ")"),
        FULLSCREEN("fullscreen", "全屏"),
        CUSTOM("custom", "自定义");

        private final String key;
        private final String label;

        WindowType(String key, String label) {
            this.key = key;
            this.label = label;
        }

        public String key() {
            return key;
        }

        @Override
        public String toString() {
            return label;
        }

        public static WindowType ofKey(String key) {
            for (WindowType t : values()) {
                if (t.key.equalsIgnoreCase(key == null ? "" : key.strip())) {
                    return t;
                }
            }
            return DEFAULT;
        }
    }

    /** 一次性读出的设置快照。 */
    public record Values(RamMode ramMode,
                         int memoryMb,
                         GcMode gcMode,
                         String jvmArgs,
                         String gameArgs,
                         boolean highPerformanceGpu,
                         Priority processPriority,
                         WindowType windowType,
                         int windowWidth,
                         int windowHeight,
                         Visibility launcherVisible) {

        /** 实际写进 -Dorg.lwjgl / --width 的宽高（全屏沿用默认值，不参与判断）。 */
        public int effectiveWidth() {
            return switch (windowType) {
                case FULLSCREEN -> DEFAULT_WINDOW_WIDTH;
                case CUSTOM -> clampSize(windowWidth);
                default -> DEFAULT_WINDOW_WIDTH;
            };
        }

        public int effectiveHeight() {
            return switch (windowType) {
                case FULLSCREEN -> DEFAULT_WINDOW_HEIGHT;
                case CUSTOM -> clampSize(windowHeight);
                default -> DEFAULT_WINDOW_HEIGHT;
            };
        }

        /**
         * 实际会写进 -Xmx 的 MB 数：自动模式按物理内存 + Mod 数现算，
         * 自定义模式用 {@link #memoryMb()}（它始终保存的是「自定义」那个值，
         * 切到自动不会把手填的数覆盖掉）。
         */
        public int effectiveMemoryMb(long totalMemoryMb, int modsCount) {
            return ramMode == RamMode.AUTO
                    ? MemoryPlanner.suggestMb(totalMemoryMb, modsCount)
                    : memoryMb;
        }

        public boolean fullscreen() {
            return windowType == WindowType.FULLSCREEN;
        }
    }

    private LaunchSettings() {
    }

    public static int clampSize(int value) {
        return Math.max(MIN_WINDOW_SIZE, value);
    }

    // ===== 读取 =====

    public static Values load() {
        Map<String, String> map = LauncherConfig.readAll();
        GcMode gcMode = GcMode.G1_TUNED;
        String gcRaw = map.get(KEY_GC_MODE);
        if (gcRaw != null && !gcRaw.isBlank()) {
            try {
                gcMode = GcMode.ofValue(Integer.parseInt(gcRaw.strip()));
            } catch (NumberFormatException ignored) {
                // 值坏了用默认档位
            }
        }

        String jvm = map.get(KEY_JVM_ARGS);
        if (jvm == null) {
            jvm = "";
        }
        String game = map.get(KEY_GAME_ARGS);
        if (game == null) {
            game = "";
        }

        boolean gpu = true;
        String gpuRaw = map.get(KEY_HIGH_PERFORMANCE_GPU);
        if (gpuRaw != null && !gpuRaw.isBlank()) {
            gpu = !"false".equalsIgnoreCase(gpuRaw.strip());
        }

        return new Values(
                RamMode.ofKey(map.get(KEY_RAM_MODE)),
                LauncherConfig.savedMemoryMb(4096),
                gcMode,
                jvm,
                game,
                gpu,
                Priority.ofKey(map.get(KEY_PROCESS_PRIORITY)),
                WindowType.ofKey(map.get(KEY_WINDOW_TYPE)),
                intOr(map.get(KEY_WINDOW_WIDTH), DEFAULT_WINDOW_WIDTH),
                intOr(map.get(KEY_WINDOW_HEIGHT), DEFAULT_WINDOW_HEIGHT),
                Visibility.ofKey(map.get(KEY_LAUNCHER_VISIBLE)));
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

    // ===== 写入 =====

    /** 把快照写回配置文件（只动这些键，主题/目录/账号等键保持原样）。 */
    public static void save(Values values) {
        if (values == null) {
            return;
        }
        Map<String, String> map = LauncherConfig.readAll();
        put(map, KEY_RAM_MODE, values.ramMode().key());
        put(map, "memoryMb", values.memoryMb() > 0 ? String.valueOf(values.memoryMb()) : null);
        put(map, KEY_GC_MODE, String.valueOf(values.gcMode().value()));
        put(map, KEY_JVM_ARGS, values.jvmArgs() == null ? null : values.jvmArgs().strip());
        put(map, KEY_GAME_ARGS, values.gameArgs() == null ? null : values.gameArgs().strip());
        put(map, KEY_HIGH_PERFORMANCE_GPU, String.valueOf(values.highPerformanceGpu()));
        put(map, KEY_PROCESS_PRIORITY, values.processPriority().key());
        put(map, KEY_WINDOW_TYPE, values.windowType().key());
        put(map, KEY_WINDOW_WIDTH, String.valueOf(clampSize(values.windowWidth())));
        put(map, KEY_WINDOW_HEIGHT, String.valueOf(clampSize(values.windowHeight())));
        put(map, KEY_LAUNCHER_VISIBLE, values.launcherVisible().key());
        LauncherConfig.writeAll(map);
    }

    private static void put(Map<String, String> map, String key, String value) {
        if (value == null || value.isBlank()) {
            map.remove(key);
        } else {
            map.put(key, value);
        }
    }
}
