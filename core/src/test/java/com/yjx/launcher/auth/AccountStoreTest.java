package com.yjx.launcher.auth;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccountStoreTest {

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

    // ===== 1) 正常保存 / 读取 =====

    @Test
    void saveAndLoadRoundTripWithFakeCipher() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AccountStore.StoredAccount expected = AuthTestSupport.microsoftAccount();

        AccountStore.save(expected);

        assertTrue(Files.isRegularFile(store()));
        String onDisk = AuthTestSupport.text(store());
        assertFalse(onDisk.contains(AuthTestSupport.ACCESS));
        assertFalse(onDisk.contains(AuthTestSupport.REFRESH));
        JsonObject obj = JsonParser.parseString(onDisk).getAsJsonObject();
        assertEquals(2, obj.get("version").getAsInt());
        assertEquals("dpapi", obj.get("protection").getAsString());
        assertTrue(obj.has("sealed"));
        assertFalse(obj.get("sealed").getAsString().isBlank());
        assertEquals(1, cipher.protectCalls);

        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, result.status());
        assertTrue(result.ok());
        assertTrue(result.hasAccount());
        assertNull(result.message());
        assertEquals(expected, result.account());
        assertEquals(1, cipher.unprotectCalls);
        assertTrue(AccountStore.storePath().toAbsolutePath().startsWith(home.toAbsolutePath()));

        try (Stream<Path> files = Files.list(store().getParent())) {
            List<Path> list = files.toList();
            assertEquals(List.of(store()), list, "写入成功后不应残留临时文件");
        }
    }

    @Test
    void savedTokensCanContainNullRefreshToken() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AccountStore.save(AuthTestSupport.account("microsoft", AuthTestSupport.ACCESS, null));

        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, result.status());
        assertEquals(AuthTestSupport.ACCESS, result.account().accessToken());
        assertNull(result.account().refreshToken());
    }

    // ===== 13) 明文缓冲清理 =====

    @Test
    void plaintextBuffersAreWipedAfterSaveAndLoad() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);

        AccountStore.save(AuthTestSupport.microsoftAccount());
        byte[] protectInput = cipher.lastProtectInputRef;
        assertNotNull(protectInput);
        assertTrue(protectInput.length > 0);
        assertTrue(AuthTestSupport.allZero(protectInput), "传给加密实现的明文缓冲应在保存返回后清零");

        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, result.status());
        assertNotNull(result.account());
        byte[] decrypted = cipher.lastUnprotectOutputRef;
        assertNotNull(decrypted);
        assertTrue(decrypted.length > 0);
        assertTrue(AuthTestSupport.allZero(decrypted), "解密返回的明文缓冲应在读取返回后清零");
        assertTrue(AuthTestSupport.allZero(cipher.lastUnprotectInputRef), "密文缓冲应在读取返回后清零");
        assertEquals(AuthTestSupport.ACCESS, result.account().accessToken());
        assertEquals(AuthTestSupport.REFRESH, result.account().refreshToken());
        assertEquals(AuthTestSupport.NAME, result.account().name());
        assertEquals(AuthTestSupport.UUID, result.account().uuid());
        assertEquals(AuthTestSupport.XUID, result.account().xuid());
        assertEquals(AuthTestSupport.ACQUIRED_AT, result.account().acquiredAtMillis());
    }

    @Test
    void plaintextBufferIsWipedWhenEncryptFails() {
        FakeCipher cipher = new FakeCipher();
        cipher.protectFailure = new AccountStoreException(AccountStoreException.Reason.ENCRYPT_FAILED,
                "模拟加密失败（不会以明文保存）");
        AccountStore.useCipherForTests(cipher);

        AccountStoreException ex = assertThrows(AccountStoreException.class,
                () -> AccountStore.save(AuthTestSupport.microsoftAccount()));
        assertEquals(AccountStoreException.Reason.ENCRYPT_FAILED, ex.reason());
        assertNotNull(cipher.lastProtectInputRef);
        assertTrue(AuthTestSupport.allZero(cipher.lastProtectInputRef), "加密失败后明文缓冲也必须清零");
        assertFalse(Files.exists(store()));
    }

    @Test
    void decryptedBufferIsWipedEvenWhenContentIsInvalid() throws Exception {
        byte[][] returned = new byte[1][];
        AccountCipher garbageCipher = new AccountCipher() {
            @Override
            public byte[] protect(byte[] plain) {
                return plain.clone();
            }

            @Override
            public byte[] unprotect(byte[] blob) {
                byte[] out = "definitely-not-json".getBytes(StandardCharsets.UTF_8);
                returned[0] = out;
                return out;
            }
        };
        AccountStore.useCipherForTests(garbageCipher);
        AuthTestSupport.write(store(), AuthTestSupport.GSON.toJson(AuthTestSupport.v2Object("QUJD")));

        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.DECRYPT_FAILED, result.status());
        assertNull(result.account());
        assertNotNull(returned[0]);
        assertTrue(AuthTestSupport.allZero(returned[0]), "解密内容解析失败时明文缓冲同样要清零");
    }

    // ===== 5) 安全存储不可用 / 加密失败时禁止写明文 =====

    @Test
    void saveRefusesToWritePlaintextWhenSecureStorageUnavailable() throws Exception {
        FakeCipher unavailable = new FakeCipher();
        unavailable.protectFailure = new AccountStoreException(AccountStoreException.Reason.SECURE_STORAGE_UNAVAILABLE,
                "安全存储不可用：仅 Windows 支持 DPAPI 加密，账号凭据未保存（不会以明文保存）");
        AccountStore.useCipherForTests(unavailable);

        AccountStoreException ex = assertThrows(AccountStoreException.class,
                () -> AccountStore.save(AuthTestSupport.microsoftAccount()));
        assertEquals(AccountStoreException.Reason.SECURE_STORAGE_UNAVAILABLE, ex.reason());
        assertFalse(ex.getMessage().contains(AuthTestSupport.ACCESS));
        assertFalse(Files.exists(store()));
        assertFalse(Files.exists(store().getParent()), "加密失败时不应创建任何账号存储文件");
        assertNoPlaintextTokensAnywhere();

        // 已有加密账号时保存失败也不能改写原文件
        FakeCipher good = new FakeCipher();
        AccountStore.useCipherForTests(good);
        AccountStore.save(AuthTestSupport.microsoftAccount());
        byte[] before = AuthTestSupport.bytes(store());

        AccountStore.useCipherForTests(unavailable);
        AccountStoreException again = assertThrows(AccountStoreException.class,
                () -> AccountStore.save(AuthTestSupport.account("microsoft", "another-access", "another-refresh")));
        assertEquals(AccountStoreException.Reason.SECURE_STORAGE_UNAVAILABLE, again.reason());
        assertArrayEquals(before, AuthTestSupport.bytes(store()));
        assertNoPlaintextTokensAnywhere();
    }

    @Test
    void saveReportsEncryptFailedAndKeepsExistingFile() throws Exception {
        FakeCipher good = new FakeCipher();
        AccountStore.useCipherForTests(good);
        AccountStore.save(AuthTestSupport.microsoftAccount());
        byte[] before = AuthTestSupport.bytes(store());

        FakeCipher failing = new FakeCipher();
        failing.protectFailure = new AccountStoreException(AccountStoreException.Reason.ENCRYPT_FAILED,
                "模拟加密失败");
        AccountStore.useCipherForTests(failing);
        AccountStoreException ex = assertThrows(AccountStoreException.class,
                () -> AccountStore.save(AuthTestSupport.microsoftAccount()));
        assertEquals(AccountStoreException.Reason.ENCRYPT_FAILED, ex.reason());
        assertArrayEquals(before, AuthTestSupport.bytes(store()));
        assertNoPlaintextTokensAnywhere();
    }

    @Test
    void saveReportsWriteFailedWhenTargetIsADirectory() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        Path target = store();
        Files.createDirectories(target);
        Path occupant = target.resolve("occupied.txt");
        Files.writeString(occupant, "occupied", StandardCharsets.UTF_8);

        AccountStoreException ex = assertThrows(AccountStoreException.class,
                () -> AccountStore.save(AuthTestSupport.microsoftAccount()));
        assertEquals(AccountStoreException.Reason.WRITE_FAILED, ex.reason());
        assertNotNull(ex.getCause());
        assertTrue(ex.getCause() instanceof IOException);
        assertTrue(Files.isDirectory(target));
        assertEquals("occupied", Files.readString(occupant, StandardCharsets.UTF_8));
        assertNoPlaintextTokensAnywhere();
        try (Stream<Path> files = Files.list(store().getParent())) {
            assertEquals(List.of(target), files.toList(), "写入失败后不应残留临时文件");
        }
    }

    // ===== 保存前的账号校验 =====

    @Test
    void saveRejectsInvalidAccountsWithoutTouchingDisk() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        List<AccountStore.StoredAccount> invalid = new ArrayList<>();
        invalid.add(new AccountStore.StoredAccount("microsoft", AuthTestSupport.NAME, AuthTestSupport.UUID,
                null, null, AuthTestSupport.XUID, AuthTestSupport.ACQUIRED_AT));
        invalid.add(new AccountStore.StoredAccount("microsoft", AuthTestSupport.NAME, AuthTestSupport.UUID,
                "", "   ", AuthTestSupport.XUID, AuthTestSupport.ACQUIRED_AT));
        invalid.add(new AccountStore.StoredAccount("Microsoft", AuthTestSupport.NAME, AuthTestSupport.UUID,
                " ", null, AuthTestSupport.XUID, AuthTestSupport.ACQUIRED_AT));
        invalid.add(new AccountStore.StoredAccount("microsoft", "", AuthTestSupport.UUID,
                AuthTestSupport.ACCESS, AuthTestSupport.REFRESH, AuthTestSupport.XUID, AuthTestSupport.ACQUIRED_AT));
        invalid.add(new AccountStore.StoredAccount("microsoft", "   ", AuthTestSupport.UUID,
                AuthTestSupport.ACCESS, AuthTestSupport.REFRESH, AuthTestSupport.XUID, AuthTestSupport.ACQUIRED_AT));
        invalid.add(new AccountStore.StoredAccount("microsoft", AuthTestSupport.NAME, "",
                AuthTestSupport.ACCESS, AuthTestSupport.REFRESH, AuthTestSupport.XUID, AuthTestSupport.ACQUIRED_AT));
        invalid.add(new AccountStore.StoredAccount("microsoft", AuthTestSupport.NAME, null,
                AuthTestSupport.ACCESS, AuthTestSupport.REFRESH, AuthTestSupport.XUID, AuthTestSupport.ACQUIRED_AT));
        invalid.add(new AccountStore.StoredAccount("microsoft", null, AuthTestSupport.UUID,
                AuthTestSupport.ACCESS, AuthTestSupport.REFRESH, AuthTestSupport.XUID, AuthTestSupport.ACQUIRED_AT));
        invalid.add(new AccountStore.StoredAccount("offline", "", AuthTestSupport.UUID,
                null, null, AuthTestSupport.XUID, AuthTestSupport.ACQUIRED_AT));
        invalid.add(new AccountStore.StoredAccount("offline", AuthTestSupport.NAME, AuthTestSupport.UUID,
                null, null, AuthTestSupport.XUID, -1L));

        for (AccountStore.StoredAccount account : invalid) {
            AccountStoreException ex = assertThrows(AccountStoreException.class, () -> AccountStore.save(account),
                    "非法账号不应被保存：" + account);
            assertEquals(AccountStoreException.Reason.INVALID_ACCOUNT, ex.reason());
            assertNotNull(ex.getMessage());
            assertFalse(ex.getMessage().isBlank());
            assertNoSecretText(ex.getMessage());
        }
        assertFalse(Files.exists(store()));
        assertEquals(0, cipher.protectCalls, "非法账号不应进入加密流程");

        // 已有合法账号时，非法保存不得覆盖原文件
        AccountStore.save(AuthTestSupport.microsoftAccount());
        byte[] before = AuthTestSupport.bytes(store());
        AccountStoreException ex = assertThrows(AccountStoreException.class,
                () -> AccountStore.save(new AccountStore.StoredAccount("microsoft", AuthTestSupport.NAME,
                        AuthTestSupport.UUID, null, null, AuthTestSupport.XUID, AuthTestSupport.ACQUIRED_AT)));
        assertEquals(AccountStoreException.Reason.INVALID_ACCOUNT, ex.reason());
        assertArrayEquals(before, AuthTestSupport.bytes(store()));
    }

    // ===== 6) 文件内容校验：所有非法内容都返回对应状态且不改写原文件 =====

    @Test
    void corruptJsonAndWrongRootTypes() throws Exception {
        assertRejected("{not-json", AccountStore.LoadStatus.CORRUPT);
        assertRejected("[1,2,3]", AccountStore.LoadStatus.CORRUPT);
        assertRejected("null", AccountStore.LoadStatus.CORRUPT);
        assertRejected("\"hello\"", AccountStore.LoadStatus.CORRUPT);
        assertRejected("123", AccountStore.LoadStatus.CORRUPT);
        assertRejected("", AccountStore.LoadStatus.CORRUPT);
    }

    @Test
    void invalidBase64AndCorruptedCiphertext() throws Exception {
        assertRejected(AuthTestSupport.v2Object("@@@not-base64@@@"), AccountStore.LoadStatus.DECRYPT_FAILED);
        assertRejected(AuthTestSupport.v2Object("A"), AccountStore.LoadStatus.DECRYPT_FAILED);
        // 合法 Base64 但内容不是假加密的密文，解密实现报错
        String notCipherText = java.util.Base64.getEncoder().encodeToString("AAAA".getBytes(StandardCharsets.UTF_8));
        assertRejected(AuthTestSupport.v2Object(notCipherText), AccountStore.LoadStatus.DECRYPT_FAILED);
    }

    @Test
    void unsupportedVersionNumbers() throws Exception {
        for (String number : List.of("3", "4", "99", "999999999999999999999", "1", "0", "-1", "-100")) {
            JsonObject obj = validV2Object();
            obj.add("version", new JsonPrimitive(new java.math.BigInteger(number)));
            assertRejected(obj, AccountStore.LoadStatus.UNSUPPORTED_FORMAT);
        }
    }

    @Test
    void corruptVersionField() throws Exception {
        JsonObject missing = validV2Object();
        missing.remove("version");
        assertRejected(missing, AccountStore.LoadStatus.CORRUPT);

        for (com.google.gson.JsonElement bad : List.of(
                new JsonPrimitive("2"),
                new JsonPrimitive("abc"),
                new JsonPrimitive(2.5),
                new JsonPrimitive(1.25),
                new JsonPrimitive(true),
                JsonNull.INSTANCE,
                new JsonObject(),
                new JsonArray())) {
            JsonObject obj = validV2Object();
            obj.add("version", bad);
            assertRejected(obj, AccountStore.LoadStatus.CORRUPT);
        }
    }

    @Test
    void protectionTypeAndValueValidation() throws Exception {
        for (String unknown : List.of("keychain", "DPAPI", "none", "dpapi ")) {
            JsonObject obj = validV2Object();
            obj.addProperty("protection", unknown);
            assertRejected(obj, AccountStore.LoadStatus.UNSUPPORTED_FORMAT);
        }
        for (String empty : List.of("", "   ")) {
            JsonObject obj = validV2Object();
            obj.addProperty("protection", empty);
            assertRejected(obj, AccountStore.LoadStatus.UNSUPPORTED_FORMAT);
        }
        for (com.google.gson.JsonElement bad : List.of(
                new JsonObject(),
                new JsonArray(),
                new JsonPrimitive(2),
                new JsonPrimitive(true),
                new JsonPrimitive(false),
                JsonNull.INSTANCE)) {
            JsonObject obj = validV2Object();
            obj.add("protection", bad);
            assertRejected(obj, AccountStore.LoadStatus.CORRUPT);
        }
    }

    @Test
    void missingProtectionWithEncryptedHeaderFieldsIsNotTreatedAsLegacy() throws Exception {
        // 只缺 protection，但还带 version/sealed：属于损坏的加密文件头，不得迁移成明文覆盖
        JsonObject obj = validV2Object();
        obj.remove("protection");
        assertRejected(obj, AccountStore.LoadStatus.CORRUPT);

        // 只有 version
        JsonObject versionOnly = new JsonObject();
        versionOnly.addProperty("version", 2);
        versionOnly.addProperty("name", AuthTestSupport.NAME);
        versionOnly.addProperty("uuid", AuthTestSupport.UUID);
        versionOnly.addProperty("accessToken", AuthTestSupport.ACCESS);
        versionOnly.addProperty("refreshToken", AuthTestSupport.REFRESH);
        versionOnly.addProperty("acquiredAtMillis", AuthTestSupport.ACQUIRED_AT);
        assertRejected(versionOnly, AccountStore.LoadStatus.CORRUPT);

        // 只有 sealed
        JsonObject sealedOnly = new JsonObject();
        sealedOnly.addProperty("sealed", "AAAA");
        sealedOnly.addProperty("name", AuthTestSupport.NAME);
        sealedOnly.addProperty("uuid", AuthTestSupport.UUID);
        sealedOnly.addProperty("accessToken", AuthTestSupport.ACCESS);
        sealedOnly.addProperty("refreshToken", AuthTestSupport.REFRESH);
        sealedOnly.addProperty("acquiredAtMillis", AuthTestSupport.ACQUIRED_AT);
        assertRejected(sealedOnly, AccountStore.LoadStatus.CORRUPT);

        // protection 为 null 也不能当 legacy
        JsonObject nullProtection = new JsonObject();
        nullProtection.add("protection", JsonNull.INSTANCE);
        nullProtection.addProperty("name", AuthTestSupport.NAME);
        nullProtection.addProperty("uuid", AuthTestSupport.UUID);
        nullProtection.addProperty("accessToken", AuthTestSupport.ACCESS);
        nullProtection.addProperty("refreshToken", AuthTestSupport.REFRESH);
        nullProtection.addProperty("acquiredAtMillis", AuthTestSupport.ACQUIRED_AT);
        assertRejected(nullProtection, AccountStore.LoadStatus.CORRUPT);
    }

    @Test
    void missingOrInvalidNameAndUuid() throws Exception {
        for (String key : List.of("name", "uuid")) {
            JsonObject missing = validV2Object();
            missing.remove(key);
            assertRejected(missing, AccountStore.LoadStatus.CORRUPT);

            for (String blank : List.of("", "   ")) {
                JsonObject obj = validV2Object();
                obj.addProperty(key, blank);
                assertRejected(obj, AccountStore.LoadStatus.CORRUPT);
            }
            for (com.google.gson.JsonElement bad : List.of(
                    new JsonPrimitive(123),
                    new JsonPrimitive(true),
                    JsonNull.INSTANCE,
                    new JsonObject(),
                    new JsonArray())) {
                JsonObject obj = validV2Object();
                obj.add(key, bad);
                assertRejected(obj, AccountStore.LoadStatus.CORRUPT);
            }
        }
    }

    @Test
    void missingOrInvalidSealed() throws Exception {
        JsonObject missing = validV2Object();
        missing.remove("sealed");
        assertRejected(missing, AccountStore.LoadStatus.DECRYPT_FAILED);

        for (String blank : List.of("", "   ", "\n\t")) {
            JsonObject obj = validV2Object();
            obj.addProperty("sealed", blank);
            assertRejected(obj, AccountStore.LoadStatus.DECRYPT_FAILED);
        }
        for (com.google.gson.JsonElement bad : List.of(
                new JsonPrimitive(123),
                new JsonPrimitive(true),
                JsonNull.INSTANCE,
                new JsonObject(),
                new JsonArray())) {
            JsonObject obj = validV2Object();
            obj.add("sealed", bad);
            assertRejected(obj, AccountStore.LoadStatus.CORRUPT);
        }
    }

    @Test
    void missingOrInvalidAcquiredAtMillis() throws Exception {
        JsonObject missing = validV2Object();
        missing.remove("acquiredAtMillis");
        assertRejected(missing, AccountStore.LoadStatus.CORRUPT);

        for (com.google.gson.JsonElement bad : List.of(
                new JsonPrimitive(-1),
                new JsonPrimitive(-1700000000000L),
                new JsonPrimitive(1.5),
                new JsonPrimitive("1700000000000"),
                new JsonPrimitive(true),
                JsonNull.INSTANCE,
                new JsonObject(),
                new JsonArray(),
                new JsonPrimitive(new java.math.BigInteger("9223372036854775808")),
                new JsonPrimitive(new java.math.BigInteger("99999999999999999999999999")))) {
            JsonObject obj = validV2Object();
            obj.add("acquiredAtMillis", bad);
            assertRejected(obj, AccountStore.LoadStatus.CORRUPT);
        }
    }

    @Test
    void wrongTypesForOptionalTypeAndXuid() throws Exception {
        for (String key : List.of("type", "xuid")) {
            for (com.google.gson.JsonElement bad : List.of(
                    new JsonPrimitive(1),
                    new JsonPrimitive(true),
                    JsonNull.INSTANCE,
                    new JsonObject(),
                    new JsonArray())) {
                JsonObject obj = validV2Object();
                obj.add(key, bad);
                assertRejected(obj, AccountStore.LoadStatus.CORRUPT);
            }
        }
    }

    @Test
    void omittedOptionalTypeAndXuidUseDefaults() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        JsonObject obj = AuthTestSupport.v2Object(AuthTestSupport.sealedBase64(cipher, AuthTestSupport.defaultTokenJson()));
        obj.remove("type");
        obj.remove("xuid");
        AuthTestSupport.write(store(), AuthTestSupport.GSON.toJson(obj));

        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, result.status());
        assertEquals("microsoft", result.account().type());
        assertNull(result.account().xuid());
        assertEquals(AuthTestSupport.ACCESS, result.account().accessToken());
    }

    @Test
    void integerValuedVersionAndAcquiredAtAreAccepted() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        JsonObject obj = AuthTestSupport.v2Object(AuthTestSupport.sealedBase64(cipher, AuthTestSupport.defaultTokenJson()));
        obj.add("version", new JsonPrimitive(new java.math.BigDecimal("2.0")));
        obj.add("acquiredAtMillis", new JsonPrimitive(new java.math.BigDecimal("1700000000000.0")));
        AuthTestSupport.write(store(), AuthTestSupport.GSON.toJson(obj));

        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, result.status());
        assertEquals(AuthTestSupport.ACQUIRED_AT, result.account().acquiredAtMillis());
    }

    // ===== 7) 解密失败与解密后凭据校验 =====

    @Test
    void decryptionFailureFromCipherReportsDecryptFailed() throws Exception {
        FakeCipher fixture = new FakeCipher();
        AuthTestSupport.write(store(), AuthTestSupport.v2Json(fixture, AuthTestSupport.defaultTokenJson()));
        byte[] before = AuthTestSupport.bytes(store());

        FakeCipher failing = new FakeCipher();
        failing.unprotectFailure = new AccountStoreException(AccountStoreException.Reason.DECRYPT_FAILED,
                "模拟解密失败，请重新登录");
        AccountStore.useCipherForTests(failing);

        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.DECRYPT_FAILED, result.status());
        assertNull(result.account());
        assertTrue(result.message().contains("模拟解密失败"));
        assertArrayEquals(before, AuthTestSupport.bytes(store()));
        assertEquals(0, failing.protectCalls);
    }

    @Test
    void decryptedContentMustBeAValidTokenObject() throws Exception {
        for (String plain : List.of(
                "not json at all",
                "{broken",
                "{\"accessToken\":",
                "",
                "null",
                "123",
                "\"just-a-string\"",
                "[]",
                "{}",
                "{\"access_token\":\"fake-access-token-for-unit-test\"}",
                "{\"accessToken\":\"\"}",
                "{\"refreshToken\":\"\"}",
                "{\"accessToken\":\"   \",\"refreshToken\":\"\\t\"}",
                "{\"accessToken\":null,\"refreshToken\":\"\"}",
                "{\"accessToken\":null,\"refreshToken\":null}")) {
            assertDecryptedRejected(plain);
        }
    }

    @Test
    void decryptedTokenFieldsMustBeStringsOrNull() throws Exception {
        for (String plain : List.of(
                "{\"accessToken\":123,\"refreshToken\":\"fake-refresh-token-for-unit-test\"}",
                "{\"accessToken\":\"fake-access-token-for-unit-test\",\"refreshToken\":123}",
                "{\"accessToken\":true}",
                "{\"refreshToken\":false}",
                "{\"accessToken\":{}}",
                "{\"refreshToken\":[]}",
                "{\"accessToken\":[\"fake-access-token-for-unit-test\"]}",
                "{\"accessToken\":null,\"refreshToken\":123}")) {
            assertDecryptedRejected(plain);
        }
    }

    @Test
    void nullPlaintextFromCipherReportsDecryptFailed() throws Exception {
        AccountCipher nullReturning = new AccountCipher() {
            @Override
            public byte[] protect(byte[] plain) {
                return plain.clone();
            }

            @Override
            public byte[] unprotect(byte[] blob) {
                return null;
            }
        };
        AccountStore.useCipherForTests(nullReturning);
        AuthTestSupport.write(store(), AuthTestSupport.GSON.toJson(AuthTestSupport.v2Object("QUJD")));
        byte[] before = AuthTestSupport.bytes(store());

        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.DECRYPT_FAILED, result.status());
        assertNull(result.account());
        assertNotNull(result.message());
        assertArrayEquals(before, AuthTestSupport.bytes(store()));
    }

    @Test
    void microsoftAccountAllowsOneTokenButNotBoth() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);

        AccountStore.StoredAccount onlyAccess = loadWithTokens(cipher, "{\"accessToken\":\"only-access\"}");
        assertEquals("only-access", onlyAccess.accessToken());
        assertNull(onlyAccess.refreshToken());

        AccountStore.StoredAccount onlyRefresh = loadWithTokens(cipher, "{\"refreshToken\":\"only-refresh\"}");
        assertNull(onlyRefresh.accessToken());
        assertEquals("only-refresh", onlyRefresh.refreshToken());

        AccountStore.StoredAccount blankAccess = loadWithTokens(cipher,
                "{\"accessToken\":\"   \",\"refreshToken\":\"only-refresh\"}");
        assertNull(blankAccess.accessToken());
        assertEquals("only-refresh", blankAccess.refreshToken());

        AccountStore.StoredAccount both = loadWithTokens(cipher,
                "{\"accessToken\":\"fresh-access\",\"refreshToken\":\"fresh-refresh\"}");
        assertEquals("fresh-access", both.accessToken());
        assertEquals("fresh-refresh", both.refreshToken());
        assertEquals("microsoft", both.type());
        assertEquals(AuthTestSupport.NAME, both.name());
        assertEquals(AuthTestSupport.UUID, both.uuid());
    }

    // ===== 8) 非 microsoft 类型不要求令牌 =====

    @Test
    void nonMicrosoftAccountsDoNotRequireTokens() throws Exception {
        for (String type : List.of("offline", "legacy", "Offline")) {
            FakeCipher cipher = new FakeCipher();
            AccountStore.useCipherForTests(cipher);
            AccountStore.StoredAccount offline = AuthTestSupport.account(type, null, null);
            AccountStore.save(offline);

            AccountStore.LoadResult result = AccountStore.load();
            assertEquals(AccountStore.LoadStatus.OK, result.status(), "类型 " + type + " 应可正常保存和读取");
            assertNull(result.message());
            assertEquals(offline, result.account());
            assertNull(result.account().accessToken());
            assertNull(result.account().refreshToken());
        }
    }

    @Test
    void nonMicrosoftProtectedAccountWithEmptyTokenObjectLoads() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        JsonObject obj = AuthTestSupport.v2Object(AuthTestSupport.sealedBase64(cipher, "{}"));
        obj.addProperty("type", "offline");
        AuthTestSupport.write(store(), AuthTestSupport.GSON.toJson(obj));

        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, result.status());
        assertEquals("offline", result.account().type());
        assertNull(result.account().accessToken());
        assertNull(result.account().refreshToken());
        assertEquals(AuthTestSupport.ACQUIRED_AT, result.account().acquiredAtMillis());
    }

    @Test
    void microsoftTypeMatchingIsCaseInsensitiveForAccountInfo() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        JsonObject obj = AuthTestSupport.v2Object(AuthTestSupport.sealedBase64(cipher, AuthTestSupport.defaultTokenJson()));
        obj.addProperty("type", "Microsoft");
        AuthTestSupport.write(store(), AuthTestSupport.GSON.toJson(obj));

        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, result.status());
        assertNotNull(result.account());
        assertEquals("Microsoft", result.account().type());
        assertEquals(AuthTestSupport.ACCESS, result.account().accessToken());
        assertEquals(AuthTestSupport.REFRESH, result.account().refreshToken());

        AccountInfo info = AccountStore.toAccountInfo(result.account());
        assertNotNull(info);
        assertEquals("msa", info.userType());
        assertTrue(info.isMicrosoft());
        assertEquals(AuthTestSupport.ACCESS, info.accessToken());
        assertEquals(AuthTestSupport.NAME, info.username());
    }

    @Test
    void nonMicrosoftAccountStillRejectsGarbageDecryptedContent() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        JsonObject obj = AuthTestSupport.v2Object(AuthTestSupport.sealedBase64(cipher, "not-json"));
        obj.addProperty("type", "offline");
        AuthTestSupport.write(store(), AuthTestSupport.GSON.toJson(obj));

        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.DECRYPT_FAILED, result.status());
        assertNull(result.account());
    }

    // ===== 辅助方法 =====

    private JsonObject validV2Object() throws AccountStoreException {
        FakeCipher fixture = new FakeCipher();
        String sealed = AuthTestSupport.sealedBase64(fixture, AuthTestSupport.defaultTokenJson());
        return AuthTestSupport.v2Object(sealed);
    }

    private void assertRejected(String json, AccountStore.LoadStatus expected) throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        byte[] original = json.getBytes(StandardCharsets.UTF_8);
        AuthTestSupport.write(store(), original);

        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(expected, result.status(), "状态不符，文件内容=" + json);
        assertNull(result.account(), "失败时不应返回账号");
        assertNotNull(result.message(), "失败时必须给出可读原因");
        assertFalse(result.message().isBlank());
        assertNoSecretText(result.message());
        assertArrayEquals(original, AuthTestSupport.bytes(store()), "校验失败时不得改写账号文件");
        assertEquals(0, cipher.protectCalls, "校验失败时不得触发加密写入");
    }

    private void assertRejected(JsonObject obj, AccountStore.LoadStatus expected) throws Exception {
        assertRejected(AuthTestSupport.GSON.toJson(obj), expected);
    }

    private void assertDecryptedRejected(String plain) throws Exception {
        FakeCipher fixture = new FakeCipher();
        String file = AuthTestSupport.v2Json(fixture, AuthTestSupport.defaultTokenJson());
        AccountCipher returning = new AccountCipher() {
            @Override
            public byte[] protect(byte[] p) {
                return p.clone();
            }

            @Override
            public byte[] unprotect(byte[] blob) {
                return plain.getBytes(StandardCharsets.UTF_8);
            }
        };
        AccountStore.useCipherForTests(returning);
        AuthTestSupport.write(store(), file);
        byte[] before = AuthTestSupport.bytes(store());

        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.DECRYPT_FAILED, result.status(), "解密内容=" + plain);
        assertNull(result.account());
        assertNotNull(result.message());
        assertFalse(result.message().isBlank());
        assertNoSecretText(result.message());
        assertArrayEquals(before, AuthTestSupport.bytes(store()), "解密内容异常时不得改写账号文件");
    }

    private AccountStore.StoredAccount loadWithTokens(FakeCipher cipher, String tokenJson) throws Exception {
        AccountStore.useCipherForTests(cipher);
        AuthTestSupport.write(store(), AuthTestSupport.v2Json(cipher, tokenJson));
        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, result.status(), "令牌内容=" + tokenJson + "，原因=" + result.message());
        assertNull(result.message());
        assertNotNull(result.account());
        return result.account();
    }

    private void assertNoSecretText(String message) {
        AuthTestSupport.assertNoSecret(message, null);
        assertFalse(message.contains("fake-access"), "提示不应包含令牌");
        assertFalse(message.contains("fake-refresh"), "提示不应包含令牌");
    }

    private void assertNoPlaintextTokensAnywhere() throws IOException {
        try (Stream<Path> walk = Files.walk(home)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                String content = AuthTestSupport.text(file);
                assertFalse(content.contains(AuthTestSupport.ACCESS), "文件里出现了明文 access token：" + file);
                assertFalse(content.contains(AuthTestSupport.REFRESH), "文件里出现了明文 refresh token：" + file);
            }
        }
    }
}
