package com.yjx.launcher;

import com.yjx.launcher.auth.AccountLocks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 配置目录首次迁移单元测试：通用复制只搬运非账号配置，账号文件及其临时 / 状态文件不参与；
 * 锁定位只创建目录并写下一次性标记，不会递归触发目录复制；之后 AppPaths.configDir() 仍能补完
 * 普通配置的首次迁移。所有目录都在临时 user.home 下。
 */
class AppPathsMigrationTest {

    @TempDir
    Path tempDir;

    private String previousHome;
    private Path home;

    @BeforeEach
    void setUp() throws IOException {
        previousHome = System.getProperty("user.home");
        home = tempDir.resolve("home");
        Files.createDirectories(home);
        System.setProperty("user.home", home.toString());
    }

    @AfterEach
    void tearDown() {
        if (previousHome == null) {
            System.clearProperty("user.home");
        } else {
            System.setProperty("user.home", previousHome);
        }
    }

    private Path newDir() {
        return home.resolve(".nullpointer");
    }

    private Path legacyDir() {
        return home.resolve(".ylauncher");
    }

    private static void write(Path file, String content) throws IOException {
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private void seedLegacyWithAccountFiles() throws IOException {
        write(legacyDir().resolve("config.json"), "{\"legacyConfig\":true}");
        write(legacyDir().resolve("nested").resolve("settings.txt"), "nested-settings");
        write(legacyDir().resolve("launcher.properties"), "offlineName=LegacyPlayer");
        write(legacyDir().resolve("account.json"), "{\"name\":\"LegacyDemo\",\"accessToken\":\"fake-legacy\"}");
        write(legacyDir().resolve("account.json123456.tmp"), "stale-account-temp");
        write(legacyDir().resolve("account.state.json"), "{\"version\":1,\"logoutRevision\":\"legacy\"}");
        write(legacyDir().resolve("account.state.json987.tmp"), "stale-state-temp");
    }

    private static final List<String> CASE_VARIANT_ACCOUNT_FILES = List.of(
            "Account.json",
            "ACCOUNT.STATE.JSON",
            "Account.Json123.TMP",
            "Account.State.Json456.tmp");

    private void seedCaseVariantsAndRegularConfig() throws IOException {
        write(legacyDir().resolve("Account.json"), "{\"name\":\"LegacyDemo\",\"accessToken\":\"fake-legacy-upper\"}");
        write(legacyDir().resolve("ACCOUNT.STATE.JSON"), "{\"version\":1,\"logoutRevision\":\"fake-upper-state\"}");
        write(legacyDir().resolve("Account.Json123.TMP"), "stale-upper-account-temp");
        write(legacyDir().resolve("Account.State.Json456.tmp"), "stale-upper-state-temp");
        write(legacyDir().resolve("LegacyConfig.JSON"), "{\"legacyConfigUpper\":true}");
        write(legacyDir().resolve("NestedUpper").resolve("Settings.TXT"), "nested-upper-settings");
        write(legacyDir().resolve("nested").resolve("Account.json"), "{\"name\":\"NestedOrdinary\"}");
        write(legacyDir().resolve("launcher.properties"), "offlineName=LegacyPlayer");
    }

    private void assertNoTopLevelAccountOwnedEntries() throws IOException {
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(newDir())) {
            for (Path entry : entries) {
                String lower = entry.getFileName().toString().toLowerCase(Locale.ROOT);
                boolean owned = "account.json".equals(lower)
                        || "account.state.json".equals(lower)
                        || lower.matches("account\\.json[0-9]+\\.tmp")
                        || lower.matches("account\\.state\\.json[0-9]+\\.tmp");
                assertFalse(owned, "通用配置复制不得复制大小写不同的账号/状态/临时文件：" + entry.getFileName());
            }
        }
        for (String variant : CASE_VARIANT_ACCOUNT_FILES) {
            assertFalse(Files.exists(newDir().resolve(variant)),
                    "按夹具原拼写也不得出现在新目录：" + variant);
        }
    }

    private void assertRegularConfigCopiedWithOriginalNames() throws IOException {
        assertEquals("{\"legacyConfigUpper\":true}", Files.readString(newDir().resolve("LegacyConfig.JSON"),
                StandardCharsets.UTF_8));
        assertEquals("nested-upper-settings", Files.readString(newDir().resolve("NestedUpper").resolve("Settings.TXT"),
                StandardCharsets.UTF_8));
        assertEquals("{\"name\":\"NestedOrdinary\"}", Files.readString(newDir().resolve("nested").resolve("Account.json"),
                StandardCharsets.UTF_8), "只跳过旧目录根部的账号文件，不扩大为子目录过滤");
        assertEquals("offlineName=LegacyPlayer", Files.readString(newDir().resolve("launcher.properties"),
                StandardCharsets.UTF_8));
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(newDir())) {
            List<String> names = new java.util.ArrayList<>();
            for (Path entry : entries) {
                names.add(entry.getFileName().toString());
            }
            assertTrue(names.contains("LegacyConfig.JSON"), "普通配置应保留原始文件名：" + names);
            assertTrue(names.contains("NestedUpper"), "普通子目录应保留原始目录名：" + names);
            assertTrue(names.contains("nested"));
        }
    }

    private void assertCaseVariantLegacyFilesUntouched() throws IOException {
        assertEquals("{\"name\":\"LegacyDemo\",\"accessToken\":\"fake-legacy-upper\"}",
                Files.readString(legacyDir().resolve("Account.json"), StandardCharsets.UTF_8));
        assertEquals("{\"version\":1,\"logoutRevision\":\"fake-upper-state\"}",
                Files.readString(legacyDir().resolve("ACCOUNT.STATE.JSON"), StandardCharsets.UTF_8));
        assertEquals("stale-upper-account-temp",
                Files.readString(legacyDir().resolve("Account.Json123.TMP"), StandardCharsets.UTF_8));
        assertEquals("stale-upper-state-temp",
                Files.readString(legacyDir().resolve("Account.State.Json456.tmp"), StandardCharsets.UTF_8));
        assertEquals("{\"legacyConfigUpper\":true}",
                Files.readString(legacyDir().resolve("LegacyConfig.JSON"), StandardCharsets.UTF_8));
        assertEquals("{\"name\":\"NestedOrdinary\"}",
                Files.readString(legacyDir().resolve("nested").resolve("Account.json"), StandardCharsets.UTF_8));
    }

    private void assertNoAccountFilesInNewDir() {
        assertFalse(Files.exists(newDir().resolve("account.json")), "通用配置复制不得复制旧账号文件");
        assertFalse(Files.exists(newDir().resolve("account.json123456.tmp")), "账号原子写临时文件不得被复制");
        assertFalse(Files.exists(newDir().resolve("account.state.json")), "旧账号状态文件不得被复制");
        assertFalse(Files.exists(newDir().resolve("account.state.json987.tmp")), "状态文件临时文件不得被复制");
    }

    private void assertLegacyUntouched() throws IOException {
        assertTrue(Files.isDirectory(legacyDir()), "旧目录不能因迁移被整体删除");
        assertEquals("{\"name\":\"LegacyDemo\",\"accessToken\":\"fake-legacy\"}",
                Files.readString(legacyDir().resolve("account.json"), StandardCharsets.UTF_8));
        assertEquals("{\"legacyConfig\":true}", Files.readString(legacyDir().resolve("config.json"), StandardCharsets.UTF_8));
        assertTrue(Files.isRegularFile(legacyDir().resolve("account.json123456.tmp")));
        assertTrue(Files.isRegularFile(legacyDir().resolve("account.state.json")));
    }

    @Test
    void configDirCopiesNonAccountConfigButSkipsAccountFiles() throws Exception {
        seedLegacyWithAccountFiles();

        Path dir = AppPaths.configDir();

        assertEquals(newDir(), dir);
        assertEquals("{\"legacyConfig\":true}", Files.readString(newDir().resolve("config.json"), StandardCharsets.UTF_8));
        assertEquals("nested-settings",
                Files.readString(newDir().resolve("nested").resolve("settings.txt"), StandardCharsets.UTF_8));
        assertEquals("offlineName=LegacyPlayer",
                Files.readString(newDir().resolve("launcher.properties"), StandardCharsets.UTF_8));
        assertNoAccountFilesInNewDir();
        assertLegacyUntouched();
        assertFalse(Files.exists(newDir().resolve(".legacy-config-pending")), "非账号配置复制完成后清除配置待迁移标记");
        assertTrue(Files.isRegularFile(newDir().resolve(".legacy-account-pending")),
                "旧账号待导入标记保留给账号存储判定");
    }

    @Test
    void stateDirForLocksDoesNotCopyLegacyConfigButConfigDirLaterMigratesOnce() throws Exception {
        seedLegacyWithAccountFiles();

        Path stateDir = AppPaths.stateDirForLocks();

        assertEquals(newDir(), stateDir);
        assertTrue(Files.isDirectory(newDir()));
        assertFalse(Files.exists(newDir().resolve("config.json")), "锁定位首次创建目录时不得复制旧配置");
        assertFalse(Files.exists(newDir().resolve("nested").resolve("settings.txt")));
        assertNoAccountFilesInNewDir();
        assertTrue(Files.isRegularFile(newDir().resolve(".legacy-config-pending")));
        assertTrue(Files.isRegularFile(newDir().resolve(".legacy-account-pending")));
        assertTrue(AppPaths.isLegacyAccountImportPending());
        assertLegacyUntouched();

        // 之后正常调用 configDir()：普通非账号配置仍会执行首次迁移
        AppPaths.configDir();
        assertEquals("{\"legacyConfig\":true}", Files.readString(newDir().resolve("config.json"), StandardCharsets.UTF_8));
        assertEquals("nested-settings",
                Files.readString(newDir().resolve("nested").resolve("settings.txt"), StandardCharsets.UTF_8));
        assertNoAccountFilesInNewDir();
        assertFalse(Files.exists(newDir().resolve(".legacy-config-pending")));
        assertTrue(Files.isRegularFile(newDir().resolve(".legacy-account-pending")));
        assertLegacyUntouched();

        // 用户在新目录里改过配置后，再次调用 configDir() 不得用旧目录内容覆盖
        write(newDir().resolve("config.json"), "{\"userEdited\":true}");
        AppPaths.configDir();
        assertEquals("{\"userEdited\":true}", Files.readString(newDir().resolve("config.json"), StandardCharsets.UTF_8),
                "一次性复制完成后不得再用旧配置覆盖新配置");
    }

    @Test
    void acquireStateLockDoesNotTriggerConfigMigration() throws Exception {
        seedLegacyWithAccountFiles();

        try (AccountLocks.Lease ignored = AccountLocks.acquireState()) {
            assertTrue(Files.isDirectory(newDir()));
            assertFalse(Files.exists(newDir().resolve("config.json")), "拿状态锁不得在锁外复制旧配置");
            assertNoAccountFilesInNewDir();
            assertTrue(Files.isRegularFile(newDir().resolve(".legacy-config-pending")));
            assertTrue(Files.isRegularFile(newDir().resolve(".legacy-account-pending")));
            assertLegacyUntouched();
        }

        AppPaths.configDir();
        assertEquals("{\"legacyConfig\":true}", Files.readString(newDir().resolve("config.json"), StandardCharsets.UTF_8));
        assertNoAccountFilesInNewDir();
        assertLegacyUntouched();
    }

    @Test
    void existingNewDirectoryIsNeverOverwrittenOrMarked() throws Exception {
        write(newDir().resolve("config.json"), "{\"newConfig\":true}");
        write(legacyDir().resolve("config.json"), "{\"oldConfig\":true}");
        write(legacyDir().resolve("account.json"), "{\"name\":\"LegacyDemo\"}");

        AppPaths.configDir();
        AppPaths.configDir();
        AppPaths.stateDirForLocks();

        assertEquals("{\"newConfig\":true}", Files.readString(newDir().resolve("config.json"), StandardCharsets.UTF_8),
                "已存在的新目录不得被旧配置覆盖");
        assertFalse(Files.exists(newDir().resolve("account.json")));
        assertFalse(Files.exists(newDir().resolve(".legacy-config-pending")), "已存在的目录不得补写迁移标记");
        assertFalse(Files.exists(newDir().resolve(".legacy-account-pending")), "已存在的目录不得补写导入标记");
        assertFalse(AppPaths.isLegacyAccountImportPending());
        assertTrue(Files.isRegularFile(legacyDir().resolve("account.json")), "旧目录保留");
        assertTrue(Files.isRegularFile(legacyDir().resolve("config.json")));
    }

    @Test
    void configDirWithoutLegacyCreatesDirectoryWithoutMarkers() throws Exception {
        Path dir = AppPaths.configDir();
        assertEquals(newDir(), dir);
        assertTrue(Files.isDirectory(dir));
        assertFalse(Files.exists(dir.resolve(".legacy-config-pending")));
        assertFalse(Files.exists(dir.resolve(".legacy-account-pending")));
        assertFalse(AppPaths.isLegacyAccountImportPending());

        Path lock = AppPaths.stateDirForLocks();
        assertEquals(dir, lock);
        assertFalse(Files.exists(dir.resolve(".legacy-account-pending")));
    }

    @Test
    void legacyPlaintextWarningStillDoesNotCreateNewDirectory() throws Exception {
        write(legacyDir().resolve("account.json"), "{\"name\":\"LegacyDemo\",\"accessToken\":\"fake-legacy\"}");
        byte[] before = Files.readAllBytes(legacyDir().resolve("account.json"));

        String warning = com.yjx.launcher.auth.AccountStore.legacyPlaintextWarning();

        assertTrue(warning != null && warning.contains("旧版账号目录"), String.valueOf(warning));
        assertFalse(Files.exists(newDir()), "只检查旧副本告警不得创建 .nullpointer 或触发迁移");
        assertArrayEquals(before, Files.readAllBytes(legacyDir().resolve("account.json")));
    }

    @Test
    void configDirSkipsMixedCaseAccountStateAndTempFilesButCopiesRegularConfig() throws Exception {
        seedCaseVariantsAndRegularConfig();

        Path dir = AppPaths.configDir();

        assertEquals(newDir(), dir);
        assertNoTopLevelAccountOwnedEntries();
        assertRegularConfigCopiedWithOriginalNames();
        assertCaseVariantLegacyFilesUntouched();
        assertTrue(Files.isRegularFile(legacyDir().resolve("Account.json")), "旧目录文件必须保留");
        assertFalse(Files.exists(newDir().resolve(".legacy-config-pending")));
        assertTrue(Files.isRegularFile(newDir().resolve(".legacy-account-pending")));
    }

    @Test
    void stateDirForLocksThenConfigDirSkipsMixedCaseAccountFilesOnFirstRun() throws Exception {
        seedCaseVariantsAndRegularConfig();

        assertEquals(newDir(), AppPaths.stateDirForLocks());
        assertNoTopLevelAccountOwnedEntries();
        assertFalse(Files.exists(newDir().resolve("LegacyConfig.JSON")), "锁定位首次创建目录时不得复制普通配置");

        AppPaths.configDir();

        assertNoTopLevelAccountOwnedEntries();
        assertRegularConfigCopiedWithOriginalNames();
        assertCaseVariantLegacyFilesUntouched();
        assertFalse(Files.exists(newDir().resolve(".legacy-config-pending")));
        assertTrue(Files.isRegularFile(newDir().resolve(".legacy-account-pending")));
    }
}
