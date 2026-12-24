package com.yjx.launcher.env;

import com.yjx.launcher.model.Rule;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleEngineTest {

    private static final SystemEnvironment WINDOWS =
            new SystemEnvironment("windows", "x86_64", "10.0.22631", "x86_64");
    private static final SystemEnvironment LINUX =
            new SystemEnvironment("linux", "x86_64", "6.8.0", "x86_64");
    private static final SystemEnvironment MAC =
            new SystemEnvironment("osx", "arm64", "14.4.1", "arm64");

    private static Rule rule(String action) {
        Rule r = new Rule();
        r.action = action;
        return r;
    }

    private static Rule osRule(String action, String osName) {
        Rule r = rule(action);
        if (osName != null) {
            r.os = new Rule.Os();
            r.os.name = osName;
        }
        return r;
    }

    private static Rule featureRule(String action, Map<String, Boolean> features) {
        Rule r = rule(action);
        r.features = features;
        return r;
    }

    private static boolean allowed(List<Rule> rules, SystemEnvironment env) {
        return RuleEngine.isAllowed(rules, env, FeatureSet.defaults());
    }

    @Test
    void nullOrEmptyRulesAllowEverything() {
        assertTrue(allowed(null, WINDOWS));
        assertTrue(allowed(List.of(), WINDOWS));
        assertTrue(allowed(null, LINUX));
    }

    @Test
    void allowRuleOnlyAllowsMatchingPlatform() {
        List<Rule> windowsOnly = List.of(osRule(Rule.ALLOW, "windows"));
        assertTrue(allowed(windowsOnly, WINDOWS));
        assertFalse(allowed(windowsOnly, LINUX));
        assertFalse(allowed(windowsOnly, MAC));

        List<Rule> linuxOnly = List.of(osRule(Rule.ALLOW, "linux"));
        assertTrue(allowed(linuxOnly, LINUX));
        assertFalse(allowed(linuxOnly, WINDOWS));
    }

    @Test
    void rulesPresentButNoneMatchingMeansDenied() {
        // Mojang 语义：有 rules 时默认不允许，只有命中的 allow 才能放行
        assertFalse(allowed(List.of(osRule(Rule.DENY, "osx")), WINDOWS));
        assertFalse(allowed(List.of(osRule(Rule.DENY, "osx")), MAC));
        assertFalse(allowed(List.of(osRule(Rule.ALLOW, "osx")), WINDOWS));
    }

    @Test
    void lastMatchingRuleWins() {
        assertTrue(allowed(List.of(osRule(Rule.DENY, "windows"), osRule(Rule.ALLOW, "windows")), WINDOWS));
        assertFalse(allowed(List.of(osRule(Rule.ALLOW, "windows"), osRule(Rule.DENY, "windows")), WINDOWS));
        // 后面的规则不命中时，不覆盖前面命中的结果
        assertTrue(allowed(List.of(
                osRule(Rule.ALLOW, "windows"),
                osRule(Rule.DENY, "linux"),
                osRule(Rule.ALLOW, "osx")), WINDOWS));
        assertFalse(allowed(List.of(
                osRule(Rule.DENY, "windows"),
                osRule(Rule.ALLOW, "linux")), WINDOWS));
    }

    @Test
    void ruleWithoutConditionsMatchesEveryPlatform() {
        assertTrue(allowed(List.of(rule(Rule.ALLOW)), WINDOWS));
        assertTrue(allowed(List.of(rule(Rule.ALLOW)), LINUX));
        assertFalse(allowed(List.of(rule(Rule.DENY)), WINDOWS));
        assertTrue(allowed(List.of(rule(Rule.ALLOW), osRule(Rule.DENY, "windows")), LINUX));
        assertFalse(allowed(List.of(rule(Rule.ALLOW), osRule(Rule.DENY, "windows")), WINDOWS));
    }

    @Test
    void osArchAndExactVersionMustMatchToo() {
        Rule armOnly = rule(Rule.ALLOW);
        armOnly.os = new Rule.Os();
        armOnly.os.arch = "arm64";
        assertTrue(allowed(List.of(armOnly), MAC));
        assertFalse(allowed(List.of(armOnly), WINDOWS));

        Rule exactVersion = rule(Rule.ALLOW);
        exactVersion.os = new Rule.Os();
        exactVersion.os.version = "10.0.22631";
        assertTrue(allowed(List.of(exactVersion), WINDOWS));
        assertFalse(allowed(List.of(exactVersion), new SystemEnvironment("windows", "x86_64", "10.0.19045", "x86_64")));

        Rule wrongArch = rule(Rule.ALLOW);
        wrongArch.os = new Rule.Os();
        wrongArch.os.name = "windows";
        wrongArch.os.arch = "arm64";
        assertFalse(allowed(List.of(wrongArch), WINDOWS));
    }

    private static Rule versionRangeRule(String min, String max) {
        Rule r = rule(Rule.ALLOW);
        r.os = new Rule.Os();
        r.os.name = "windows";
        r.os.versionRange = new Rule.VersionRange();
        r.os.versionRange.min = min;
        r.os.versionRange.max = max;
        return r;
    }

    private static SystemEnvironment winVersion(String version) {
        return new SystemEnvironment("windows", "x86_64", version, "x86_64");
    }

    @Test
    void osVersionRangeChecksBounds() {
        List<Rule> range = List.of(versionRangeRule("10.0.17134", "10.0.22631"));
        assertTrue(allowed(range, winVersion("10.0.22631")), "达到上限（含）应允许");
        assertTrue(allowed(range, winVersion("10.0.17134")), "达到下限（含）应允许");
        assertTrue(allowed(range, winVersion("10.0.19045")));
        assertFalse(allowed(range, winVersion("10.0.17133")), "低于下限应拒绝");
        assertFalse(allowed(range, winVersion("10.0.22632")), "高于上限应拒绝");
        assertFalse(allowed(range, winVersion("10.0.10000")), "按下限拒绝");
        assertFalse(allowed(range, LINUX), "os.name 不匹配时版本范围不应生效");
    }

    @Test
    void osVersionRangeSupportsOpenEndedBounds() {
        List<Rule> minOnly = List.of(versionRangeRule("10.0.19045", null));
        assertTrue(allowed(minOnly, winVersion("10.0.19045")));
        assertTrue(allowed(minOnly, winVersion("10.0.22631")));
        assertTrue(allowed(minOnly, winVersion("11.0.1")));
        assertFalse(allowed(minOnly, winVersion("10.0.19044")));

        List<Rule> maxOnly = List.of(versionRangeRule(null, "10.0.19045"));
        assertTrue(allowed(maxOnly, winVersion("10.0.19045")));
        assertTrue(allowed(maxOnly, winVersion("10.0.19044")));
        assertFalse(allowed(maxOnly, winVersion("10.0.19046")));
    }

    @Test
    void featureRulesRequireExactFlagValue() {
        FeatureSet defaults = FeatureSet.defaults();
        Rule needCustomResolution = featureRule(Rule.ALLOW, Map.of("has_custom_resolution", true));
        assertFalse(RuleEngine.isAllowed(List.of(needCustomResolution), WINDOWS, defaults));
        assertTrue(RuleEngine.isAllowed(List.of(needCustomResolution), WINDOWS,
                defaults.set("has_custom_resolution", true)));

        Rule notDemo = featureRule(Rule.ALLOW, Map.of("is_demo_user", false));
        assertTrue(RuleEngine.isAllowed(List.of(notDemo), WINDOWS, FeatureSet.defaults()),
                "未显式设置的 feature 视为 false");
        assertFalse(RuleEngine.isAllowed(List.of(notDemo), WINDOWS,
                FeatureSet.defaults().set("is_demo_user", true)));

        Rule both = featureRule(Rule.ALLOW, Map.of("a", true, "b", true));
        assertFalse(RuleEngine.isAllowed(List.of(both), WINDOWS, FeatureSet.defaults().set("a", true)));
        assertTrue(RuleEngine.isAllowed(List.of(both), WINDOWS,
                FeatureSet.defaults().set("a", true).set("b", true)));
    }

    @Test
    void featureDenyRuleOverridesUnconditionalAllow() {
        List<Rule> rules = List.of(
                rule(Rule.ALLOW),
                featureRule(Rule.DENY, Map.of("has_custom_resolution", true)));
        assertTrue(RuleEngine.isAllowed(rules, WINDOWS, FeatureSet.defaults()));
        assertFalse(RuleEngine.isAllowed(rules, WINDOWS,
                FeatureSet.defaults().set("has_custom_resolution", true)));
    }

    @Test
    void compareVersionsIsNumericNotLexicographic() {
        assertEquals(1, Integer.signum(RuleEngine.compareVersions("10.0.22631", "10.0.17134")));
        assertEquals(-1, Integer.signum(RuleEngine.compareVersions("1.9", "1.10")));
        assertEquals(0, RuleEngine.compareVersions("1.0", "1.0.0"), "缺失段视为 0");
        assertEquals(-1, Integer.signum(RuleEngine.compareVersions("17", "17.0.1")));
        assertEquals(1, Integer.signum(RuleEngine.compareVersions("21", "17")));
        assertEquals(1, Integer.signum(RuleEngine.compareVersions("17.0.1+12", "17.0.1")), "构建号（+12）更大");
        assertEquals(0, RuleEngine.compareVersions("17-ea", "17"));
        assertEquals(-1, Integer.signum(RuleEngine.compareVersions("9.0.1", "10.0.0")));
        // 非数字段按 0 处理，不抛异常
        assertEquals(0, RuleEngine.compareVersions("1.x", "1"));
    }
}
