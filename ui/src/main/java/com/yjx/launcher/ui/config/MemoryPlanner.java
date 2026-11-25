package com.yjx.launcher.ui.config;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * 自动内存分配：把 PCL 的算法（PCL.Core 的 {@code InstanceRamService}）搬到 Java 侧。
 *
 * <p>需求锚点（单位 GB）：</p>
 * <ul>
 *   <li>原版：下限 0.5 / 目标1 1.5 / 目标2 2.5 / 目标3 4.0</li>
 *   <li>有 Mod（mods 里 jar 数 &gt; 0）：0.5 + mc/150 / 1.5 + mc/90 / 2.7 + mc/50 / 4.5 + mc/25</li>
 * </ul>
 *
 * <p>分段分配：第一段吃掉「可用内存 × 100%」但不超过目标1；之后每段按
 * 剩余预算的 70% / 40% / 15% 增长，同时预算按「段宽 ÷ 百分比」递减。
 * 结果按 0.1 GB 取整、不低于下限 —— 和 PCL 一致。</p>
 */
public final class MemoryPlanner {

    /** 预留系统内存（GB）：物理内存减掉这部分才算「可取」。 */
    public static final double SYSTEM_RESERVE_GB = 1.5;

    private MemoryPlanner() {
    }

    /** 本机物理内存（MB）；拿不到时退回 JVM 自己的最大堆。 */
    public static long totalMemoryMb() {
        try {
            var bean = ManagementFactory.getOperatingSystemMXBean();
            if (bean instanceof com.sun.management.OperatingSystemMXBean os) {
                long bytes = os.getTotalMemorySize();
                if (bytes > 0) {
                    return bytes / (1024L * 1024L);
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // 非 HotSpot / 受限环境下退回下面
        }
        return Runtime.getRuntime().maxMemory() / (1024L * 1024L);
    }

    /**
     * 按「物理内存 - 1.5GB」与 Mod 数算一个建议值。
     *
     * @param totalMb   本机物理内存（MB）
     * @param modsCount mods 目录里的 jar 数（&gt;0 视为 Modded 实例）
     * @return 建议的最大堆（MB），已按 0.1GB 取整
     */
    public static int suggestMb(long totalMb, int modsCount) {
        double availableGb = Math.max(0, totalMb / 1024.0 - SYSTEM_RESERVE_GB);
        double[] req = requirements(modsCount > 0, modsCount);

        double allocated = 0;
        double remaining = availableGb;
        double[][] stages = {
                {req[1], 1.0},                  // 0 → 目标1：100%
                {req[2] - req[1], 0.7},         // 目标1 → 目标2：剩余 70%
                {req[3] - req[2], 0.4},         // 目标2 → 目标3：剩余 40%
                {req[3], 0.15},                 // 目标3 之后：剩余 15%（段宽 = 目标3）
        };
        for (double[] stage : stages) {
            if (remaining < 0.1) {
                break;
            }
            double delta = stage[0];
            double percent = stage[1];
            allocated += Math.min(remaining * percent, delta);
            remaining -= delta / percent;
        }
        double gb = Math.round(Math.max(allocated, req[0]) * 10) / 10.0;        int mb = (int) Math.round(gb * 1024);
        // 下限 512MB，上限不超过物理内存（再留 512MB 给系统）
        return (int) Math.min(Math.max(mb, 512), Math.max(512, totalMb - 512));
    }

    /**
     * @return {下限, 目标1, 目标2, 目标3}（GB）
     */
    public static double[] requirements(boolean modded, int modsCount) {
        if (!modded) {
            return new double[]{0.5, 1.5, 2.5, 4.0};
        }
        int mc = Math.max(0, modsCount);
        return new double[]{
                0.5 + mc / 150.0,
                1.5 + mc / 90.0,
                2.7 + mc / 50.0,
                4.5 + mc / 25.0
        };
    }

    /**
     * 统计该版本实际会用的 mods 目录里的 jar 数。
     *
     * <p>与 {@code LauncherService.resolveGameDir} 的版本隔离规则保持一致：
     * 版本目录里有 mods/ 就用版本目录（加载器实例），否则用根目录的 mods/。</p>
     */
    public static int countMods(Path gameDir, String versionId) {
        if (gameDir == null) {
            return 0;
        }
        if (versionId != null && !versionId.isBlank()) {
            int isolated = countJars(gameDir.resolve("versions").resolve(versionId).resolve("mods"));
            if (isolated > 0) {
                return isolated;
            }
        }
        return countJars(gameDir.resolve("mods"));
    }

    private static int countJars(Path modsDir) {
        if (modsDir == null || !Files.isDirectory(modsDir)) {
            return 0;
        }
        try (Stream<Path> files = Files.list(modsDir)) {
            return (int) files.filter(Files::isRegularFile)
                    .filter(p -> {
                        String name = p.getFileName().toString().toLowerCase();
                        return name.endsWith(".jar") || name.endsWith(".jar.disabled");
                    })
                    .count();
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    /** GB 展示文本（一位小数）。 */
    public static String gb(long mb) {
        return String.format(java.util.Locale.ROOT, "%.1f GB", mb / 1024.0);
    }
}
