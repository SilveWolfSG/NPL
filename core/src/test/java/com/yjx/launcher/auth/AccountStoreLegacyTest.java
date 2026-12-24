package com.yjx.launcher.auth;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.DosFileAttributeView;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccountStoreLegacyTest {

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
        AccountStore.resetCipherForTests();
    }

    @AfterEach
    void tearDown() {
        AccountStore.resetCipherForTests();
        if (previousHome == null) {
            System.clearProperty("user.home");
        } else {
            System.setProperty("user.home", previousHome);
        }
    }

    private Path store() {
        return AuthTestSupport.newStorePath(home);
    }

    private Path legacyCopy() {
        return AuthTestSupport.legacyStorePath(home);
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    // ===== 3) 明文账号成功迁移 =====

    @Test
    void plaintextAccountMigratesToEncryptedAndRemovesCopiedLegacyFile() throws Exception {
        // 只放旧目录文件；第一次读账号时 AppPaths 会把整个旧目录复制到新目录
        String plaintext = AuthTestSupport.legacyJson(AuthTestSupport.microsoftAccount());
        assertTrue(plaintext.contains(AuthTestSupport.ACCESS));
        AuthTestSupport.write(legacyCopy(), plaintext);

        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AccountStore.LoadResult first = AccountStore.load();

        assertEquals(AccountStore.LoadStatus.OK, first.status());
        assertNull(first.message(), "副本清理成功时不应有告警");
        assertEquals(AuthTestSupport.microsoftAccount(), first.account());
        assertEquals(1, cipher.protectCalls);
        assertEquals(0, cipher.unprotectCalls);

        String onDisk = AuthTestSupport.text(store());
        assertFalse(onDisk.contains(AuthTestSupport.ACCESS));
        assertFalse(onDisk.contains(AuthTestSupport.REFRESH));
        assertTrue(onDisk.contains("\"version\": 2"));
        assertTrue(onDisk.contains("\"protection\": \"dpapi\""));
        assertTrue(onDisk.contains("\"sealed\""));
        assertFalse(Files.exists(legacyCopy()), "旧目录里完全一致的明文副本应在迁移成功后删除");

        // 第二次读取走 v2：不再迁移、不再写盘、不再触发旧目录清理
        byte[] afterFirst = AuthTestSupport.bytes(store());
        AccountStore.LoadResult second = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, second.status());
        assertNull(second.message());
        assertEquals(AuthTestSupport.microsoftAccount(), second.account());
        assertEquals(1, cipher.protectCalls, "第二次读取不应重复加密写入");
        assertEquals(1, cipher.unprotectCalls);
        assertArrayEquals(afterFirst, AuthTestSupport.bytes(store()));
        assertFalse(Files.exists(legacyCopy()));
    }

    @Test
    void migrationDeletesIdenticalLegacyCopyWhenBothDirectoriesExist() throws Exception {
        Path file = store();
        String plaintext = AuthTestSupport.legacyJson(AuthTestSupport.microsoftAccount());
        AuthTestSupport.write(file, plaintext);
        AuthTestSupport.write(legacyCopy(), plaintext);

        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AccountStore.LoadResult result = AccountStore.load();

        assertEquals(AccountStore.LoadStatus.OK, result.status());
        assertNull(result.message());
        assertEquals(AuthTestSupport.microsoftAccount(), result.account());
        assertFalse(Files.exists(legacyCopy()));
        String onDisk = AuthTestSupport.text(file);
        assertFalse(onDisk.contains(AuthTestSupport.ACCESS));
        assertTrue(onDisk.contains("\"version\": 2"));
        assertEquals(1, cipher.protectCalls);
    }

    // ===== 4) / 11) 迁移失败：原文件不变、账号可用、重复读取仍按旧明文并告警 =====

    @Test
    void migrationFailureKeepsOriginalBytesAndReturnsWarningEveryTime() throws Exception {
        assertMigrationFailure(AccountStoreException.Reason.SECURE_STORAGE_UNAVAILABLE,
                "安全存储不可用：仅 Windows 支持 DPAPI 加密，账号凭据未保存（不会以明文保存）", "安全存储不可用");
    }

    @Test
    void migrationFailureWithEncryptErrorKeepsOriginalBytesAndReturnsWarningEveryTime() throws Exception {
        assertMigrationFailure(AccountStoreException.Reason.ENCRYPT_FAILED, "模拟加密失败", "模拟加密失败");
    }

    private void assertMigrationFailure(AccountStoreException.Reason reason, String failureMessage,
                                        String expectedWarningFragment) throws Exception {
        Path file = store();
        String plaintext = AuthTestSupport.legacyJson(AuthTestSupport.microsoftAccount());
        AuthTestSupport.write(file, plaintext);
        AuthTestSupport.write(legacyCopy(), plaintext);
        byte[] before = AuthTestSupport.bytes(file);
        byte[] legacyBefore = AuthTestSupport.bytes(legacyCopy());

        FakeCipher failing = new FakeCipher();
        failing.protectFailure = new AccountStoreException(reason, failureMessage);
        AccountStore.useCipherForTests(failing);

        for (int i = 1; i <= 2; i++) {
            AccountStore.LoadResult result = AccountStore.load();
            assertEquals(AccountStore.LoadStatus.LEGACY_UNPROTECTED, result.status(), "第 " + i + " 次读取");
            assertTrue(result.hasAccount());
            assertEquals(AuthTestSupport.microsoftAccount(), result.account());
            assertNotNull(result.message());
            assertTrue(result.message().contains("未能迁移"), result.message());
            assertTrue(result.message().contains(expectedWarningFragment), result.message());
            assertFalse(result.message().contains(AuthTestSupport.ACCESS), "告警不得包含令牌");
            assertFalse(result.message().contains(AuthTestSupport.REFRESH), "告警不得包含令牌");
            assertArrayEquals(before, AuthTestSupport.bytes(file), "迁移失败时原明文文件一个字节都不能变");
            assertArrayEquals(legacyBefore, AuthTestSupport.bytes(legacyCopy()), "迁移失败时不应删除旧目录副本");
            assertEquals(i, failing.protectCalls, "每次读取都应重新尝试迁移");
            assertEquals(0, failing.unprotectCalls);
        }

        // 安全存储恢复后再次读取即可完成迁移，并清掉旧目录里完全一致的副本
        FakeCipher good = new FakeCipher();
        AccountStore.useCipherForTests(good);
        AccountStore.LoadResult recovered = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, recovered.status());
        assertNull(recovered.message());
        assertEquals(AuthTestSupport.microsoftAccount(), recovered.account());
        assertEquals(1, good.protectCalls);
        assertFalse(Files.exists(legacyCopy()));
        String onDisk = AuthTestSupport.text(file);
        assertFalse(onDisk.contains(AuthTestSupport.ACCESS));
        assertFalse(onDisk.contains(AuthTestSupport.REFRESH));
        assertTrue(onDisk.contains("\"version\": 2"));
    }

    @Test
    void migrationWriteFailureKeepsPlaintextIntactAndReportsWriteFailed() throws Exception {
        if (!isWindows()) {
            Assumptions.assumeTrue(false, "用 Windows 只读属性可靠模拟原子替换失败，仅在 Windows 上运行");
        }
        Path file = store();
        String plaintext = AuthTestSupport.legacyJson(AuthTestSupport.microsoftAccount());
        AuthTestSupport.write(file, plaintext);
        AuthTestSupport.write(legacyCopy(), plaintext);
        byte[] before = AuthTestSupport.bytes(file);
        byte[] legacyBefore = AuthTestSupport.bytes(legacyCopy());

        DosFileAttributeView view = Files.getFileAttributeView(file, DosFileAttributeView.class);
        assertNotNull(view);
        view.setReadOnly(true);
        try {
            FakeCipher cipher = new FakeCipher();
            AccountStore.useCipherForTests(cipher);
            AccountStore.LoadResult result = AccountStore.load();

            assertEquals(AccountStore.LoadStatus.LEGACY_UNPROTECTED, result.status(),
                    "原子写失败时应返回 LEGACY_UNPROTECTED，实际=" + result.status() + " / " + result.message());
            assertEquals(AuthTestSupport.microsoftAccount(), result.account(), "迁移写失败时账号仍应可用");
            assertNotNull(result.message());
            assertTrue(result.message().contains("未能迁移"), result.message());
            assertTrue(result.message().contains("写入账号文件失败"), result.message());
            assertFalse(result.message().contains(AuthTestSupport.ACCESS), "告警不得包含令牌");
            assertFalse(result.message().contains(AuthTestSupport.REFRESH), "告警不得包含令牌");
            assertArrayEquals(before, AuthTestSupport.bytes(file), "写盘失败时原明文文件一个字节都不能变");
            assertArrayEquals(legacyBefore, AuthTestSupport.bytes(legacyCopy()), "写盘失败时不应删除旧目录副本");
            assertEquals(1, cipher.protectCalls);
            assertEquals(0, cipher.unprotectCalls);
            try (java.util.stream.Stream<Path> files = Files.list(file.getParent())) {
                assertEquals(List.of(file), files.toList(), "原子写失败后不应残留临时文件");
            }
        } finally {
            view.setReadOnly(false);
        }

        // 文件恢复可写后再次读取即可完成迁移
        FakeCipher good = new FakeCipher();
        AccountStore.useCipherForTests(good);
        AccountStore.LoadResult retried = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, retried.status());
        assertNull(retried.message());
        assertEquals(AuthTestSupport.microsoftAccount(), retried.account());
        assertEquals(1, good.protectCalls);
        assertFalse(Files.exists(legacyCopy()));
        String onDisk = AuthTestSupport.text(file);
        assertFalse(onDisk.contains(AuthTestSupport.ACCESS));
        assertTrue(onDisk.contains("\"version\": 2"));
    }

    // ===== 12) 旧目录副本内容不同不删除并告警；清理失败告警 =====

    @Test
    void differentLegacyContentIsNotDeletedAndWarnsUser() throws Exception {
        Path file = store();
        String currentPlaintext = AuthTestSupport.legacyJson(AuthTestSupport.microsoftAccount());
        AuthTestSupport.write(file, currentPlaintext);

        AccountStore.StoredAccount older = new AccountStore.StoredAccount("microsoft", "OlderPlayer",
                "11111111-1111-1111-1111-111111111111", "older-fake-access", "older-fake-refresh",
                "999", 1600000000000L);
        String olderPlaintext = AuthTestSupport.legacyJson(older);
        AuthTestSupport.write(legacyCopy(), olderPlaintext);
        byte[] olderBytes = AuthTestSupport.bytes(legacyCopy());

        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AccountStore.LoadResult result = AccountStore.load();

        assertEquals(AccountStore.LoadStatus.OK, result.status(), "主状态仍应是迁移成功");
        assertNotNull(result.message(), "旧目录存在不同内容的旧账号文件时必须告警");
        assertTrue(result.message().contains("内容不同"), result.message());
        assertTrue(result.message().contains("未自动删除"), result.message());
        assertTrue(result.message().contains(legacyCopy().toString()), result.message());
        assertFalse(result.message().contains("older-fake-access"), "告警不得包含旧凭据");
        assertFalse(result.message().contains("older-fake-refresh"), "告警不得包含旧凭据");
        assertFalse(result.message().contains(AuthTestSupport.ACCESS));
        assertEquals(AuthTestSupport.microsoftAccount(), result.account());
        assertTrue(Files.isRegularFile(legacyCopy()), "内容不同的旧账号文件绝不能被自动删除");
        assertArrayEquals(olderBytes, AuthTestSupport.bytes(legacyCopy()));

        String onDisk = AuthTestSupport.text(file);
        assertFalse(onDisk.contains(AuthTestSupport.ACCESS));
        assertTrue(onDisk.contains("\"version\": 2"));
        assertEquals(1, cipher.protectCalls);

        // 第二次读取 v2：不重复迁移，也不再次触发旧目录清理
        AccountStore.LoadResult second = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, second.status());
        assertNull(second.message());
        assertEquals(1, cipher.protectCalls);
        assertArrayEquals(olderBytes, AuthTestSupport.bytes(legacyCopy()));
    }

    @Test
    void identicalLegacyCopyDeletionFailureWarnsButKeepsMigrationOk() throws Exception {
        if (!isWindows()) {
            Assumptions.assumeTrue(false, "用 Windows 只读属性可靠模拟旧副本删除失败，仅在 Windows 上运行");
        }
        Path file = store();
        String plaintext = AuthTestSupport.legacyJson(AuthTestSupport.microsoftAccount());
        AuthTestSupport.write(file, plaintext);
        Path legacy = legacyCopy();
        AuthTestSupport.write(legacy, plaintext);
        byte[] legacyBytes = AuthTestSupport.bytes(legacy);

        DosFileAttributeView view = Files.getFileAttributeView(legacy, DosFileAttributeView.class);
        assertNotNull(view);
        view.setReadOnly(true);
        try {
            FakeCipher cipher = new FakeCipher();
            AccountStore.useCipherForTests(cipher);
            AccountStore.LoadResult result = AccountStore.load();

            assertEquals(AccountStore.LoadStatus.OK, result.status(), "旧副本清不掉不应让迁移状态变成失败");
            assertNotNull(result.message(), "旧副本删除失败必须给出告警");
            assertTrue(result.message().contains(legacy.toString()), result.message());
            assertTrue(result.message().contains("明文"), result.message());
            assertTrue(result.message().contains("手动删除"), result.message());
            assertFalse(result.message().contains(AuthTestSupport.ACCESS), "告警不得包含令牌");
            assertFalse(result.message().contains(AuthTestSupport.REFRESH), "告警不得包含令牌");
            assertEquals(AuthTestSupport.microsoftAccount(), result.account());
            assertTrue(Files.isRegularFile(legacy), "删除失败后旧副本应仍在");
            assertArrayEquals(legacyBytes, AuthTestSupport.bytes(legacy));
            String onDisk = AuthTestSupport.text(file);
            assertFalse(onDisk.contains(AuthTestSupport.ACCESS));
            assertFalse(onDisk.contains(AuthTestSupport.REFRESH));
            assertTrue(onDisk.contains("\"version\": 2"));
            assertEquals(1, cipher.protectCalls);

            // 第二次读取已经是 v2：不重复迁移、不再触发旧目录清理
            AccountStore.LoadResult second = AccountStore.load();
            assertEquals(AccountStore.LoadStatus.OK, second.status());
            assertNull(second.message(), "第二次读取 v2 不应再触发旧目录清理提示");
            assertEquals(1, cipher.protectCalls);
            assertEquals(1, cipher.unprotectCalls);
            assertArrayEquals(legacyBytes, AuthTestSupport.bytes(legacy));
        } finally {
            view.setReadOnly(false);
            Files.deleteIfExists(legacy);
        }
    }

    @Test
    void migrationWithoutLegacyCopyGivesNoWarning() throws Exception {
        Path file = store();
        AuthTestSupport.write(file, AuthTestSupport.legacyJson(AuthTestSupport.microsoftAccount()));
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);

        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, result.status());
        assertNull(result.message());
        assertFalse(Files.exists(legacyCopy()));
        assertEquals(1, cipher.protectCalls);
    }

    // ===== 旧明文内容校验 =====

    @Test
    void legacyMicrosoftAccountWithoutAnyTokenIsRejectedWithoutTouchingFile() throws Exception {
        List<JsonObject> invalid = List.of(
                legacyWithout("accessToken", "refreshToken"),
                legacyWithTokens("", "   "),
                legacyWithTokens(null, ""),
                legacyWithTokens(null, null),
                legacyWithTokens("   ", "\t"),
                legacyWithTokens(new JsonPrimitive(123), new JsonPrimitive("fake-refresh-token-for-unit-test")),
                legacyWithTokens(new JsonPrimitive("fake-access-token-for-unit-test"), new JsonPrimitive(true)),
                legacyWithTokens(new JsonObject(), null),
                legacyWithTokens(null, new JsonArray()));
        for (JsonObject obj : invalid) {
            assertLegacyRejected(obj);
        }
    }

    @Test
    void legacyTypeDefaultsToMicrosoftAndThenRequiresTokens() throws Exception {
        JsonObject obj = AuthTestSupport.legacyObject(AuthTestSupport.microsoftAccount());
        obj.remove("type");
        obj.addProperty("accessToken", "");
        obj.addProperty("refreshToken", " ");
        assertLegacyRejected(obj);

        JsonObject blankType = AuthTestSupport.legacyObject(AuthTestSupport.microsoftAccount());
        blankType.addProperty("type", "   ");
        blankType.remove("accessToken");
        blankType.remove("refreshToken");
        assertLegacyRejected(blankType);
    }

    @Test
    void legacyNameUuidAndFieldTypesAreValidated() throws Exception {
        for (String key : List.of("name", "uuid")) {
            JsonObject missing = AuthTestSupport.legacyObject(AuthTestSupport.microsoftAccount());
            missing.remove(key);
            assertLegacyRejected(missing);

            for (String blank : List.of("", "   ")) {
                JsonObject obj = AuthTestSupport.legacyObject(AuthTestSupport.microsoftAccount());
                obj.addProperty(key, blank);
                assertLegacyRejected(obj);
            }
            for (com.google.gson.JsonElement bad : List.of(
                    new JsonPrimitive(1), new JsonPrimitive(true), JsonNull.INSTANCE,
                    new JsonObject(), new JsonArray())) {
                JsonObject obj = AuthTestSupport.legacyObject(AuthTestSupport.microsoftAccount());
                obj.add(key, bad);
                assertLegacyRejected(obj);
            }
        }

        for (String key : List.of("type", "xuid")) {
            for (com.google.gson.JsonElement bad : List.of(
                    new JsonPrimitive(1), new JsonPrimitive(true), JsonNull.INSTANCE,
                    new JsonObject(), new JsonArray())) {
                JsonObject obj = AuthTestSupport.legacyObject(AuthTestSupport.microsoftAccount());
                obj.add(key, bad);
                assertLegacyRejected(obj);
            }
        }

        for (com.google.gson.JsonElement bad : List.of(
                new JsonPrimitive(-1),
                new JsonPrimitive(1.5),
                new JsonPrimitive("1700000000000"),
                new JsonPrimitive(true),
                JsonNull.INSTANCE,
                new JsonObject(),
                new JsonArray())) {
            JsonObject obj = AuthTestSupport.legacyObject(AuthTestSupport.microsoftAccount());
            obj.add("acquiredAtMillis", bad);
            assertLegacyRejected(obj);
        }
    }

    @Test
    void legacyMicrosoftAccountWithOneTokenOrMissingTimestampMigrates() throws Exception {
        JsonObject obj = AuthTestSupport.legacyObject(AuthTestSupport.microsoftAccount());
        obj.addProperty("accessToken", "legacy-access-only");
        obj.remove("refreshToken");
        obj.remove("acquiredAtMillis");
        AuthTestSupport.write(store(), AuthTestSupport.GSON.toJson(obj));

        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AccountStore.LoadResult result = AccountStore.load();

        assertEquals(AccountStore.LoadStatus.OK, result.status(), "只保留 access token 的旧账号应可迁移");
        assertNull(result.message());
        assertEquals("legacy-access-only", result.account().accessToken());
        assertNull(result.account().refreshToken());
        assertEquals(0L, result.account().acquiredAtMillis());

        AccountStore.LoadResult again = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, again.status());
        assertEquals(result.account(), again.account());
        String onDisk = AuthTestSupport.text(store());
        assertFalse(onDisk.contains("legacy-access-only"));
        assertTrue(onDisk.contains("\"version\": 2"));
    }

    @Test
    void legacyNonMicrosoftAccountsWithoutTokensMigrateAndLoad() throws Exception {
        for (String type : List.of("offline", "legacy")) {
            Path file = store();
            if (Files.exists(file)) {
                Files.delete(file);
            }
            Path legacyDirCopy = legacyCopy();
            if (Files.exists(legacyDirCopy)) {
                Files.delete(legacyDirCopy);
            }
            AccountStore.StoredAccount offline = AuthTestSupport.account(type, null, null);
            AuthTestSupport.write(file, AuthTestSupport.legacyJson(offline));

            FakeCipher cipher = new FakeCipher();
            AccountStore.useCipherForTests(cipher);
            AccountStore.LoadResult result = AccountStore.load();

            assertEquals(AccountStore.LoadStatus.OK, result.status(), "类型 " + type + " 不应被令牌校验误伤");
            assertNull(result.message());
            assertEquals(offline, result.account());
            String onDisk = AuthTestSupport.text(file);
            assertFalse(onDisk.contains(AuthTestSupport.ACCESS));
            assertTrue(onDisk.contains("\"version\": 2"));

            AccountStore.LoadResult again = AccountStore.load();
            assertEquals(AccountStore.LoadStatus.OK, again.status());
            assertEquals(offline, again.account());
            assertEquals(1, cipher.protectCalls);
        }
    }

    // ===== 辅助方法 =====

    private JsonObject legacyWithTokens(Object access, Object refresh) {
        JsonObject obj = AuthTestSupport.legacyObject(AuthTestSupport.microsoftAccount());
        put(obj, "accessToken", access);
        put(obj, "refreshToken", refresh);
        return obj;
    }

    private JsonObject legacyWithout(String... keys) {
        JsonObject obj = AuthTestSupport.legacyObject(AuthTestSupport.microsoftAccount());
        for (String key : keys) {
            obj.remove(key);
        }
        return obj;
    }

    private static void put(JsonObject obj, String key, Object value) {
        if (value == null) {
            obj.add(key, JsonNull.INSTANCE);
        } else if (value instanceof com.google.gson.JsonElement el) {
            obj.add(key, el);
        } else {
            obj.addProperty(key, String.valueOf(value));
        }
    }

    private void assertLegacyRejected(JsonObject obj) throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        byte[] original = AuthTestSupport.GSON.toJson(obj).getBytes(StandardCharsets.UTF_8);
        AuthTestSupport.write(store(), original);

        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.CORRUPT, result.status(), "旧明文校验失败应返回 CORRUPT：" + obj);
        assertNull(result.account(), "非法旧明文不应返回账号");
        assertNotNull(result.message());
        assertFalse(result.message().isBlank());
        assertFalse(result.message().contains(AuthTestSupport.ACCESS));
        assertFalse(result.message().contains(AuthTestSupport.REFRESH));
        assertArrayEquals(original, AuthTestSupport.bytes(store()), "旧明文校验失败不得改写原文件");
        assertEquals(0, cipher.protectCalls, "非法旧明文不得被迁移写入");
        assertEquals(0, cipher.unprotectCalls);
    }
}
