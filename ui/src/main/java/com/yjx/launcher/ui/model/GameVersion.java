package com.yjx.launcher.ui.model;

import com.yjx.launcher.LauncherService;

/**
 * 版本列表用的展示模型，由 core 的 {@link LauncherService.VersionEntry} 转换而来。
 *
 * @param id        版本 id，例如 "1.20.1"、"24w14a"
 * @param detail    副标题，例如 "正式版 · 2023-06-12"
 * @param type      版本类型，决定类型标签
 * @param latest    是否为官方清单里的最新正式版
 * @param installed 本地是否已安装
 */
public record GameVersion(String id, String detail, VersionType type, boolean latest, boolean installed) {

    public static GameVersion from(LauncherService.VersionEntry entry) {
        VersionType type = VersionType.of(entry.type());
        return new GameVersion(entry.id(),
                type.label() + " · " + date(entry.releaseTime()),
                type,
                entry.latestRelease(),
                entry.installed());
    }

    private static String date(String releaseTime) {
        if (releaseTime == null || releaseTime.isBlank()) {
            return "发布日期未知";
        }
        return releaseTime.length() >= 10 ? releaseTime.substring(0, 10) : releaseTime;
    }
}
