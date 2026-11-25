package com.yjx.launcher.mod;

import java.util.List;

/**
 * 统一后的资源条目（CurseForge 与 Modrinth 抹平后的形状），
 * 供 UI 直接渲染。
 *
 * @param id           唯一 id（带来源前缀，如 "cf:238222" / "mr:sodium"）
 * @param source       "curseforge" 或 "modrinth"
 * @param title        名称（优先英文原名，中文名库缺失时就用它）
 * @param description  简介
 * @param iconUrl      图标地址，可能为 null
 * @param downloads    下载量
 * @param dateModified 最近更新时间（ISO 字符串或已格式化文本）
 * @param loaders      兼容的加载器（如 Fabric / Forge / NeoForge）
 * @param categories   分类 slug 列表
 * @param author       作者
 * @param slug         用于查询版本列表的标识（MR 用 slug/projectId，CF 用数字 id）
 */
public record ResourceProject(String id,
                              String source,
                              String title,
                              String description,
                              String iconUrl,
                              long downloads,
                              String dateModified,
                              List<String> loaders,
                              List<String> categories,
                              String author,
                              String slug) {

    public boolean isCurseForge() {
        return "curseforge".equals(source);
    }

    /** 来源显示名。 */
    public String sourceLabel() {
        return isCurseForge() ? "CurseForge" : "Modrinth";
    }

    /** 下载量的中文简写（1.2 亿 / 34 万 / 5678）。 */
    public String downloadsText() {
        if (downloads >= 100_000_000L) {
            return String.format("%.1f 亿", downloads / 100_000_000.0);
        }
        if (downloads >= 10_000L) {
            return String.format("%.0f 万", downloads / 10_000.0);
        }
        return String.valueOf(downloads);
    }
}
