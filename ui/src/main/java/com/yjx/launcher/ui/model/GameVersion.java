package com.yjx.launcher.ui.model;

/**
 * 版本列表用的展示模型（演示数据，尚未接 core 的真实版本解析）。
 *
 * @param id       版本 id，例如 "1.21.4"、"1.20.1-Forge 47.3.0"
 * @param detail   副标题，例如 "原版 · 最新正式版"
 * @param type     版本类型，决定右侧标签
 */
public record GameVersion(String id, String detail, VersionType type) {
}
