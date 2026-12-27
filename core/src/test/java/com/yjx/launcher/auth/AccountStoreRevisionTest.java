package com.yjx.launcher.auth;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 账号修订标识与带修订比较提交的单元测试：每次写入生成新的不透明 revision，旧版本 v2 文件
 * 没有该字段时退回原始文件字节指纹，保存 / 迁移 / 清除都参与同一套比较规则。
 */
class AccountStoreRevisionTest {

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
        AccountStore.resetLegacyFileCheckerForTests();
    }

    @AfterEach
    void tearDown() {
        AccountStore.resetCipherForTests();
        AccountStore.resetLegacyFileCheckerForTests();
        if (previousHome == null) {
            System.clearProperty("user.home");
        } else {
            System.setProperty("user.home", previousHome);
        }
    }

    private Path store() {
        return AuthTestSupport.newStorePath(home);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String revisionOnDisk(Path file) throws IOException {
        JsonObject obj = JsonParser.parseString(AuthTestSupport.text(file)).getAsJsonObject();
        return obj.get("revision").getAsString();
    }

    @Test
    void saveWritesOpaqueRevisionAndEachWriteChangesIt() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AccountStore.StoredAccount a = AuthTestSupport.microsoftAccount();

        AccountStore.save(a);

        AccountStore.AccountSnapshot first = AccountStore.loadSnapshot();
        assertEquals(AccountStore.LoadStatus.OK, first.status());
        assertEquals(a, first.account());
        assertNotNull(first.revision());
        assertFalse(first.revision().isBlank());
        String onDisk = AuthTestSupport.text(store());
        assertFalse(onDisk.contains(AuthTestSupport.ACCESS));
        assertFalse(onDisk.contains(AuthTestSupport.REFRESH));
        assertEquals(first.revision(), revisionOnDisk(store()), "落盘的 revision 应与读取到的一致");
        assertFalse(first.revision().contains(AuthTestSupport.ACCESS), "revision 不能包含明文令牌");
        assertFalse(first.revision().contains(AuthTestSupport.REFRESH), "revision 不能包含明文令牌");
        assertEquals(first.revision(), AccountStore.currentRevision());
        assertEquals(1, cipher.protectCalls);

        byte[] firstBytes = Files.readAllBytes(store());
        AccountStore.StoredAccount b = AuthTestSupport.account("microsoft", "fake-access-b", "fake-refresh-b");

        // 修订不匹配：不写盘、不加密，旧文件一个字节都不变
        assertEquals(AccountStore.SaveOutcome.STALE, AccountStore.saveIfRevision("some-old-revision", b));
        assertArrayEquals(firstBytes, Files.readAllBytes(store()));
        assertEquals(1, cipher.protectCalls, "STALE 时不应触发加密写入");
        assertEquals(first.revision(), AccountStore.currentRevision());

        // 修订匹配：写入成功并生成新的 revision
        assertEquals(AccountStore.SaveOutcome.SAVED, AccountStore.saveIfRevision(first.revision(), b));
        String secondRevision = AccountStore.currentRevision();
        assertNotNull(secondRevision);
        assertNotEquals(first.revision(), secondRevision);
        assertEquals(secondRevision, revisionOnDisk(store()));
        assertEquals(2, cipher.protectCalls);
        AccountStore.LoadResult afterB = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, afterB.status());
        assertEquals(b, afterB.account());

        // 拿着已被取代的旧修订再提交：STALE，不覆盖 B
        byte[] bBytes = Files.readAllBytes(store());
        assertEquals(AccountStore.SaveOutcome.STALE, AccountStore.saveIfRevision(first.revision(), a));
        assertArrayEquals(bBytes, Files.readAllBytes(store()));
        assertEquals(secondRevision, AccountStore.currentRevision());
        assertEquals(2, cipher.protectCalls);

        // 普通 save 每次也生成新的 revision
        AccountStore.save(a);
        String thirdRevision = AccountStore.currentRevision();
        assertNotNull(thirdRevision);
        assertNotEquals(secondRevision, thirdRevision);
        assertEquals(thirdRevision, revisionOnDisk(store()));
    }

    @Test
    void legacyV2FileWithoutRevisionUsesFileFingerprint() throws Exception {
        FakeCipher fixture = new FakeCipher();
        String oldFile = AuthTestSupport.v2Json(fixture, AuthTestSupport.defaultTokenJson());
        AuthTestSupport.write(store(), oldFile);
        byte[] raw = Files.readAllBytes(store());
        String expectedFingerprint = "file-sha256:" + sha256(raw);

        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);

        AccountStore.AccountSnapshot snapshot = AccountStore.loadSnapshot();
        assertEquals(AccountStore.LoadStatus.OK, snapshot.status(), String.valueOf(snapshot.result().message()));
        assertNull(snapshot.result().message());
        assertEquals(AuthTestSupport.microsoftAccount(), snapshot.account());
        assertEquals(expectedFingerprint, snapshot.revision(), "没有 revision 字段的老 v2 文件应退回文件指纹");
        assertEquals(expectedFingerprint, AccountStore.currentRevision());
        assertArrayEquals(raw, Files.readAllBytes(store()), "读取老文件不应改写它");
        assertTrue(cipher.unprotectCalls >= 1, "读取老文件应解密令牌");
        assertEquals(0, cipher.protectCalls);

        // 用老文件指纹作为预期修订提交可以成功，写入后生成新的随机 revision
        AccountStore.StoredAccount replacement = AuthTestSupport.account("microsoft", "fake-access-new", "fake-refresh-new");
        assertEquals(AccountStore.SaveOutcome.SAVED, AccountStore.saveIfRevision(expectedFingerprint, replacement));
        String newRevision = AccountStore.currentRevision();
        assertNotNull(newRevision);
        assertNotEquals(expectedFingerprint, newRevision);
        assertFalse(newRevision.startsWith("file-sha256:"), "新写入应使用不透明随机修订，而不是文件指纹");
        assertEquals(newRevision, revisionOnDisk(store()));
        assertFalse(AuthTestSupport.text(store()).contains("fake-access-new"));
        assertFalse(AuthTestSupport.text(store()).contains("fake-refresh-new"));
        assertEquals(replacement, AccountStore.load().account());

        // 老指纹已经失效
        assertEquals(AccountStore.SaveOutcome.STALE,
                AccountStore.saveIfRevision(expectedFingerprint, AuthTestSupport.microsoftAccount()));
        assertEquals(newRevision, AccountStore.currentRevision());
    }

    @Test
    void revisionFieldMustBeNonBlankStringWhenPresent() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        String sealed = AuthTestSupport.sealedBase64(cipher, AuthTestSupport.defaultTokenJson());

        JsonObject blank = AuthTestSupport.v2Object(sealed);
        blank.addProperty("revision", "   ");
        assertRejectedRevision(blank, "revision");

        JsonObject number = AuthTestSupport.v2Object(sealed);
        number.addProperty("revision", 12345);
        assertRejectedRevision(number, "revision");

        JsonObject bool = AuthTestSupport.v2Object(sealed);
        bool.addProperty("revision", true);
        assertRejectedRevision(bool, "revision");

        // 显式 null 或缺失一样按老文件处理，退回文件指纹
        JsonObject explicitNull = AuthTestSupport.v2Object(sealed);
        explicitNull.add("revision", com.google.gson.JsonNull.INSTANCE);
        AuthTestSupport.write(store(), AuthTestSupport.GSON.toJson(explicitNull));
        byte[] raw = Files.readAllBytes(store());
        AccountStore.AccountSnapshot nullRevision = AccountStore.loadSnapshot();
        assertEquals(AccountStore.LoadStatus.OK, nullRevision.status(), String.valueOf(nullRevision.result().message()));
        assertNull(nullRevision.result().message());
        assertEquals("file-sha256:" + sha256(raw), nullRevision.revision());

        // 合法字符串按原样作为修订值
        JsonObject valid = AuthTestSupport.v2Object(sealed);
        valid.addProperty("revision", "opaque-rev-abc");
        AuthTestSupport.write(store(), AuthTestSupport.GSON.toJson(valid));
        AccountStore.AccountSnapshot explicit = AccountStore.loadSnapshot();
        assertEquals(AccountStore.LoadStatus.OK, explicit.status());
        assertEquals("opaque-rev-abc", explicit.revision());
        assertEquals("opaque-rev-abc", AccountStore.currentRevision());
    }

    private void assertRejectedRevision(JsonObject obj, String expectedField) throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AuthTestSupport.write(store(), AuthTestSupport.GSON.toJson(obj));
        byte[] before = Files.readAllBytes(store());
        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.CORRUPT, result.status(), "非法 revision 应按损坏处理：" + obj);
        assertNull(result.account());
        assertNotNull(result.message());
        assertTrue(result.message().contains(expectedField), result.message());
        assertFalse(result.message().contains(AuthTestSupport.ACCESS));
        assertFalse(result.message().contains(AuthTestSupport.REFRESH));
        assertArrayEquals(before, Files.readAllBytes(store()), "校验失败时不得改写账号文件");
        assertEquals(0, cipher.protectCalls);
        assertEquals(0, cipher.unprotectCalls);
    }

    @Test
    void missingAndClearMakeOldRevisionsStale() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        assertNull(AccountStore.currentRevision(), "没有账号文件时修订值为 null");
        AccountStore.AccountSnapshot missing = AccountStore.loadSnapshot();
        assertEquals(AccountStore.LoadStatus.MISSING, missing.status());
        assertNull(missing.revision());

        // 磁盘没有账号时，预期修订非 null 的提交必须失败且不创建文件
        assertEquals(AccountStore.SaveOutcome.STALE,
                AccountStore.saveIfRevision("file-sha256:old", AuthTestSupport.microsoftAccount()));
        assertFalse(Files.exists(store()));
        assertEquals(0, cipher.protectCalls);

        // 首次登录：预期修订为 null 才允许写入
        assertEquals(AccountStore.SaveOutcome.SAVED, AccountStore.saveIfRevision(null, AuthTestSupport.microsoftAccount()));
        String rev = AccountStore.currentRevision();
        assertNotNull(rev);
        assertEquals(rev, revisionOnDisk(store()));
        byte[] before = Files.readAllBytes(store());
        assertEquals(AccountStore.SaveOutcome.STALE,
                AccountStore.saveIfRevision(null, AuthTestSupport.account("microsoft", "fake-access-c", "fake-refresh-c")));
        assertArrayEquals(before, Files.readAllBytes(store()), "已有账号时预期 null 的提交不能覆盖");
        assertEquals(1, cipher.protectCalls);

        // 清除后修订自然变成“无账号”，旧修订的刷新 / 补保存 / 登录提交全部失效
        AccountStore.clear();
        assertNull(AccountStore.currentRevision());
        assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.loadSnapshot().status());
        assertEquals(AccountStore.SaveOutcome.STALE, AccountStore.saveIfRevision(rev, AuthTestSupport.microsoftAccount()));
        assertFalse(Files.exists(store()), "旧修订的提交不得把已清除的账号写回");
        assertEquals(1, cipher.protectCalls);
    }

    @Test
    void conditionalSaveFromMissingSucceedsOnlyOnce() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        assertEquals(AccountStore.SaveOutcome.SAVED, AccountStore.saveIfRevision(null, AuthTestSupport.microsoftAccount()));
        String rev = AccountStore.currentRevision();
        assertNotNull(rev);
        assertEquals(1, cipher.protectCalls);
        assertEquals(AccountStore.SaveOutcome.STALE,
                AccountStore.saveIfRevision(null, AuthTestSupport.account("microsoft", "fake-access-c", "fake-refresh-c")));
        assertEquals(rev, AccountStore.currentRevision());
        assertEquals(1, cipher.protectCalls);
    }

    @Test
    void invalidAccountIsRejectedEvenWhenRevisionIsStale() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AccountStore.save(AuthTestSupport.microsoftAccount());
        String rev = AccountStore.currentRevision();
        byte[] before = Files.readAllBytes(store());
        AccountStore.StoredAccount invalid = new AccountStore.StoredAccount("microsoft", " ", "u", "fake-a", "fake-r", "1", 1L);

        AccountStoreException stale = assertThrows(AccountStoreException.class,
                () -> AccountStore.saveIfRevision("another-revision", invalid));
        assertEquals(AccountStoreException.Reason.INVALID_ACCOUNT, stale.reason());
        AccountStoreException current = assertThrows(AccountStoreException.class,
                () -> AccountStore.saveIfRevision(rev, invalid));
        assertEquals(AccountStoreException.Reason.INVALID_ACCOUNT, current.reason());
        assertArrayEquals(before, Files.readAllBytes(store()));
        assertEquals(rev, AccountStore.currentRevision());
        assertEquals(1, cipher.protectCalls);
    }

    @Test
    void unreadableAccountFileNeverMatchesAnyRevision() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AuthTestSupport.write(store(), new byte[]{(byte) 0xFF, (byte) 0xFE, (byte) 0xFD, (byte) 0x80});
        byte[] before = Files.readAllBytes(store());

        AccountStore.AccountSnapshot snapshot = AccountStore.loadSnapshot();
        assertEquals(AccountStore.LoadStatus.READ_FAILED, snapshot.status());
        assertNull(snapshot.account());
        assertNotNull(snapshot.revision());
        assertTrue(snapshot.revision().startsWith("unreadable:"), snapshot.revision());
        String first = AccountStore.currentRevision();
        String second = AccountStore.currentRevision();
        assertTrue(first.startsWith("unreadable:"));
        assertNotEquals(first, second, "读不了的文件不能产生可匹配的修订值");

        assertEquals(AccountStore.SaveOutcome.STALE,
                AccountStore.saveIfRevision(snapshot.revision(), AuthTestSupport.microsoftAccount()));
        assertArrayEquals(before, Files.readAllBytes(store()), "读不了的账号文件不能被覆盖");
        assertEquals(0, cipher.protectCalls);
    }

    @Test
    void concurrentConditionalSavesFromSameRevisionOnlyOneWins() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AccountStore.save(AuthTestSupport.microsoftAccount());
        String startingRevision = AccountStore.currentRevision();
        assertNotNull(startingRevision);

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<AccountStore.SaveOutcome>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                final int n = i;
                AccountStore.StoredAccount candidate = new AccountStore.StoredAccount("microsoft", "UnitTestPlayer" + n,
                        String.format("00000000-0000-0000-0000-%012d", n + 100), "fake-access-" + n,
                        "fake-refresh-" + n, String.valueOf(n + 1), AuthTestSupport.ACQUIRED_AT + n);
                futures.add(pool.submit(() -> {
                    start.await();
                    return AccountStore.saveIfRevision(startingRevision, candidate);
                }));
            }
            start.countDown();
            int saved = 0;
            int stale = 0;
            AccountStore.StoredAccount winner = null;
            for (int i = 0; i < futures.size(); i++) {
                AccountStore.SaveOutcome outcome = futures.get(i).get(30, TimeUnit.SECONDS);
                if (outcome == AccountStore.SaveOutcome.SAVED) {
                    saved++;
                    winner = new AccountStore.StoredAccount("microsoft", "UnitTestPlayer" + i,
                            String.format("00000000-0000-0000-0000-%012d", i + 100), "fake-access-" + i,
                            "fake-refresh-" + i, String.valueOf(i + 1), AuthTestSupport.ACQUIRED_AT + i);
                } else {
                    stale++;
                }
            }
            assertEquals(1, saved, "同一修订的并发提交只能有一个成功");
            assertEquals(threads - 1, stale);
            assertNotNull(winner);
            String finalRevision = AccountStore.currentRevision();
            assertNotNull(finalRevision);
            assertNotEquals(startingRevision, finalRevision);
            assertEquals(finalRevision, revisionOnDisk(store()));
            assertEquals(2, cipher.protectCalls, "只有首次保存和唯一成功的提交会加密写盘");
            AccountStore.LoadResult after = AccountStore.load();
            assertEquals(AccountStore.LoadStatus.OK, after.status());
            assertEquals(winner, after.account());
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
        assertEquals(List.of(store()), AuthTestSupport.accountDirEntries(store().getParent()));
    }

    @Test
    void legacyMigrationWritesRevisionAndConcurrentLoadsOnlyMigrateOnce() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        String plaintext = AuthTestSupport.legacyJson(AuthTestSupport.microsoftAccount());
        AuthTestSupport.write(store(), plaintext);

        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<AccountStore.AccountSnapshot>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return AccountStore.loadSnapshot();
                }));
            }
            start.countDown();
            String revision = null;
            for (Future<AccountStore.AccountSnapshot> future : futures) {
                AccountStore.AccountSnapshot snapshot = future.get(30, TimeUnit.SECONDS);
                assertEquals(AccountStore.LoadStatus.OK, snapshot.status(), String.valueOf(snapshot.result().message()));
                assertEquals(AuthTestSupport.microsoftAccount(), snapshot.account());
                assertNull(snapshot.result().message());
                assertNotNull(snapshot.revision());
                assertFalse(snapshot.revision().startsWith("file-sha256:"));
                if (revision == null) {
                    revision = snapshot.revision();
                } else {
                    assertEquals(revision, snapshot.revision(), "并发读取只能看到同一次迁移写出的修订");
                }
            }
            assertEquals(1, cipher.protectCalls, "旧明文迁移只应加密写回一次");
            String onDisk = AuthTestSupport.text(store());
            assertTrue(onDisk.contains("\"version\": 2"));
            assertTrue(onDisk.contains("\"protection\": \"dpapi\""));
            assertEquals(revision, revisionOnDisk(store()));
            assertFalse(onDisk.contains(AuthTestSupport.ACCESS));
            assertFalse(onDisk.contains(AuthTestSupport.REFRESH));
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void legacyMigrationFailureKeepsFingerprintAndLaterConditionalSaveSucceeds() throws Exception {
        String plaintext = AuthTestSupport.legacyJson(AuthTestSupport.microsoftAccount());
        AuthTestSupport.write(store(), plaintext);
        byte[] raw = Files.readAllBytes(store());
        String fingerprint = "file-sha256:" + sha256(raw);
        FakeCipher failing = new FakeCipher();
        failing.protectFailure = new AccountStoreException(AccountStoreException.Reason.ENCRYPT_FAILED, "模拟加密失败");
        AccountStore.useCipherForTests(failing);

        AccountStore.AccountSnapshot failed = AccountStore.loadSnapshot();
        assertEquals(AccountStore.LoadStatus.LEGACY_UNPROTECTED, failed.status());
        assertEquals(AuthTestSupport.microsoftAccount(), failed.account());
        assertNotNull(failed.result().message());
        assertTrue(failed.result().message().contains("未能迁移"), failed.result().message());
        assertEquals(fingerprint, failed.revision(), "迁移失败时修订值退回原明文文件指纹（只保存在内存里）");
        assertArrayEquals(raw, Files.readAllBytes(store()), "迁移失败时原明文文件一个字节都不能变");
        assertEquals(1, failing.protectCalls);

        // 只读查询修订值不触发迁移
        assertEquals(fingerprint, AccountStore.currentRevision());
        assertEquals(1, failing.protectCalls);
        assertArrayEquals(raw, Files.readAllBytes(store()));

        // 加密恢复可用后，用旧指纹提交可以把它替换成加密 v2 并生成新修订
        FakeCipher good = new FakeCipher();
        AccountStore.useCipherForTests(good);
        AccountStore.StoredAccount replacement = AuthTestSupport.account("microsoft", "fake-access-new", "fake-refresh-new");
        assertEquals(AccountStore.SaveOutcome.SAVED, AccountStore.saveIfRevision(fingerprint, replacement));
        assertEquals(1, good.protectCalls);
        String newRevision = AccountStore.currentRevision();
        assertNotNull(newRevision);
        assertNotEquals(fingerprint, newRevision);
        assertEquals(newRevision, revisionOnDisk(store()));
        AccountStore.LoadResult after = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, after.status());
        assertEquals(replacement, after.account());
        String onDisk = AuthTestSupport.text(store());
        assertFalse(onDisk.contains(AuthTestSupport.ACCESS));
        assertFalse(onDisk.contains(AuthTestSupport.REFRESH));
        assertFalse(onDisk.contains("fake-access-new"));
        assertFalse(onDisk.contains("fake-refresh-new"));
    }
}
