package com.yjx.launcher.mod;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModScannerTest {

    @TempDir
    Path tempDir;

    private Path modsDir;

    @BeforeEach
    void setUp() throws IOException {
        modsDir = Files.createDirectories(tempDir.resolve("mods"));
    }

    @AfterEach
    void clearCache() {
        ModScanner.invalidateCache(modsDir);
    }

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private Path writeJar(String fileName, Map<String, byte[]> entries) throws IOException {
        Path jar = modsDir.resolve(fileName);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
        return jar;
    }

    private static Map<String, byte[]> entries(Object... keyValues) {
        Map<String, byte[]> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            Object value = keyValues[i + 1];
            map.put((String) keyValues[i], value instanceof byte[] b ? b : utf8(value.toString()));
        }
        return map;
    }

    private static ModScanner.ModInfo byFileName(List<ModScanner.ModInfo> mods, String fileName) {
        return mods.stream().filter(m -> m.fileName().equals(fileName)).findFirst()
                .orElseThrow(() -> new AssertionError("未扫描到 " + fileName + "，实际: " + mods));
    }

    private static List<String> fileNames(List<ModScanner.ModInfo> mods) {
        return mods.stream().map(ModScanner.ModInfo::fileName).toList();
    }

    @Test
    void readsFabricMetadataAndStringIcon() throws IOException {
        byte[] icon = {1, 2, 3, 4};
        Path jar = writeJar("fabric-api.jar", entries(
                "fabric.mod.json", """
                        {"schemaVersion": 1, "id": "fabric-api", "name": "Fabric API",
                         "version": "0.92.0+1.20.1", "icon": "assets/fabric-api/icon.png"}
                        """,
                "assets/fabric-api/icon.png", icon,
                "com/example/Main.class", new byte[]{9}));

        List<ModScanner.ModInfo> mods = ModScanner.scan(modsDir);

        assertEquals(1, mods.size());
        ModScanner.ModInfo info = mods.get(0);
        assertEquals(jar, info.path());
        assertEquals("fabric-api.jar", info.fileName());
        assertEquals("fabric-api", info.modId());
        assertEquals("Fabric API", info.name());
        assertEquals("0.92.0+1.20.1", info.version());
        assertEquals("Fabric", info.loader());
        assertTrue(info.enabled());
        assertArrayEquals(icon, info.icon());
        assertEquals("Fabric API", info.displayName());
    }

    @Test
    void fabricIconObjectPrefersSmallSizeAndMissingIconIsNull() throws IOException {
        byte[] small = {6, 4};
        byte[] large = {1, 2, 8};
        writeJar("sodium.jar", entries(
                "fabric.mod.json", """
                        {"id": "sodium", "name": "Sodium", "version": "0.5.8",
                         "icon": {"128": "icon128.png", "64": "icon64.png"}}
                        """,
                "icon64.png", small,
                "icon128.png", large));
        writeJar("noicon.jar", entries(
                "fabric.mod.json", "{\"id\":\"noicon\",\"name\":\"No Icon\",\"version\":\"1.0\"}"));

        List<ModScanner.ModInfo> mods = ModScanner.scan(modsDir);

        ModScanner.ModInfo sodium = byFileName(mods, "sodium.jar");
        assertArrayEquals(small, sodium.icon(), "icon 为对象时应优先取较小尺寸 64");
        assertEquals(small.length, sodium.icon().length);
        assertNull(byFileName(mods, "noicon.jar").icon());
    }

    @Test
    void readsForgeTomlMetadataAndLogo() throws IOException {
        byte[] logo = {(byte) 0x89, 0x50, 0x4E, 0x47};
        writeJar("jei.jar", entries(
                "META-INF/mods.toml", """
                        modLoader="javafml"
                        loaderVersion="[47,)"
                        license="MIT"

                        [[mods]]
                        modId="jei"
                        displayName="Just Enough Items"
                        version="15.2.0.27"
                        logoFile="logo.png"
                        """,
                "logo.png", logo));

        List<ModScanner.ModInfo> mods = ModScanner.scan(modsDir);

        ModScanner.ModInfo jei = byFileName(mods, "jei.jar");
        assertEquals("jei", jei.modId());
        assertEquals("Just Enough Items", jei.name());
        assertEquals("15.2.0.27", jei.version());
        assertEquals("Forge", jei.loader());
        assertTrue(jei.enabled());
        assertArrayEquals(logo, jei.icon());
    }

    @Test
    void readsNeoForgeTomlAndDropsPlaceholderVersions() throws IOException {
        writeJar("neoforge-test.jar", entries(
                "META-INF/neoforge.mods.toml", """
                        modLoader="javafml"
                        [[mods]]
                        modId="neoforge-test"
                        displayName="Neo Test"
                        version="${file.jarVersion}"
                        """));
        writeJar("forge-minimal.jar", entries(
                "META-INF/mods.toml", """
                        [[mods]]
                        modId="forge-minimal"
                        version="${file.jarVersion}"
                        """));

        List<ModScanner.ModInfo> mods = ModScanner.scan(modsDir);

        ModScanner.ModInfo neo = byFileName(mods, "neoforge-test.jar");
        assertEquals("neoforge-test", neo.modId());
        assertEquals("Neo Test", neo.name());
        assertEquals("NeoForge", neo.loader());
        assertNull(neo.version(), "Forge 占位符 ${file.jarVersion} 不是真版本号");
        assertNull(neo.icon());

        ModScanner.ModInfo minimal = byFileName(mods, "forge-minimal.jar");
        assertEquals("forge-minimal", minimal.modId());
        assertEquals("Forge", minimal.loader());
        assertNull(minimal.name());
        assertEquals("forge-minimal.jar", minimal.displayName(), "没有 displayName 时回退到文件名");
        assertNull(minimal.version());
    }

    @Test
    void disabledAndCorruptFilesAreReportedWithoutBreakingScan() throws IOException {
        writeJar("alpha.jar", entries("fabric.mod.json", "{\"id\":\"alpha\",\"name\":\"Alpha\",\"version\":\"1.0\"}"));
        writeJar("beta.jar.disabled", entries("fabric.mod.json", "{\"id\":\"beta\",\"name\":\"Beta\",\"version\":\"2.0\"}"));
        Files.writeString(modsDir.resolve("broken.jar"), "this is not a zip file");
        Files.writeString(modsDir.resolve("readme.txt"), "not a mod");
        Files.writeString(modsDir.resolve("archive.zip"), "not a mod either");
        Files.createDirectories(modsDir.resolve("folder.jar"));

        List<ModScanner.ModInfo> mods = ModScanner.scan(modsDir);

        assertEquals(List.of("alpha.jar", "beta.jar.disabled", "broken.jar"), fileNames(mods),
                "只收 .jar / .jar.disabled 普通文件，按文件名不区分大小写排序");
        ModScanner.ModInfo alpha = byFileName(mods, "alpha.jar");
        assertTrue(alpha.enabled());
        assertEquals("alpha", alpha.modId());

        ModScanner.ModInfo beta = byFileName(mods, "beta.jar.disabled");
        assertFalse(beta.enabled(), "禁用文件后缀应标记为未启用");
        assertEquals("beta", beta.modId(), "禁用后仍应能读出元数据");
        assertEquals("Beta", beta.name());
        assertEquals("Fabric", beta.loader());

        ModScanner.ModInfo broken = byFileName(mods, "broken.jar");
        assertTrue(broken.enabled());
        assertNull(broken.modId());
        assertNull(broken.name());
        assertNull(broken.version());
        assertNull(broken.loader());
        assertNull(broken.icon());
        assertEquals("broken.jar", broken.displayName(), "坏 jar 按文件名展示");

        assertEquals(Set.of("alpha"), ModScanner.enabledModIds(modsDir),
                "禁用的 Mod 和坏文件不计入已启用 id");
    }

    @Test
    void acceptsUppercaseExtensionAndSortsCaseInsensitively() throws IOException {
        writeJar("b.jar", entries("fabric.mod.json", "{\"id\":\"b\",\"version\":\"1.0\"}"));
        writeJar("A.jar", entries("fabric.mod.json", "{\"id\":\"a\",\"version\":\"1.0\"}"));
        writeJar("c.JAR", entries("fabric.mod.json", "{\"id\":\"c\",\"version\":\"1.0\"}"));

        List<ModScanner.ModInfo> mods = ModScanner.scan(modsDir);

        assertEquals(List.of("A.jar", "b.jar", "c.JAR"), fileNames(mods));
        assertEquals(Set.of("a", "b", "c"), ModScanner.enabledModIds(modsDir));
    }

    @Test
    void missingOrEmptyDirectoryYieldsEmptyList() throws IOException {
        assertTrue(ModScanner.scan(null).isEmpty());
        assertTrue(ModScanner.scan(tempDir.resolve("does-not-exist")).isEmpty());
        assertTrue(ModScanner.scan(modsDir).isEmpty());
        assertTrue(ModScanner.scanCached(null).isEmpty());
        assertTrue(ModScanner.scanCached(tempDir.resolve("does-not-exist")).isEmpty());
        assertTrue(ModScanner.enabledModIds(tempDir.resolve("does-not-exist")).isEmpty());
        ModScanner.invalidateCache(null); // 不应抛异常
    }

    @Test
    void disableEnableDeleteRoundTripKeepsCacheConsistent() throws IOException {
        Path jar = writeJar("sodium.jar", entries(
                "fabric.mod.json", "{\"id\":\"sodium\",\"name\":\"Sodium\",\"version\":\"0.5.8\"}"));

        assertEquals(1, ModScanner.scanCached(modsDir).size());
        assertTrue(ModScanner.scanCached(modsDir).get(0).enabled());
        assertEquals(Set.of("sodium"), ModScanner.enabledModIds(modsDir));

        Path disabled = ModScanner.disable(jar);
        assertEquals(modsDir.resolve("sodium.jar.disabled"), disabled);
        assertFalse(Files.exists(jar));
        assertTrue(Files.exists(disabled));
        assertTrue(ModScanner.enabledModIds(modsDir).isEmpty(), "禁用后缓存应失效，不再算已启用");
        List<ModScanner.ModInfo> afterDisable = ModScanner.scanCached(modsDir);
        assertEquals(1, afterDisable.size());
        assertFalse(afterDisable.get(0).enabled());
        assertEquals("sodium", afterDisable.get(0).modId());
        assertEquals(disabled, ModScanner.disable(disabled), "已禁用的文件原样返回");

        Path enabled = ModScanner.enable(disabled);
        assertEquals(jar, enabled);
        assertTrue(Files.exists(jar));
        assertFalse(Files.exists(disabled));
        assertEquals(Set.of("sodium"), ModScanner.enabledModIds(modsDir));
        assertEquals(jar, ModScanner.enable(jar), "已启用的文件原样返回");

        ModScanner.delete(jar);
        assertFalse(Files.exists(jar));
        assertTrue(ModScanner.scanCached(modsDir).isEmpty());
        assertTrue(ModScanner.enabledModIds(modsDir).isEmpty());
    }

    @Test
    void cacheDetectsNewlyAddedModFile() throws IOException {
        writeJar("one.jar", entries("fabric.mod.json", "{\"id\":\"one\",\"version\":\"1.0\"}"));
        assertEquals(Set.of("one"), ModScanner.enabledModIds(modsDir));

        writeJar("two.jar", entries("fabric.mod.json", "{\"id\":\"two\",\"version\":\"1.0\"}"));
        assertEquals(Set.of("one", "two"), ModScanner.enabledModIds(modsDir),
                "文件数变化后缓存应自动重扫");

        ModScanner.invalidateCache(modsDir);
        assertEquals(2, ModScanner.scanCached(modsDir).size());
    }

    @Test
    void missingFilesThrowIOException() {
        Path ghost = modsDir.resolve("ghost.jar");
        assertThrows(IOException.class, () -> ModScanner.disable(null));
        assertThrows(IOException.class, () -> ModScanner.disable(ghost));
        assertThrows(IOException.class, () -> ModScanner.enable(null));
        assertThrows(IOException.class, () -> ModScanner.enable(ghost));
        assertThrows(IOException.class, () -> ModScanner.delete(null));
        assertThrows(IOException.class, () -> ModScanner.delete(ghost));
    }

    @Test
    void modInfoDisplayNameFallsBackToFileNameWhenNameBlank() {
        ModScanner.ModInfo info = new ModScanner.ModInfo(modsDir.resolve("x.jar"), "x.jar",
                "x", "  ", "1.0", "Fabric", true, null);
        assertEquals("x.jar", info.displayName());
        ModScanner.ModInfo named = new ModScanner.ModInfo(modsDir.resolve("y.jar"), "y.jar",
                "y", "Y Mod", "1.0", "Fabric", true, null);
        assertEquals("Y Mod", named.displayName());
        assertNotNull(named.path());
    }
}
