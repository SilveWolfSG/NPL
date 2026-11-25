package com.yjx.launcher.mod;

/**
 * 资源大类（Mod / 整合包 / 资源包 / 光影 / 数据包）。
 *
 * <p>两边的表达方式不同：CurseForge 用 {@code classId}，Modrinth 用 {@code project_type}
 * facet。数据包在 CurseForge 是独立的 classId=6945，在 Modrinth 也有独立的
 * {@code project_type:datapack}（老版本被混在 mod 里，现在已区分）。</p>
 */
public enum ResourceType {

    MOD("Mod", "mod", 6),
    MODPACK("整合包", "modpack", 4471),
    RESOURCE_PACK("资源包", "resourcepack", 12),
    SHADER("光影包", "shader", 6552),
    DATA_PACK("数据包", "datapack", 6945);

    private final String displayName;
    private final String modrinthProjectType;
    private final int curseForgeClassId;

    ResourceType(String displayName, String modrinthProjectType, int curseForgeClassId) {
        this.displayName = displayName;
        this.modrinthProjectType = modrinthProjectType;
        this.curseForgeClassId = curseForgeClassId;
    }

    public String displayName() {
        return displayName;
    }

    /** Modrinth 的 project_type facet 值。 */
    public String modrinthProjectType() {
        return modrinthProjectType;
    }

    /** CurseForge 的 classId：Mods=6，整合包=4471，资源包=12，光影=6552，数据包=6945。 */
    public int curseForgeClassId() {
        return curseForgeClassId;
    }

    /**
     * 解析命令行/配置里的类型名，支持中英文别名。
     *
     * @return 匹配不到返回 null
     */
    public static ResourceType fromId(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.trim().toLowerCase();
        for (ResourceType t : values()) {
            if (t.name().equalsIgnoreCase(s)
                    || t.modrinthProjectType.equals(s)
                    || t.displayName.equals(raw.trim())) {
                return t;
            }
        }
        return switch (s) {
            case "pack", "modpacks", "整合包" -> MODPACK;
            case "rp", "resourcepacks", "texturepack", "材质包", "资源包" -> RESOURCE_PACK;
            case "shaders", "光影", "光影包" -> SHADER;
            case "dp", "datapacks", "数据包" -> DATA_PACK;
            case "mods", "模组" -> MOD;
            default -> null;
        };
    }
}
