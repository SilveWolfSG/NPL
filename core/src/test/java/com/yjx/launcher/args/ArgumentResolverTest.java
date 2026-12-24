package com.yjx.launcher.args;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.yjx.launcher.env.FeatureSet;
import com.yjx.launcher.env.SystemEnvironment;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArgumentResolverTest {

    private static final SystemEnvironment WINDOWS =
            new SystemEnvironment("windows", "x86_64", "10.0.22631", "x86_64");
    private static final SystemEnvironment MAC =
            new SystemEnvironment("osx", "arm64", "14.4.1", "arm64");
    private static final SystemEnvironment LINUX =
            new SystemEnvironment("linux", "x86_64", "6.8.0", "x86_64");

    private static final Map<String, String> VARS = Map.of(
            "auth_player_name", "Steve",
            "version_name", "1.20.1",
            "game_directory", "C:\\Games\\.minecraft",
            "assets_root", "/home/steve/assets",
            "auth_uuid", "00000000000000000000000000000000"
    );

    private static List<JsonElement> parse(String json) {
        return JsonParser.parseString(json).getAsJsonArray().asList();
    }

    private static List<String> resolve(String json, SystemEnvironment env, FeatureSet features) {
        return ArgumentResolver.resolve(parse(json), env, features, VARS);
    }

    @Test
    void substitutesPlaceholdersInPlainStrings() {
        List<String> out = resolve("""
                ["--username", "${auth_player_name}",
                 "--version", "${version_name}",
                 "--gameDir", "${game_directory}",
                 "--assetsDir", "${assets_root}",
                 "--uuid", "${auth_uuid}",
                 "--userId", "${auth_uuid}",
                 "--userType", "legacy"]
                """, WINDOWS, FeatureSet.defaults());

        assertEquals(List.of(
                "--username", "Steve",
                "--version", "1.20.1",
                "--gameDir", "C:\\Games\\.minecraft",
                "--assetsDir", "/home/steve/assets",
                "--uuid", "00000000000000000000000000000000",
                "--userId", "00000000000000000000000000000000",
                "--userType", "legacy"), out);
    }

    @Test
    void substituteKeepsLiteralDollarAndBackslashInValues() {
        Map<String, String> vars = Map.of("dir", "C:\\mc\\$root\\");
        assertEquals("--dir=C:\\mc\\$root\\", ArgumentResolver.substitute("--dir=${dir}", vars));
        // 值里的 $ 不会被当成反向引用
        assertEquals("$1-$2", ArgumentResolver.substitute("${a}-${b}", Map.of("a", "$1", "b", "$2")));
    }

    @Test
    void unknownPlaceholdersAreRemovedAndMalformedOnesKept() {
        assertEquals("", ArgumentResolver.substitute("${nope}", VARS));
        assertEquals("--x=", ArgumentResolver.substitute("--x=${nope}", VARS));
        assertEquals("----", ArgumentResolver.substitute("--${nope}--", VARS));
        assertEquals("prefix-Steve-suffix", ArgumentResolver.substitute(
                "prefix-${auth_player_name}-suffix", VARS));
        // 没有闭合 } 的占位符原样保留
        assertEquals("abc${def", ArgumentResolver.substitute("abc${def", VARS));
        assertEquals("abc-Steve-ghi${jkl", ArgumentResolver.substitute("abc-${auth_player_name}-ghi${jkl", VARS));
        // 无占位符直接返回原串；null 原样返回
        assertEquals("plain", ArgumentResolver.substitute("plain", VARS));
        assertEquals("", ArgumentResolver.substitute("", VARS));
        assertNull(ArgumentResolver.substitute(null, VARS));
    }

    @Test
    void substitutionIsSinglePassAndDoesNotReexpandValues() {
        Map<String, String> vars = Map.of("a", "${b}", "b", "X");
        assertEquals("${b}", ArgumentResolver.substitute("${a}", vars));
        assertEquals(List.of("--v", "${b}"), ArgumentResolver.resolve(
                parse("[\"--v\", \"${a}\"]"), WINDOWS, FeatureSet.defaults(), vars));
    }

    @Test
    void skipsNullEmptyAndNonScalarElements() {
        List<String> out = resolve("""
                [null, "", "--keep", "${missing}", "${also_missing}", ["--nested"], 123, true]
                """, WINDOWS, FeatureSet.defaults());

        // 数字/布尔 primitive 按字符串取出；空串和替换后为空的占位符被丢弃；嵌套数组跳过
        assertEquals(List.of("--keep", "123", "true"), out);
        assertTrue(ArgumentResolver.resolve(null, WINDOWS, FeatureSet.defaults(), VARS).isEmpty());
        assertTrue(ArgumentResolver.resolve(new ArrayList<>(), WINDOWS, FeatureSet.defaults(), VARS).isEmpty());
    }

    @Test
    void ruleGatedArgumentsOnlyAppearOnMatchingPlatform() {
        String json = """
                [
                  "--plain",
                  {"rules": [{"action": "allow", "os": {"name": "windows"}}], "value": "--win-only"},
                  {"rules": [{"action": "allow", "os": {"name": "osx"}}], "value": ["--mac-a", "--mac-b"]},
                  {"rules": [{"action": "allow", "os": {"name": "windows"}},
                             {"action": "deny", "os": {"name": "windows", "arch": "x86"}}],
                   "value": "--win-not-x86"},
                  {"value": "--always"},
                  {"rules": [{"action": "deny"}], "value": "--denied-everywhere"},
                  {"rules": [{"action": "allow", "os": {"name": "windows"}}]},
                  {"rules": [{"action": "allow", "os": {"name": "linux"}}], "value": []}
                ]
                """;

        assertEquals(List.of("--plain", "--win-only", "--win-not-x86", "--always"),
                resolve(json, WINDOWS, FeatureSet.defaults()));
        assertEquals(List.of("--plain", "--mac-a", "--mac-b", "--always"),
                resolve(json, MAC, FeatureSet.defaults()));
        assertEquals(List.of("--plain", "--always"),
                resolve(json, LINUX, FeatureSet.defaults()));
    }

    @Test
    void featureGatedArgumentsFollowFeatureSet() {
        String json = """
                [
                  {"rules": [{"action": "allow", "features": {"has_custom_resolution": true}}],
                   "value": ["--resolution", "1280x720"]},
                  {"rules": [{"action": "allow", "features": {"is_demo_user": false}}],
                   "value": "--not-demo"},
                  {"rules": [{"action": "allow", "features": {"has_quick_plays_support": true}}],
                   "value": "--quick-play"}
                ]
                """;

        assertEquals(List.of("--not-demo"), resolve(json, WINDOWS, FeatureSet.defaults()));
        assertEquals(List.of("--resolution", "1280x720", "--not-demo"),
                resolve(json, WINDOWS, FeatureSet.defaults().set("has_custom_resolution", true)));
        assertEquals(List.of("--resolution", "1280x720", "--quick-play"),
                resolve(json, WINDOWS, FeatureSet.defaults()
                        .set("has_custom_resolution", true)
                        .set("is_demo_user", true)
                        .set("has_quick_plays_support", true)));
    }

    @Test
    void substitutesInsideRuleValuesAndArrays() {
        String json = """
                [
                  {"rules": [{"action": "allow", "os": {"name": "windows"}}],
                   "value": ["--name", "${auth_player_name}", "--dir=${game_directory}", "--x=${unknown}", "--y=${unknown}z"]}
                ]
                """;

        assertEquals(List.of("--name", "Steve", "--dir=C:\\Games\\.minecraft", "--x=", "--y=z"),
                resolve(json, WINDOWS, FeatureSet.defaults()));
        assertTrue(resolve(json, MAC, FeatureSet.defaults()).isEmpty());
    }

    @Test
    void missingRulesOrEmptyRulesAreTreatedAsUnconditional() {
        List<String> out = resolve("""
                [
                  {"value": "--no-rules-key"},
                  {"rules": [], "value": "--empty-rules"},
                  {"rules": "not-an-array", "value": "--malformed-rules"},
                  {"rules": [{"action": "allow", "os": {"name": "osx"}}], "value": "--mac"}
                ]
                """, WINDOWS, FeatureSet.defaults());

        assertEquals(List.of("--no-rules-key", "--empty-rules", "--malformed-rules"), out);
    }

    @Test
    void preservesInputOrder() {
        List<String> out = resolve("""
                [
                  {"rules": [{"action": "allow", "os": {"name": "windows"}}], "value": "--first"},
                  "--second",
                  {"rules": [{"action": "allow", "os": {"name": "windows"}}], "value": ["--third", "--fourth"]},
                  "--fifth"
                ]
                """, WINDOWS, FeatureSet.defaults());
        assertEquals(List.of("--first", "--second", "--third", "--fourth", "--fifth"), out);
    }
}
