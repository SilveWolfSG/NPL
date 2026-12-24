package com.yjx.launcher.loader;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.yjx.launcher.model.Library;
import com.yjx.launcher.model.VersionJson;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionMergerTest {

    private static final Gson GSON = new Gson();

    private static VersionJson version(String json) {
        return GSON.fromJson(json, VersionJson.class);
    }

    private static List<String> plain(List<JsonElement> elements) {
        assertNotNull(elements);
        return elements.stream().map(JsonElement::getAsString).toList();
    }

    private static List<String> names(VersionJson v) {
        assertNotNull(v.libraries);
        return v.libraries.stream().map(lib -> lib.name).toList();
    }

    private static final String PARENT_JSON = """
            {
              "id": "1.20.1",
              "type": "release",
              "mainClass": "net.minecraft.client.main.Main",
              "assets": "5",
              "clientVersion": "1.20.1",
              "assetIndex": {"id": "5", "sha1": "parent-asset-sha1", "size": 10, "totalSize": 20,
                             "url": "https://piston-meta.mojang.com/asset-index.json"},
              "downloads": {"client": {"path": "parent-client.jar", "sha1": "psha", "size": 100,
                                       "url": "https://piston-data.mojang.com/client.jar"}},
              "logging": {"client": {"argument": "-Dlog4j.configurationFile=${path}",
                                     "file": {"id": "client-1.12.xml", "sha1": "lsha", "size": 5,
                                              "url": "https://piston-data.mojang.com/log.xml"},
                                     "type": "log4j2-xml"}},
              "releaseTime": "2023-06-12T13:25:51+00:00",
              "time": "2023-06-12T13:25:51+00:00",
              "minimumLauncherVersion": 21,
              "javaVersion": {"component": "java-runtime-gamma", "majorVersion": 17},
              "libraries": [
                {"name": "com.example:parent-lib:1.0", "url": "https://maven.example/"},
                {"name": "org.ow2.asm:asm:9.5"}
              ],
              "arguments": {
                "game": ["--username", "${auth_player_name}", "--version", "${version_name}"],
                "jvm": ["-Djava.library.path=${natives_directory}", "-cp", "${classpath}"],
                "default-user-jvm": [{"rules": [{"action": "allow", "os": {"name": "windows"}}], "value": "-XX:+UseG1GC"}]
              }
            }
            """;

    private static final String CHILD_JSON = """
            {
              "id": "1.20.1-forge-47.2.0",
              "mainClass": "cpw.mods.bootstraplauncher.BootstrapLauncher",
              "inheritsFrom": "1.20.1",
              "time": "2023-08-02T00:00:00+00:00",
              "minimumLauncherVersion": 1,
              "javaVersion": {"component": "java-runtime-gamma", "majorVersion": 17},
              "libraries": [
                {"name": "org.ow2.asm:asm:9.6"},
                {"name": "cpw.mods:securejarhandler:2.1.10"}
              ],
              "arguments": {
                "game": ["--launchTarget", "forgeclient"],
                "jvm": ["-DlegacyClassPath.file=${legacyClassPath}"]
              }
            }
            """;

    @Test
    void childOverridesIdentityWhileParentSuppliesAssetsAndDownloads() {
        VersionJson merged = VersionMerger.merge(version(CHILD_JSON), version(PARENT_JSON));

        assertEquals("1.20.1-forge-47.2.0", merged.id);
        assertEquals("release", merged.type, "子版本未指定 type 时继承父版本");
        assertEquals("cpw.mods.bootstraplauncher.BootstrapLauncher", merged.mainClass);
        assertNull(merged.inheritsFrom, "合并后不应再带 inheritsFrom");

        assertEquals("5", merged.assets);
        assertEquals("5", merged.assetIndex.id);
        assertEquals("parent-asset-sha1", merged.assetIndex.sha1);
        assertEquals("parent-client.jar", merged.downloads.client.path);
        assertEquals("https://piston-data.mojang.com/client.jar", merged.downloads.client.url);
        assertEquals("log4j2-xml", merged.logging.client.type);
        assertEquals("https://piston-data.mojang.com/log.xml", merged.logging.client.file.url);
        assertEquals("1.20.1", merged.clientVersion);
        assertEquals("2023-06-12T13:25:51+00:00", merged.releaseTime);
        assertEquals("2023-06-12T13:25:51+00:00", merged.time, "父版本的 time 优先");
        assertEquals(21, merged.minimumLauncherVersion, "取两边较大值");
    }

    @Test
    void librariesChildFirstAndDeduplicatedByGroupArtifactClassifier() {
        VersionJson merged = VersionMerger.merge(version(CHILD_JSON), version(PARENT_JSON));

        assertEquals(List.of(
                "org.ow2.asm:asm:9.6",
                "cpw.mods:securejarhandler:2.1.10",
                "com.example:parent-lib:1.0"), names(merged), "子库在前，同名父库被覆盖，其余父库追加在后");
        Library parentLib = merged.libraries.get(2);
        assertEquals("https://maven.example/", parentLib.url, "父库的其它字段应原样保留");
    }

    @Test
    void librariesWithDifferentClassifierAreNotTreatedAsDuplicates() {
        VersionJson child = version("""
                {"id": "child", "libraries": [
                  {"name": "org.lwjgl:lwjgl:3.3.2"},
                  {"name": "org.lwjgl:lwjgl:3.3.2:natives-windows"}
                ]}
                """);
        VersionJson parent = version("""
                {"id": "parent", "libraries": [
                  {"name": "org.lwjgl:lwjgl:3.3.1"},
                  {"name": "org.lwjgl:lwjgl:3.3.1:natives-windows"},
                  {"name": "org.lwjgl:lwjgl:3.3.1:natives-linux"},
                  {"name": "com.example:parent-lib:1.0"}
                ]}
                """);

        VersionJson merged = VersionMerger.merge(child, parent);

        assertEquals(List.of(
                "org.lwjgl:lwjgl:3.3.2",
                "org.lwjgl:lwjgl:3.3.2:natives-windows",
                "org.lwjgl:lwjgl:3.3.1:natives-linux",
                "com.example:parent-lib:1.0"), names(merged),
                "natives 分类器必须单独去重，不能被无 classifier 的同名库吃掉");
    }

    @Test
    void nullOrMissingLibrariesAreHandled() {
        VersionJson merged = VersionMerger.merge(version("{\"id\":\"child\"}"), version(PARENT_JSON));
        assertEquals(List.of("com.example:parent-lib:1.0", "org.ow2.asm:asm:9.5"), names(merged));

        VersionJson bothNull = VersionMerger.merge(version("{\"id\":\"child\"}"), version("{\"id\":\"parent\"}"));
        assertNotNull(bothNull.libraries);
        assertTrue(bothNull.libraries.isEmpty());

        VersionJson childOnly = VersionMerger.merge(
                version("{\"id\":\"child\",\"libraries\":[{\"name\":\"a:b:1\"}]}"),
                version("{\"id\":\"parent\"}"));
        assertEquals(List.of("a:b:1"), names(childOnly));
    }

    @Test
    void argumentsOrderParentGameThenChildGameAndChildJvmThenParentJvm() {
        VersionJson merged = VersionMerger.merge(version(CHILD_JSON), version(PARENT_JSON));

        assertNotNull(merged.arguments);
        assertEquals(List.of(
                "--username", "${auth_player_name}", "--version", "${version_name}",
                "--launchTarget", "forgeclient"), plain(merged.arguments.game),
                "game 参数：父在前，子追加在后");
        assertEquals(List.of(
                "-DlegacyClassPath.file=${legacyClassPath}",
                "-Djava.library.path=${natives_directory}", "-cp", "${classpath}"),
                plain(merged.arguments.jvm), "jvm 参数：子在前，父补齐在后");
        assertEquals(1, merged.arguments.defaultUserJvm.size());
        assertEquals("-XX:+UseG1GC", merged.arguments.defaultUserJvm.get(0)
                .getAsJsonObject().get("value").getAsString());
        assertTrue(merged.arguments.defaultUserJvm.get(0).getAsJsonObject().has("rules"),
                "条件参数对象应原样保留（含 rules）");
    }

    @Test
    void childDefaultUserJvmOverridesParentAndMissingArgumentsYieldEmptyLists() {
        VersionJson child = version("""
                {"id": "child", "arguments": {"game": ["--child-game"],
                 "default-user-jvm": ["-XX:+UseZGC"]}}
                """);
        VersionJson parent = version("""
                {"id": "parent", "arguments": {"jvm": ["-Xmx1G"],
                 "default-user-jvm": ["-XX:+UseG1GC"]}}
                """);
        VersionJson merged = VersionMerger.merge(child, parent);
        assertEquals(List.of("--child-game"), plain(merged.arguments.game));
        assertEquals(List.of("-Xmx1G"), plain(merged.arguments.jvm));
        assertEquals(List.of("-XX:+UseZGC"), plain(merged.arguments.defaultUserJvm));

        VersionJson noArgs = VersionMerger.merge(version("{\"id\":\"c\"}"), version("{\"id\":\"p\"}"));
        assertNotNull(noArgs.arguments);
        assertTrue(noArgs.arguments.game.isEmpty());
        assertTrue(noArgs.arguments.jvm.isEmpty());
        assertNull(noArgs.arguments.defaultUserJvm);
    }

    @Test
    void javaVersionPicksHigherMajorFromEitherSide() {
        VersionJson parent17 = version("{\"id\":\"p\",\"javaVersion\":{\"component\":\"java-runtime-gamma\",\"majorVersion\":17}}");
        VersionJson child21 = version("{\"id\":\"c\",\"javaVersion\":{\"component\":\"java-runtime-delta\",\"majorVersion\":21}}");
        VersionJson child17 = version("{\"id\":\"c\",\"javaVersion\":{\"component\":\"old\",\"majorVersion\":17}}");
        VersionJson parent21 = version("{\"id\":\"p\",\"javaVersion\":{\"component\":\"java-runtime-delta\",\"majorVersion\":21}}");

        VersionJson childHigher = VersionMerger.merge(child21, parent17);
        assertEquals(21, childHigher.javaVersion.majorVersion);
        assertEquals("java-runtime-delta", childHigher.javaVersion.component);

        VersionJson parentHigher = VersionMerger.merge(child17, parent21);
        assertEquals(21, parentHigher.javaVersion.majorVersion);
        assertEquals("java-runtime-delta", parentHigher.javaVersion.component);

        VersionJson childNull = VersionMerger.merge(version("{\"id\":\"c\"}"), parent17);
        assertEquals(17, childNull.javaVersion.majorVersion);

        VersionJson parentNull = VersionMerger.merge(child21, version("{\"id\":\"p\"}"));
        assertEquals(21, parentNull.javaVersion.majorVersion);

        VersionJson bothNull = VersionMerger.merge(version("{\"id\":\"c\"}"), version("{\"id\":\"p\"}"));
        assertNull(bothNull.javaVersion);
    }

    @Test
    void childScalarFallbacksWhenParentLacksOptionalSections() {
        VersionJson child = version("""
                {"id": "c", "type": "snapshot", "mainClass": "child.Main", "time": "child-time",
                 "logging": {"client": {"argument": "-Dchild=true", "type": "log4j2-xml"}}}
                """);
        VersionJson parent = version("{\"id\":\"p\",\"time\":\"parent-time\",\"minimumLauncherVersion\":5}");

        VersionJson merged = VersionMerger.merge(child, parent);

        assertEquals("snapshot", merged.type);
        assertEquals("child.Main", merged.mainClass);
        assertEquals("parent-time", merged.time);
        assertEquals(5, merged.minimumLauncherVersion);
        assertNotNull(merged.logging, "父版本无 logging 时退回子版本");
        assertEquals("-Dchild=true", merged.logging.client.argument);
        assertSame(parent.assetIndex, merged.assetIndex);
        assertSame(parent.downloads, merged.downloads);
        assertSame(parent.assets, merged.assets);
    }

    @Test
    void oldStyleMinecraftArgumentsInheritsFromParentUnlessChildOverrides() {
        VersionJson parent = version("""
                {"id": "1.12.2", "minecraftArguments": "--username ${auth_player_name} --version ${version_name} --tweakClass net.minecraftforge.fml.common.launcher.FMLTweaker"}
                """);
        VersionJson childWithoutOwn = version("{\"id\":\"1.12.2-forge\",\"inheritsFrom\":\"1.12.2\"}");
        VersionJson childBlank = version("{\"id\":\"1.12.2-forge\",\"minecraftArguments\":\"   \"}");
        VersionJson childOverride = version("{\"id\":\"1.12.2-forge\",\"minecraftArguments\":\"--username ${auth_player_name} --gameDir ${game_directory}\"}");

        VersionJson inherited = VersionMerger.merge(childWithoutOwn, parent);
        assertEquals(parent.minecraftArguments, inherited.minecraftArguments);
        assertTrue(inherited.arguments.game.isEmpty() && inherited.arguments.jvm.isEmpty());

        VersionJson inheritedFromBlank = VersionMerger.merge(childBlank, parent);
        assertEquals(parent.minecraftArguments, inheritedFromBlank.minecraftArguments);

        VersionJson overridden = VersionMerger.merge(childOverride, parent);
        assertEquals(childOverride.minecraftArguments, overridden.minecraftArguments);
        assertFalse(overridden.minecraftArguments.isBlank());
    }
}
