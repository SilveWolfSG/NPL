package com.yjx.launcher.ui.model;

/**
 * 版本类型：对应官方清单的 type 字段，决定右侧标签文案与配色（CSS 类）。
 */
public enum VersionType {

    RELEASE("正式版", "tag-release"),
    SNAPSHOT("快照", "tag-snapshot"),
    OTHER("其他", "tag-other");

    private final String label;
    private final String styleClass;

    VersionType(String label, String styleClass) {
        this.label = label;
        this.styleClass = styleClass;
    }

    public String label() {
        return label;
    }

    public String styleClass() {
        return styleClass;
    }

    /** 把官方清单的 type（release / snapshot / old_beta / old_alpha …）映射为界面类型。 */
    public static VersionType of(String rawType) {
        if (rawType == null) {
            return OTHER;
        }
        return switch (rawType.toLowerCase(java.util.Locale.ROOT)) {
            case "release" -> RELEASE;
            case "snapshot" -> SNAPSHOT;
            default -> OTHER;
        };
    }
}
