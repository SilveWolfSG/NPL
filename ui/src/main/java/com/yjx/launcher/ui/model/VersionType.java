package com.yjx.launcher.ui.model;

/**
 * 版本类型：决定列表里的标签文案与配色（CSS 类）。
 */
public enum VersionType {

    RELEASE("正式版", "tag-release"),
    SNAPSHOT("快照", "tag-snapshot"),
    MODDED("模组", "tag-modd");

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
}
