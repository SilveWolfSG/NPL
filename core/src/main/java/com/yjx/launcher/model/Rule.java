package com.yjx.launcher.model;

import java.util.Map;

/** 平台/功能判定规则。action 为 allow 或 deny。 */
public class Rule {

    public static final String ALLOW = "allow";
    public static final String DENY = "deny";

    public String action;
    public Os os;
    /** 判定 feature 开关，如 is_demo_user=false 表示需要为 false */
    public Map<String, Boolean> features;

    public static class Os {
        /** windows / osx / linux */
        public String name;
        /** x86 / x86_64 / arm64 */
        public String arch;
        /** 精确版本号 */
        public String version;
        public VersionRange versionRange;
    }

    public static class VersionRange {
        /** 正则，下限（不包含此值） */
        public String min;
        /** 正则，上限（包含此值） */
        public String max;
    }
}
