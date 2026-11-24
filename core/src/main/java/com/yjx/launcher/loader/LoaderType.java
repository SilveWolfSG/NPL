package com.yjx.launcher.loader;

/** 模组加载器类型。 */
public enum LoaderType {

    FABRIC("Fabric", "fabric"),
    FORGE("Forge", "forge"),
    NEOFORGE("NeoForge", "neoforge");

    private final String displayName;
    private final String idPrefix;

    LoaderType(String displayName, String idPrefix) {
        this.displayName = displayName;
        this.idPrefix = idPrefix;
    }

    public String displayName() {
        return displayName;
    }

    /** 用于生成本地版本目录名，如 1.20.1-fabric-0.15.11 */
    public String idPrefix() {
        return idPrefix;
    }

    public static LoaderType fromId(String raw) {
        for (LoaderType t : values()) {
            if (t.name().equalsIgnoreCase(raw)) {
                return t;
            }
        }
        return null;
    }
}
