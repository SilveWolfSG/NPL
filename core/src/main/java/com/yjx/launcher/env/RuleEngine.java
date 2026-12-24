package com.yjx.launcher.env;

import com.yjx.launcher.model.Rule;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 实现 Mojang rules 判定语义：
 * 无规则 => 允许；有规则 => 遍历全部规则，最后一条命中的规则决定结果。
 */
public final class RuleEngine {

    private RuleEngine() {
    }

    public static boolean isAllowed(List<Rule> rules, SystemEnvironment env, FeatureSet features) {
        if (rules == null || rules.isEmpty()) {
            return true;
        }
        boolean allowed = false;
        for (Rule rule : rules) {
            if (matches(rule, env, features)) {
                allowed = Rule.ALLOW.equals(rule.action);
            }
        }
        return allowed;
    }

    private static boolean matches(Rule rule, SystemEnvironment env, FeatureSet features) {
        if (rule.os != null && !matchesOs(rule.os, env)) {
            return false;
        }
        if (rule.features != null && !matchesFeatures(rule.features, features)) {
            return false;
        }
        return true;
    }

    private static boolean matchesOs(Rule.Os os, SystemEnvironment env) {
        if (os.name != null && !os.name.equals(env.osName())) {
            return false;
        }
        if (os.arch != null && !os.arch.equals(env.osArch())) {
            return false;
        }
        // Mojang 的 os.version 是正则（如 1.16.5 / 1.18.2 里的 "^10\\." 用来匹配
        // Windows 10+，命中后追加 -Dos.name=Windows 10 -Dos.version=10.0）。
        // 以前按精确字符串相等比较，"^10\\." 永远不等于 "10.0"，这条规则永远不会命中。
        if (os.version != null && !matchesOsVersion(os.version, env.osVersion())) {
            return false;
        }
        if (os.versionRange != null && !matchesVersionRange(os.versionRange, env.osVersion())) {
            return false;
        }
        return true;
    }

    /** os.version 按正则匹配（与官方启动器一致的 find 语义）；正则写坏时退回精确比较。 */
    private static boolean matchesOsVersion(String pattern, String version) {
        if (version == null) {
            return false;
        }
        try {
            return Pattern.compile(pattern).matcher(version).find();
        } catch (PatternSyntaxException e) {
            return pattern.equals(version);
        }
    }

    private static boolean matchesVersionRange(Rule.VersionRange range, String version) {
        if (range.min != null && compareVersions(version, range.min) < 0) {
            return false;
        }
        if (range.max != null && compareVersions(version, range.max) > 0) {
            return false;
        }
        return true;
    }

    /**
     * 按点号分段做数值比较，缺失段视为 0。
     * 例："10.0.22631" vs "10.0.17134" => 1
     */
    public static int compareVersions(String a, String b) {
        String[] pa = a.split("[.\\-+]");
        String[] pb = b.split("[.\\-+]");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length ? parseIntSafe(pa[i]) : 0;
            int vb = i < pb.length ? parseIntSafe(pb[i]) : 0;
            if (va != vb) {
                return Integer.compare(va, vb);
            }
        }
        return 0;
    }

    private static int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static boolean matchesFeatures(Map<String, Boolean> required, FeatureSet features) {
        for (Map.Entry<String, Boolean> e : required.entrySet()) {
            if (features.isEnabled(e.getKey()) != Boolean.TRUE.equals(e.getValue())) {
                return false;
            }
        }
        return true;
    }
}
