package com.yjx.launcher.mod;

/**
 * 资源分类（类型）。一个分类在两边的表达方式不同：
 * CurseForge 用数字 categoryId，Modrinth 用字符串 slug。
 *
 * @param label        中文显示名
 * @param curseForgeId CurseForge categoryId，null 表示该分类仅 Modrinth 有
 * @param modrinthSlug Modrinth 分类 slug，null 表示该分类仅 CurseForge 有
 */
public record ResourceCategory(String label, Integer curseForgeId, String modrinthSlug) {

    /** 两边都没有，用于内部表示"兼容分类"（如仅 CF 的某分类在 MR 侧不筛）。 */
    public static ResourceCategory curseForgeOnly(String label, int cfId) {
        return new ResourceCategory(label, cfId, null);
    }

    public static ResourceCategory modrinthOnly(String label, String slug) {
        return new ResourceCategory(label, null, slug);
    }
}
