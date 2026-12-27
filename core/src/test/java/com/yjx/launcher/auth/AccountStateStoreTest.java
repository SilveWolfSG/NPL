package com.yjx.launcher.auth;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 不含凭据的账号状态文件（account.state.json）单元测试：跨进程退出标识、组合条件提交、
 * 状态损坏 / 读取失败时的保守行为，以及退出写入失败 / 删除失败时的完成语义。
 * 账号加解密使用测试用假实现，目录全部在临时 user.home 下。
 */
class AccountStateStoreTest {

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
        AccountStore.resetStateWriterForTests();
        AccountStore.resetLegacyFileCheckerForTests();
    }

    @AfterEach
    void tearDown() {
        AccountStore.resetCipherForTests();
        AccountStore.resetStateWriterForTests();
        AccountStore.resetLegacyFileCheckerForTests();
        if (previousHome == null) {
            System.clearProperty("user.home");
        } else {
            System.setProperty("user.home", previousHome);
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    private Path store() {
        return AuthTestSupport.newStorePath(home);
    }

    private Path state() {
        return home.resolve(".nullpointer").resolve("account.state.json");
    }

    private static void writeState(Path state, String content) throws IOException {
        AuthTestSupport.write(state, content);
    }

    private static String stateToken(Path state) throws IOException {
        return JsonParser.parseString(AuthTestSupport.text(state)).getAsJsonObject().get("logoutRevision").getAsString();
    }

    private AccountStore.StoredAccount accountB() {
        return AuthTestSupport.account("microsoft", "fake-access-b", "fake-refresh-b");
    }

    @Test
    void logoutAdvancesPersistentTokenEvenWithoutAccountFile() throws Exception {
        AccountStore.AccountSnapshot initial = AccountStore.loadSnapshot();
        assertEquals(AccountStore.LoadStatus.MISSING, initial.status());
        assertNull(initial.revision());
        assertEquals(AccountStore.INITIAL_LOGOUT_REVISION, initial.logoutRevision(), "没有状态文件时按固定初值兼容");
        assertFalse(Files.exists(store()));
        assertFalse(Files.exists(state()), "只读读取不应凭空写状态文件");

        AccountStore.clear();
        assertFalse(Files.exists(store()), "原本没有账号文件，退出后仍应没有账号文件");
        assertTrue(Files.isRegularFile(state()), "原本无账号时退出也必须写出状态文件");
        String firstText = AuthTestSupport.text(state());
        JsonObject first = JsonParser.parseString(firstText).getAsJsonObject();
        assertEquals(1, first.get("version").getAsInt());
        String firstToken = first.get("logoutRevision").getAsString();
        assertFalse(firstToken.isBlank());
        assertNotEquals(AccountStore.INITIAL_LOGOUT_REVISION, firstToken);
        assertTrue(first.get("legacyImportDone").getAsBoolean());
        assertFalse(firstText.contains(AuthTestSupport.ACCESS));
        assertFalse(firstText.contains(AuthTestSupport.REFRESH));
        assertFalse(firstText.toLowerCase().contains("token\""), "状态文件只保存退出标识，不保存任何令牌");

        AccountStore.AccountSnapshot afterFirst = AccountStore.loadSnapshot();
        assertEquals(AccountStore.LoadStatus.MISSING, afterFirst.status());
        assertNull(afterFirst.revision());
        assertEquals(firstToken, afterFirst.logoutRevision());
        assertNull(afterFirst.result().message());
        assertEquals(new AccountStore.AccountStamp(null, firstToken), AccountStore.currentStamp());

        AccountStore.clear();
        String secondToken = stateToken(state());
        assertNotEquals(firstToken, secondToken, "每次成功退出都必须换新的退出标识");
        assertEquals(secondToken, AccountStore.loadSnapshot().logoutRevision());
        assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.loadSnapshot().status());
    }

    @Test
    void conditionalSaveComparesRevisionAndLogoutRevision() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AccountStore.AccountSnapshot missing = AccountStore.loadSnapshot();
        assertEquals(AccountStore.INITIAL_LOGOUT_REVISION, missing.logoutRevision());

        // 初次登录：修订为 null + 初始退出标识同时匹配才保存
        assertEquals(AccountStore.SaveOutcome.STALE,
                AccountStore.saveIfRevision(null, "another-token", AuthTestSupport.microsoftAccount()));
        assertFalse(Files.exists(store()));
        assertEquals(0, cipher.protectCalls);
        assertEquals(AccountStore.SaveOutcome.SAVED,
                AccountStore.saveIfRevision(null, missing.logoutRevision(), AuthTestSupport.microsoftAccount()));
        String revisionAfterFirst = AccountStore.currentRevision();
        assertNotNull(revisionAfterFirst);
        assertEquals(1, cipher.protectCalls);

        // 修订或退出标识任意一个不匹配都不写盘
        assertEquals(AccountStore.SaveOutcome.STALE,
                AccountStore.saveIfRevision(revisionAfterFirst, "another-token", accountB()));
        assertEquals(AccountStore.SaveOutcome.STALE,
                AccountStore.saveIfRevision("another-revision", missing.logoutRevision(), accountB()));
        assertEquals(AccountStore.SaveOutcome.STALE,
                AccountStore.saveIfRevision(revisionAfterFirst, null, accountB()));
        assertEquals(1, cipher.protectCalls);
        assertEquals(AuthTestSupport.microsoftAccount(), AccountStore.load().account());

        // 成功退出后修订回到 null，但退出标识已经变化：拿着旧标识的旧登录被拒绝
        AccountStore.clear();
        String tokenAfterLogout = AccountStore.loadSnapshot().logoutRevision();
        assertNotEquals(missing.logoutRevision(), tokenAfterLogout);
        assertEquals(AccountStore.SaveOutcome.STALE,
                AccountStore.saveIfRevision(null, missing.logoutRevision(), AuthTestSupport.microsoftAccount()),
                "原本无账号的旧登录跨过退出后仍必须失效");
        assertFalse(Files.exists(store()), "旧登录不得重新写出账号文件");
        assertEquals(1, cipher.protectCalls);

        // 退出后全新发起的登录读到新标识，可以正常提交
        assertEquals(AccountStore.SaveOutcome.SAVED,
                AccountStore.saveIfRevision(null, tokenAfterLogout, accountB()));
        assertEquals(2, cipher.protectCalls);
        AccountStore.StoredAccount saved = AccountStore.load().account();
        assertNotNull(saved);
        assertEquals("fake-access-b", saved.accessToken());
        assertEquals("fake-refresh-b", saved.refreshToken());
    }

    @Test
    void stateFileAbsentUsesFixedInitialTokenForOldDirectories() throws Exception {
        FakeCipher cipher = new FakeCipher();
        String oldV2 = AuthTestSupport.v2Json(cipher, AuthTestSupport.defaultTokenJson());
        AuthTestSupport.write(store(), oldV2);
        AccountStore.useCipherForTests(cipher);

        AccountStore.AccountSnapshot snapshot = AccountStore.loadSnapshot();
        assertEquals(AccountStore.LoadStatus.OK, snapshot.status(), String.valueOf(snapshot.result().message()));
        assertEquals(AccountStore.INITIAL_LOGOUT_REVISION, snapshot.logoutRevision());
        assertEquals(AccountStore.INITIAL_LOGOUT_REVISION, AccountStore.currentStamp().logoutRevision());
        assertFalse(Files.exists(state()), "读取旧目录不应凭写入状态文件");

        // 旧目录按初始标识兼容，带退出标识的条件提交仍可正常工作
        String rev = snapshot.revision();
        assertNotNull(rev);
        assertEquals(AccountStore.SaveOutcome.SAVED,
                AccountStore.saveIfRevision(rev, AccountStore.INITIAL_LOGOUT_REVISION, accountB()));
        AccountStore.StoredAccount after = AccountStore.load().account();
        assertNotNull(after);
        assertEquals("fake-access-b", after.accessToken());
        assertEquals(AccountStore.INITIAL_LOGOUT_REVISION, AccountStore.loadSnapshot().logoutRevision());
    }

    @Test
    void corruptStateFileBlocksLoadsAndCannotBeMatchedOrOverwritten() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AccountStore.save(AuthTestSupport.microsoftAccount());
        byte[] accountBefore = AuthTestSupport.bytes(store());
        String broken = "{broken-state";
        writeState(state(), broken);
        byte[] stateBefore = AuthTestSupport.bytes(state());

        AccountStore.AccountSnapshot snapshot = AccountStore.loadSnapshot();
        assertEquals(AccountStore.LoadStatus.CORRUPT, snapshot.status(), "状态文件损坏不能当成默认值放行");
        assertNull(snapshot.account());
        assertNotNull(snapshot.result().message());
        assertTrue(snapshot.result().message().contains("状态文件"), snapshot.result().message());
        assertTrue(snapshot.revision().startsWith("unreadable:"), snapshot.revision());
        assertTrue(snapshot.logoutRevision().startsWith("unreadable:"), snapshot.logoutRevision());
        assertFalse(snapshot.result().message().contains(AuthTestSupport.ACCESS));
        assertFalse(snapshot.result().message().contains(AuthTestSupport.REFRESH));
        assertArrayEquals(stateBefore, AuthTestSupport.bytes(state()), "读取失败不得覆盖损坏的状态文件");

        assertNull(AccountStore.loadAccount());
        String firstRevision = AccountStore.currentRevision();
        String secondRevision = AccountStore.currentRevision();
        assertTrue(firstRevision.startsWith("unreadable:"));
        assertNotEquals(firstRevision, secondRevision, "读不了状态时修订值也不可匹配");
        AccountStore.AccountStamp stamp = AccountStore.currentStamp();
        assertTrue(stamp.revision().startsWith("unreadable:"));
        assertTrue(stamp.logoutRevision().startsWith("unreadable:"));

        int protectBefore = cipher.protectCalls;
        assertEquals(AccountStore.SaveOutcome.STALE,
                AccountStore.saveIfRevision(snapshot.revision(), snapshot.logoutRevision(), accountB()));
        assertEquals(AccountStore.SaveOutcome.STALE,
                AccountStore.saveIfRevision(snapshot.revision(), AccountStore.INITIAL_LOGOUT_REVISION, accountB()));
        assertEquals(AccountStore.SaveOutcome.STALE, AccountStore.saveIfRevision(secondRevision, accountB()));
        assertEquals(protectBefore, cipher.protectCalls, "状态损坏时不应加密或写入新账号");
        assertArrayEquals(accountBefore, AuthTestSupport.bytes(store()), "状态损坏时不得覆盖账号文件");
        assertArrayEquals(stateBefore, AuthTestSupport.bytes(state()), "状态损坏时不得覆盖状态文件");

        // 成功退出可以写入新有效状态文件恢复（若写入可成功），同时清掉账号文件
        AccountStore.clear();
        assertFalse(Files.exists(store()));
        JsonObject recovered = JsonParser.parseString(AuthTestSupport.text(state())).getAsJsonObject();
        assertEquals(1, recovered.get("version").getAsInt());
        String recoveredToken = recovered.get("logoutRevision").getAsString();
        assertNotEquals(AccountStore.INITIAL_LOGOUT_REVISION, recoveredToken);
        assertTrue(recovered.get("legacyImportDone").getAsBoolean());
        AccountStore.AccountSnapshot afterRecover = AccountStore.loadSnapshot();
        assertEquals(AccountStore.LoadStatus.MISSING, afterRecover.status());
        assertEquals(recoveredToken, afterRecover.logoutRevision());
        assertEquals(AccountStore.SaveOutcome.SAVED,
                AccountStore.saveIfRevision(null, recoveredToken, AuthTestSupport.microsoftAccount()));
        assertEquals(AuthTestSupport.microsoftAccount(), AccountStore.load().account());
    }

    @Test
    void invalidStateFieldsAreTreatedAsCorruptAndNotRewrittenByReads() throws Exception {
        AccountStore.useCipherForTests(new FakeCipher());
        String[] invalid = {
                "[]",
                "{}",
                "{\"logoutRevision\":\"abc\",\"legacyImportDone\":false}",
                "{\"version\":2,\"logoutRevision\":\"abc\",\"legacyImportDone\":false}",
                "{\"version\":\"1\",\"logoutRevision\":\"abc\",\"legacyImportDone\":false}",
                "{\"version\":1.5,\"logoutRevision\":\"abc\",\"legacyImportDone\":false}",
                "{\"version\":1,\"legacyImportDone\":false}",
                "{\"version\":1,\"logoutRevision\":\"   \",\"legacyImportDone\":false}",
                "{\"version\":1,\"logoutRevision\":123,\"legacyImportDone\":false}",
                "{\"version\":1,\"logoutRevision\":\"abc\"}",
                "{\"version\":1,\"logoutRevision\":\"abc\",\"legacyImportDone\":\"yes\"}"
        };
        for (String bad : invalid) {
            writeState(state(), bad);
            byte[] before = AuthTestSupport.bytes(state());
            AccountStore.AccountSnapshot snapshot = AccountStore.loadSnapshot();
            assertTrue(snapshot.status() == AccountStore.LoadStatus.CORRUPT
                            || snapshot.status() == AccountStore.LoadStatus.UNSUPPORTED_FORMAT,
                    "非法状态文件应保守报错：" + bad + " -> " + snapshot.status());
            assertNull(snapshot.account(), bad);
            assertNotNull(snapshot.result().message(), bad);
            assertTrue(snapshot.logoutRevision().startsWith("unreadable:"), bad + " -> " + snapshot.logoutRevision());
            assertArrayEquals(before, AuthTestSupport.bytes(state()), "读取不得改写非法状态文件：" + bad);
            assertEquals(AccountStore.SaveOutcome.STALE,
                    AccountStore.saveIfRevision(null, AccountStore.INITIAL_LOGOUT_REVISION,
                            AuthTestSupport.microsoftAccount()), bad);
            assertFalse(Files.exists(store()), bad);
        }
    }

    @Test
    void unreadableStatePathBlocksLoginAndLogoutKeepsAccountUntouched() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AccountStore.save(AuthTestSupport.microsoftAccount());
        byte[] accountBefore = AuthTestSupport.bytes(store());
        int protectBefore = cipher.protectCalls;

        // 状态文件路径被同名的非空目录占住：读取失败、写入失败，用于模拟状态文件不可读写
        Path obstacle = state();
        Path occupant = obstacle.resolve("keep.txt");
        Files.createDirectories(obstacle);
        Files.writeString(occupant, "keep-me", StandardCharsets.UTF_8);
        try {
            AccountStore.AccountSnapshot snapshot = AccountStore.loadSnapshot();
            assertEquals(AccountStore.LoadStatus.READ_FAILED, snapshot.status());
            assertNull(snapshot.account());
            assertNotNull(snapshot.result().message());
            assertTrue(snapshot.revision().startsWith("unreadable:"));
            assertTrue(snapshot.logoutRevision().startsWith("unreadable:"));
            assertEquals(AccountStore.SaveOutcome.STALE,
                    AccountStore.saveIfRevision(snapshot.revision(), snapshot.logoutRevision(), accountB()));
            assertEquals(protectBefore, cipher.protectCalls);
            assertArrayEquals(accountBefore, AuthTestSupport.bytes(store()));

            AccountStoreException failed = assertThrows(AccountStoreException.class, AccountStore::clear);
            assertEquals(AccountStoreException.Reason.CLEAR_FAILED, failed.reason());
            assertEquals(AccountStore.STATE_WRITE_FAILED_MESSAGE, failed.getMessage());
            assertNotNull(failed.getCause(), "应保留原始 IO 异常");
            assertTrue(failed.getCause() instanceof IOException);
            assertFalse(failed.getMessage().contains(AuthTestSupport.ACCESS));
            assertFalse(failed.getMessage().contains(AuthTestSupport.REFRESH));
            assertArrayEquals(accountBefore, AuthTestSupport.bytes(store()), "状态写入失败时不得删除或改动账号文件");
            assertTrue(Files.isRegularFile(store()));
            assertEquals("keep-me", Files.readString(occupant, StandardCharsets.UTF_8));
            assertEquals(AccountStore.LoadStatus.READ_FAILED, AccountStore.load().status());
        } finally {
            Files.deleteIfExists(occupant);
            Files.deleteIfExists(obstacle);
        }

        // 障碍排除后退出成功：账号删除、状态文件有效
        AccountStore.clear();
        assertFalse(Files.exists(store()));
        JsonObject state = JsonParser.parseString(AuthTestSupport.text(state())).getAsJsonObject();
        assertTrue(state.get("legacyImportDone").getAsBoolean());
        assertNotEquals(AccountStore.INITIAL_LOGOUT_REVISION, state.get("logoutRevision").getAsString());
        assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status());
    }

    @Test
    void logoutStateWriteFailureWithoutAnyAccountStillReportsFailure() throws Exception {
        Path obstacle = state();
        Path occupant = obstacle.resolve("keep.txt");
        Files.createDirectories(obstacle);
        Files.writeString(occupant, "keep-me", StandardCharsets.UTF_8);
        try {
            assertFalse(Files.exists(store()));
            AccountStoreException failed = assertThrows(AccountStoreException.class, AccountStore::clear);
            assertEquals(AccountStoreException.Reason.CLEAR_FAILED, failed.reason());
            assertEquals(AccountStore.STATE_WRITE_FAILED_MESSAGE, failed.getMessage());
            assertFalse(failed.getMessage().contains(AuthTestSupport.ACCESS));
            assertFalse(Files.exists(store()), "原本无账号时退出失败也应保持无账号");
            assertEquals("keep-me", Files.readString(occupant, StandardCharsets.UTF_8));
        } finally {
            Files.deleteIfExists(occupant);
            Files.deleteIfExists(obstacle);
        }
        // 障碍排除后重新退出成功并写出有效状态
        AccountStore.clear();
        assertFalse(Files.exists(store()));
        assertTrue(Files.isRegularFile(state()));
        AccountStore.AccountSnapshot snapshot = AccountStore.loadSnapshot();
        assertEquals(AccountStore.LoadStatus.MISSING, snapshot.status());
        assertFalse(snapshot.logoutRevision().startsWith("unreadable:"));
        assertNotEquals(AccountStore.INITIAL_LOGOUT_REVISION, snapshot.logoutRevision());
    }

    @Test
    void logoutStateWriteFailureKeepsExistingStateAndAccountWhenWriterThrows() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AccountStore.save(AuthTestSupport.microsoftAccount());
        AccountStore.clear();
        assertFalse(Files.exists(store()));
        String tokenAfterFirstLogout = stateToken(state());
        byte[] stateBefore = AuthTestSupport.bytes(state());

        // 重新保存账号，此时状态文件有效且可读
        AccountStore.save(AuthTestSupport.microsoftAccount());
        AccountStore.AccountSnapshot before = AccountStore.loadSnapshot();
        assertEquals(AccountStore.LoadStatus.OK, before.status());
        assertEquals(tokenAfterFirstLogout, before.logoutRevision());
        String revisionBefore = before.revision();
        byte[] accountBefore = AuthTestSupport.bytes(store());
        int protectBefore = cipher.protectCalls;

        AccountStore.useStateWriterForTests((target, content) -> {
            throw new IOException("模拟状态写入失败");
        });
        AccountStoreException failed = assertThrows(AccountStoreException.class, AccountStore::clear);
        assertEquals(AccountStoreException.Reason.CLEAR_FAILED, failed.reason());
        assertEquals(AccountStore.STATE_WRITE_FAILED_MESSAGE, failed.getMessage());
        assertNotNull(failed.getCause());
        assertTrue(failed.getCause() instanceof IOException);
        assertFalse(failed.getMessage().contains(AuthTestSupport.ACCESS));
        assertFalse(failed.getMessage().contains(AuthTestSupport.REFRESH));

        // 状态写入失败：账号文件、状态文件都原样保留，没有部分完成
        assertTrue(Files.isRegularFile(store()), "状态写入失败不得删除账号文件");
        assertArrayEquals(accountBefore, AuthTestSupport.bytes(store()));
        assertArrayEquals(stateBefore, AuthTestSupport.bytes(state()), "失败时不得改写原有状态文件");
        AccountStore.AccountSnapshot afterFailed = AccountStore.loadSnapshot();
        assertEquals(AccountStore.LoadStatus.OK, afterFailed.status());
        assertEquals(AuthTestSupport.microsoftAccount(), afterFailed.account());
        assertEquals(tokenAfterFirstLogout, afterFailed.logoutRevision());
        assertEquals(revisionBefore, afterFailed.revision());
        assertEquals(protectBefore, cipher.protectCalls);

        // 写入恢复后重新退出成功，标识再次推进
        AccountStore.resetStateWriterForTests();
        AccountStore.clear();
        assertFalse(Files.exists(store()));
        String tokenAfterSecondLogout = stateToken(state());
        assertNotEquals(tokenAfterFirstLogout, tokenAfterSecondLogout);
        AccountStore.AccountSnapshot finalSnapshot = AccountStore.loadSnapshot();
        assertEquals(AccountStore.LoadStatus.MISSING, finalSnapshot.status());
        assertEquals(tokenAfterSecondLogout, finalSnapshot.logoutRevision());
        assertEquals(AccountStore.SaveOutcome.STALE,
                AccountStore.saveIfRevision(revisionBefore, tokenAfterFirstLogout, accountB()),
                "退出前开始的旧登录 / 刷新不得在退出后写回");
        assertFalse(Files.exists(store()));
        assertEquals(AccountStore.SaveOutcome.SAVED,
                AccountStore.saveIfRevision(null, tokenAfterSecondLogout, accountB()));
    }

    @Test
    void deleteFailureAfterTokenPersistedStillThrowsAndInvalidatesOldToken() throws Exception {
        if (!isWindows()) {
            Assumptions.assumeTrue(false, "用 Windows 只读属性可靠模拟删除失败，仅在 Windows 上运行");
        }
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AccountStore.save(AuthTestSupport.microsoftAccount());
        AccountStore.AccountSnapshot before = AccountStore.loadSnapshot();
        assertEquals(AccountStore.LoadStatus.OK, before.status());
        String oldRevision = before.revision();
        String oldToken = before.logoutRevision();
        Path file = store();
        byte[] accountBefore = AuthTestSupport.bytes(file);
        DosFileAttributeView view = Files.getFileAttributeView(file, DosFileAttributeView.class);
        assertNotNull(view);
        view.setReadOnly(true);
        String newToken;
        try {
            AccountStoreException ex = assertThrows(AccountStoreException.class, AccountStore::clear);
            assertEquals(AccountStoreException.Reason.CLEAR_FAILED, ex.reason());
            assertEquals("删除账号文件失败（可能被占用或只读），已保存的登录凭据仍在，请重试或检查文件权限", ex.getMessage());
            assertTrue(Files.isRegularFile(file), "账号文件删除失败后应仍在");
            assertArrayEquals(accountBefore, AuthTestSupport.bytes(file), "删除失败时原账号文件内容不能被改动");

            // 退出标识已经先行推进：这是失败但保守撤销生效的状态
            JsonObject state = JsonParser.parseString(AuthTestSupport.text(state())).getAsJsonObject();
            newToken = state.get("logoutRevision").getAsString();
            assertNotEquals(oldToken, newToken, "删除失败时退出标识也已推进，旧请求必须失效");
            assertNotEquals(AccountStore.INITIAL_LOGOUT_REVISION, newToken);
            assertTrue(state.get("legacyImportDone").getAsBoolean());

            AccountStore.AccountSnapshot during = AccountStore.loadSnapshot();
            assertEquals(AccountStore.LoadStatus.OK, during.status(), "账号文件保留且仍可读");
            assertEquals(AuthTestSupport.microsoftAccount(), during.account());
            assertEquals(oldRevision, during.revision());
            assertEquals(newToken, during.logoutRevision());

            int protectBefore = cipher.protectCalls;
            assertEquals(AccountStore.SaveOutcome.STALE,
                    AccountStore.saveIfRevision(oldRevision, oldToken, accountB()),
                    "退出前开始的旧登录 / 刷新不得再写回");
            assertEquals(protectBefore, cipher.protectCalls);
            assertArrayEquals(accountBefore, AuthTestSupport.bytes(file));
        } finally {
            view.setReadOnly(false);
        }

        // 删除障碍排除后，本进程 / 其他进程新发起的登录按当前账号修订 + 新标识正常提交
        assertEquals(AccountStore.SaveOutcome.SAVED,
                AccountStore.saveIfRevision(oldRevision, newToken, accountB()));
        AccountStore.StoredAccount after = AccountStore.load().account();
        assertNotNull(after);
        assertEquals("fake-access-b", after.accessToken());
        assertEquals("fake-refresh-b", after.refreshToken());
        assertEquals(newToken, AccountStore.loadSnapshot().logoutRevision());

        // 之后正常退出成功
        AccountStore.clear();
        assertFalse(Files.exists(file));
        assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status());
        assertNotEquals(newToken, AccountStore.loadSnapshot().logoutRevision());
    }
}
