package com.yjx.launcher.env;

import java.util.HashMap;
import java.util.Map;

/**
 * rules 判定用的 feature 开关集合。
 * 未显式设置的 feature 一律视为 false，与官方启动器一致。
 */
public final class FeatureSet {

    private final Map<String, Boolean> flags = new HashMap<>();

    public static FeatureSet defaults() {
        FeatureSet f = new FeatureSet();
        // 官方默认行为：不在启动参数里附带自定义分辨率与 quick play
        f.set("has_custom_resolution", false);
        return f;
    }

    public FeatureSet set(String key, boolean value) {
        flags.put(key, value);
        return this;
    }

    public boolean isEnabled(String key) {
        return Boolean.TRUE.equals(flags.get(key));
    }

    public Map<String, Boolean> asMap() {
        return Map.copyOf(flags);
    }

    @Override
    public String toString() {
        return flags.toString();
    }
}
