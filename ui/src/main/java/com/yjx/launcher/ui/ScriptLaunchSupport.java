package com.yjx.launcher.ui;

import com.yjx.launcher.launch.LaunchBuilder;
import com.yjx.launcher.net.DownloadSource;
import com.yjx.launcher.ui.config.LaunchSettings;
import com.yjx.launcher.ui.config.LauncherConfig;
import com.yjx.launcher.ui.config.MemoryPlanner;
import com.yjx.launcher.ui.config.VersionSettings;

import java.nio.file.Path;

/**
 * 导出脚本运行期用到的纯逻辑：离线名解析、启动设置组装、下载源应用与错误文本脱敏。
 *
 * <p>不依赖 JavaFX，也不发网络请求；正版账号的续期与落盘仍由
 * {@code LauncherService.ensureMicrosoftAccount} 完成。</p>
 */
final class ScriptLaunchSupport {

    private ScriptLaunchSupport() {
    }

    /**
     * 离线用户名：优先启动器配置里的 offlineUsername，没配置才回退系统用户名；
     * 两者都为空时明确报错，不默默用「Player」顶替。
     */
    static String resolveOfflineUsername(String configured, String fallback) {
        if (configured != null && !configured.isBlank()) {
            return configured.strip();
        }
        if (fallback != null && !fallback.isBlank()) {
            return fallback.strip();
        }
        throw new IllegalArgumentException("没有配置离线用户名，请先在启动器里设置离线名字");
    }

    /**
     * 与界面启动相同的启动设置来源：版本级设置优先，自动内存按物理内存 + Mod 数现算。
     * 这里只读配置、不触发 JRE 扫描或下载。
     */
    static LaunchBuilder.LaunchOptions launchOptions(Path gameDir, String versionId) {
        LaunchSettings.Values values = VersionSettings.resolve(versionId, LaunchSettings.load());
        int memoryMb = values.effectiveMemoryMb(MemoryPlanner.totalMemoryMb(),
                MemoryPlanner.countMods(gameDir, versionId));
        return LaunchBuilder.LaunchOptions.of(null,
                memoryMb,
                values.jvmArgs(),
                values.gameArgs(),
                values.gcMode().value(),
                values.effectiveWidth(),
                values.effectiveHeight(),
                values.fullscreen(),
                values.highPerformanceGpu(),
                values.processPriority().key());
    }

    /** 把配置里的下载源推进 core 的全局设置，和界面启动时保持一致（镜像 / 自动回退）。 */
    static void applyDownloadSources() {
        DownloadSource.setMojangMode(DownloadSource.Mode.ofKey(LauncherConfig.mojangSourceModeKey()));
        DownloadSource.setMojangCustomBase(LauncherConfig.mojangSourceBase());
        DownloadSource.setModMode(DownloadSource.Mode.ofKey(LauncherConfig.modSourceModeKey()));
        DownloadSource.setModCustomBase(LauncherConfig.modSourceBase());
    }

    /** 把错误文本里可能出现的凭据片段替换掉，再去掉首尾空白。 */
    static String redact(String message, String... secrets) {
        if (message == null) {
            return "";
        }
        String safe = message;
        if (secrets != null) {
            for (String secret : secrets) {
                if (secret != null && !secret.isBlank()) {
                    safe = safe.replace(secret, "***");
                }
            }
        }
        return safe.strip();
    }
}
