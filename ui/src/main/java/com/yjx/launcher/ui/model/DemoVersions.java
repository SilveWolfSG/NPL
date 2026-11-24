package com.yjx.launcher.ui.model;

import java.util.List;

/**
 * 假数据来源：真实版本列表接 core 的 VersionManifest 之后再替换掉这里。
 */
public final class DemoVersions {

    private DemoVersions() {
    }

    public static List<GameVersion> all() {
        return List.of(
                new GameVersion("1.21.4", "原版 · 最新正式版", VersionType.RELEASE),
                new GameVersion("1.20.1", "原版 · 经典稳定版", VersionType.RELEASE),
                new GameVersion("1.20.1-Forge 47.3.0", "Forge 模组环境", VersionType.MODDED),
                new GameVersion("1.21.4-Fabric 0.16.9", "Fabric 模组环境", VersionType.MODDED),
                new GameVersion("26.3-Fabric 0.20.1", "预览版 · 实验性 Fabric", VersionType.SNAPSHOT),
                new GameVersion("24w14a", "快照 · 未发布", VersionType.SNAPSHOT)
        );
    }
}
