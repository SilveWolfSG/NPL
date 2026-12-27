package com.yjx.launcher.auth;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.yjx.launcher.AppPaths;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 旧目录 {@code ~/.ylauncher/account.json} 一次性导入的单元测试：只有新目录首次创建、
 * 旧目录存在、尚无新账号且没有退出 / 否决过时才导入；导入成功后加密写入、失败保留待处理标记可重试，
 * 退出或已有新账号后不会重复导入。账号加解密使用测试用假实现，目录全部在临时 user.home 下。
 */
class AccountStoreLegacyImportTest {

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

    private Path store() {
        return AuthTestSupport.newStorePath(home);
    }

    private Path state() {
        return home.resolve(".nullpointer").resolve("account.state.json");
    }

    private Path pendingMarker() {
        return home.resolve(".nullpointer").resolve(".legacy-account-pending");
    }

    private Path legacyDir() {
        return home.resolve(".ylauncher");
    }

    private Path legacyStore() {
        return AuthTestSupport.legacyStorePath(home);
    }

    private static JsonObject readState(Path state) throws IOException {
        return JsonParser.parseString(AuthTestSupport.text(state)).getAsJsonObject();
    }

    @Test
    void firstRunImportEncryptsPlaintextLegacyAccountAndDeletesIdenticalCopy() throws Exception {
        String plaintext = AuthTestSupport.legacyJson(AuthTestSupport.microsoftAccount());
        AuthTestSupport.write(legacyStore(), plaintext);
        AuthTestSupport.write(legacyDir().resolve("config.json"), "{\"legacyConfig\":true}");
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);

        AccountStore.LoadResult first = AccountStore.load();

        assertEquals(AccountStore.LoadStatus.OK, first.status());
        assertNull(first.message(), "一致的旧明文副本清理成功时不应有告警");
        assertEquals(AuthTestSupport.microsoftAccount(), first.account());
        assertEquals(1, cipher.protectCalls);
        assertEquals(0, cipher.unprotectCalls);
        assertTrue(Files.isRegularFile(store()), "旧账号应在新目录里加密落盘");
        String onDisk = AuthTestSupport.text(store());
        assertFalse(onDisk.contains(AuthTestSupport.ACCESS));
        assertFalse(onDisk.contains(AuthTestSupport.REFRESH));
        assertTrue(onDisk.contains("\"version\": 2"));
        assertTrue(onDisk.contains("\"protection\": \"dpapi\""));
        assertTrue(onDisk.contains("\"sealed\""));
        assertTrue(onDisk.contains("\"revision\""));
        assertFalse(Files.exists(legacyStore()), "与导入源完全一致的旧明文副本应在成功后清理");
        assertTrue(Files.isDirectory(legacyDir()), "旧目录本身保留");

        assertFalse(Files.exists(pendingMarker()) || AppPaths.isLegacyAccountImportPending(), "导入完成后消费待导入标记");
        assertTrue(Files.isRegularFile(state()), "应持久化不含凭据的账号状态文件");
        // 账号存储只用锁定位目录，普通非账号配置在之后 AppPaths.configDir() 时仍会补做首次复制
        AppPaths.configDir();
        assertEquals("{\"legacyConfig\":true}",
                Files.readString(home.resolve(".nullpointer").resolve("config.json"), StandardCharsets.UTF_8),
                "锁定位先创建目录后，普通配置首次迁移仍必须执行");
        JsonObject meta = readState(state());
        assertEquals(1, meta.get("version").getAsInt());
        assertEquals(AccountStore.INITIAL_LOGOUT_REVISION, meta.get("logoutRevision").getAsString());
        assertTrue(meta.get("legacyImportDone").getAsBoolean());
        String stateText = AuthTestSupport.text(state());
        assertFalse(stateText.contains(AuthTestSupport.ACCESS));
        assertFalse(stateText.contains(AuthTestSupport.REFRESH));

        // 第二次读取走 v2：不再导入、不再加密写盘
        byte[] afterFirst = AuthTestSupport.bytes(store());
        AccountStore.LoadResult second = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, second.status());
        assertNull(second.message());
        assertEquals(AuthTestSupport.microsoftAccount(), second.account());
        assertEquals(1, cipher.protectCalls, "第二次读取不应重复加密写入");
        assertEquals(1, cipher.unprotectCalls);
        assertArrayEquals(afterFirst, AuthTestSupport.bytes(store()));
    }

    @Test
    void firstRunImportFailureKeepsPendingAndRetriesWhenEncryptionRecovers() throws Exception {
        String plaintext = AuthTestSupport.legacyJson(AuthTestSupport.microsoftAccount());
        AuthTestSupport.write(legacyStore(), plaintext);
        byte[] legacyBefore = AuthTestSupport.bytes(legacyStore());
        FakeCipher failing = new FakeCipher();
        failing.protectFailure = new AccountStoreException(AccountStoreException.Reason.ENCRYPT_FAILED, "模拟加密失败");
        AccountStore.useCipherForTests(failing);

        for (int i = 1; i <= 2; i++) {
            AccountStore.LoadResult result = AccountStore.load();
            assertEquals(AccountStore.LoadStatus.LEGACY_UNPROTECTED, result.status(), "第 " + i + " 次读取");
            assertEquals(AuthTestSupport.microsoftAccount(), result.account());
            assertNotNull(result.message());
            assertTrue(result.message().contains("未能迁移"), result.message());
            assertTrue(result.message().contains("模拟加密失败"), result.message());
            assertFalse(result.message().contains(AuthTestSupport.ACCESS));
            assertFalse(result.message().contains(AuthTestSupport.REFRESH));
            assertFalse(Files.exists(store()), "加密失败时不得写出新账号文件");
            assertArrayEquals(legacyBefore, AuthTestSupport.bytes(legacyStore()), "导入失败不得改动旧数据");
            assertTrue(AppPaths.isLegacyAccountImportPending(), "导入失败不得消费待导入标记");
            assertFalse(Files.exists(state()), "导入未成功不写已完成状态");
            assertEquals(i, failing.protectCalls, "每次读取都应重新尝试导入");
        }

        FakeCipher good = new FakeCipher();
        AccountStore.useCipherForTests(good);
        AccountStore.LoadResult recovered = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, recovered.status());
        assertNull(recovered.message());
        assertEquals(AuthTestSupport.microsoftAccount(), recovered.account());
        assertEquals(1, good.protectCalls);
        assertFalse(Files.exists(legacyStore()));
        assertFalse(AppPaths.isLegacyAccountImportPending());
        assertTrue(readState(state()).get("legacyImportDone").getAsBoolean());
        String onDisk = AuthTestSupport.text(store());
        assertFalse(onDisk.contains(AuthTestSupport.ACCESS));
        assertFalse(onDisk.contains(AuthTestSupport.REFRESH));
        assertTrue(onDisk.contains("\"version\": 2"));
    }

    @Test
    void firstRunImportWriteFailureKeepsPendingAndRetriesOnNextLoad() throws Exception {
        String plaintext = AuthTestSupport.legacyJson(AuthTestSupport.microsoftAccount());
        AuthTestSupport.write(legacyStore(), plaintext);
        byte[] legacyBefore = AuthTestSupport.bytes(legacyStore());
        // 先初始化目录与待处理标记，再用同名的非空目录占住新账号文件路径模拟写入失败
        AppPaths.stateDirForLocks();
        assertTrue(AppPaths.isLegacyAccountImportPending());
        Path obstacle = store();
        Path occupant = obstacle.resolve("keep.txt");
        Files.createDirectories(obstacle);
        Files.writeString(occupant, "keep-me", StandardCharsets.UTF_8);
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        try {
            AccountStore.LoadResult failed = AccountStore.load();
            assertEquals(AccountStore.LoadStatus.LEGACY_UNPROTECTED, failed.status(),
                    "写入失败应返回未加密告警：" + failed.message());
            assertEquals(AuthTestSupport.microsoftAccount(), failed.account());
            assertNotNull(failed.message());
            assertTrue(failed.message().contains("未能迁移"), failed.message());
            assertTrue(failed.message().contains("写入账号文件失败"), failed.message());
            assertFalse(failed.message().contains(AuthTestSupport.ACCESS));
            assertFalse(failed.message().contains(AuthTestSupport.REFRESH));
            assertEquals(1, cipher.protectCalls);
            assertArrayEquals(legacyBefore, AuthTestSupport.bytes(legacyStore()), "写盘失败不得改动旧数据");
            assertTrue(AppPaths.isLegacyAccountImportPending(), "写盘失败不得消费待导入标记");
            assertFalse(Files.exists(state()), "写盘失败不得记录导入完成");
            assertEquals("keep-me", Files.readString(occupant, StandardCharsets.UTF_8));
        } finally {
            Files.deleteIfExists(occupant);
            Files.deleteIfExists(obstacle);
        }

        AccountStore.LoadResult retried = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, retried.status(), String.valueOf(retried.message()));
        assertNull(retried.message());
        assertEquals(AuthTestSupport.microsoftAccount(), retried.account());
        assertEquals(2, cipher.protectCalls, "重试时应再次加密写入");
        assertEquals(0, cipher.unprotectCalls, "重试仍走加密写入，不需要解密");
        assertFalse(Files.exists(legacyStore()), "重试成功后才清理一致的旧明文副本");
        assertFalse(AppPaths.isLegacyAccountImportPending());
        assertTrue(readState(state()).get("legacyImportDone").getAsBoolean());
        String onDisk = AuthTestSupport.text(store());
        assertFalse(onDisk.contains(AuthTestSupport.ACCESS));
        assertTrue(onDisk.contains("\"version\": 2"));
        byte[] encrypted = AuthTestSupport.bytes(store());
        AccountStore.LoadResult third = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, third.status());
        assertEquals(AuthTestSupport.microsoftAccount(), third.account());
        assertEquals(2, cipher.protectCalls, "再次读取不应重新加密");
        assertEquals(1, cipher.unprotectCalls);
        assertArrayEquals(encrypted, AuthTestSupport.bytes(store()));
    }

    @Test
    void firstRunImportStateCleanupFailureDoesNotDuplicateOrOverwriteOnNextLoad() throws Exception {
        String plaintext = AuthTestSupport.legacyJson(AuthTestSupport.microsoftAccount());
        AuthTestSupport.write(legacyStore(), plaintext);
        byte[] legacyBefore = AuthTestSupport.bytes(legacyStore());
        AppPaths.stateDirForLocks();
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        // 状态文件写入通过测试钩子失败：读取阶段状态文件仍视为缺失，只有收尾持久化失败
        AccountStore.useStateWriterForTests((target, content) -> {
            throw new IOException("模拟状态写入失败");
        });
        byte[] importedBytes;
        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, result.status(), "账号文件已加密写出，本次账号可用：" + result.message());
        assertEquals(AuthTestSupport.microsoftAccount(), result.account());
        assertNotNull(result.message());
        assertTrue(result.message().contains("未能记录导入状态"), result.message());
        assertFalse(result.message().contains(AuthTestSupport.ACCESS));
        assertFalse(result.message().contains(AuthTestSupport.REFRESH));
        assertEquals(1, cipher.protectCalls);
        assertTrue(Files.isRegularFile(store()), "账号文件已安全写出");
        importedBytes = AuthTestSupport.bytes(store());
        assertFalse(Files.exists(state()), "状态写入失败时不应留下状态文件");
        assertArrayEquals(legacyBefore, AuthTestSupport.bytes(legacyStore()), "状态记录失败不得删除旧明文数据");
        assertTrue(AppPaths.isLegacyAccountImportPending(), "状态记录失败不得消费待导入标记");

        // 下一次读取（状态仍不可写）：已有新账号，绝不重复导入或覆盖；消费待导入标记后按已保存账号读取
        AccountStore.LoadResult again = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, again.status(), String.valueOf(again.message()));
        assertEquals(AuthTestSupport.microsoftAccount(), again.account());
        assertEquals(1, cipher.protectCalls, "不得重复导入或再次加密");
        assertEquals(1, cipher.unprotectCalls);
        assertArrayEquals(importedBytes, AuthTestSupport.bytes(store()), "已导入账号文件不得被覆盖或重写");
        assertFalse(AppPaths.isLegacyAccountImportPending(), "已有新账号时消费待导入标记");
        assertArrayEquals(legacyBefore, AuthTestSupport.bytes(legacyStore()), "旧数据保留，交给残留提醒");
        assertNotNull(again.message());
        assertTrue(again.message().contains("明文"), again.message());
        assertTrue(again.message().contains("手动删除"), again.message());
        assertFalse(again.message().contains(AuthTestSupport.ACCESS));
        assertFalse(again.message().contains(AuthTestSupport.REFRESH));

        // 写入器恢复后再次读取：仍然不会重复导入，也不会改写已导入账号
        AccountStore.resetStateWriterForTests();
        AccountStore.LoadResult recovered = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, recovered.status(), String.valueOf(recovered.message()));
        assertEquals(AuthTestSupport.microsoftAccount(), recovered.account());
        assertEquals(1, cipher.protectCalls, "恢复后也不得重复导入");
        assertEquals(2, cipher.unprotectCalls);
        assertArrayEquals(importedBytes, AuthTestSupport.bytes(store()), "已导入的账号文件不得被覆盖或重写");
        assertFalse(AppPaths.isLegacyAccountImportPending());
    }

    @Test
    void pendingImportIsVetoedWhenNewAccountAlreadyExists() throws Exception {
        AuthTestSupport.write(legacyStore(), AuthTestSupport.legacyJson(AuthTestSupport.microsoftAccount()));
        byte[] legacyBefore = AuthTestSupport.bytes(legacyStore());
        AppPaths.stateDirForLocks();
        assertTrue(AppPaths.isLegacyAccountImportPending());
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AccountStore.StoredAccount c = new AccountStore.StoredAccount("microsoft", "NewAccountC",
                "33333333333333333333333333333333", "fake-new-c-access", "fake-new-c-refresh", "3",
                AuthTestSupport.ACQUIRED_AT);
        AccountStore.save(c);
        byte[] cBytes = AuthTestSupport.bytes(store());
        assertEquals(1, cipher.protectCalls);

        AccountStore.LoadResult result = AccountStore.load();

        assertEquals(AccountStore.LoadStatus.OK, result.status());
        assertEquals(c, result.account(), "已有新账号时不得被旧账号覆盖");
        assertEquals(1, cipher.protectCalls, "不得对旧账号执行加密导入");
        assertEquals(1, cipher.unprotectCalls);
        assertArrayEquals(cBytes, AuthTestSupport.bytes(store()), "新账号文件字节不得变化");
        assertArrayEquals(legacyBefore, AuthTestSupport.bytes(legacyStore()), "旧账号文件原样保留");
        assertFalse(AppPaths.isLegacyAccountImportPending(), "已有新账号时消费待导入标记");
        assertTrue(readState(state()).get("legacyImportDone").getAsBoolean());
        assertEquals(AccountStore.INITIAL_LOGOUT_REVISION, readState(state()).get("logoutRevision").getAsString());
        assertNotNull(result.message(), "旧目录仍有账号文件时应持续提醒");
        assertTrue(result.message().contains("明文"), result.message());
        assertTrue(result.message().contains("手动删除"), result.message());
        assertTrue(result.message().contains(legacyStore().toString()), result.message());
        assertFalse(result.message().contains(AuthTestSupport.ACCESS));
        assertFalse(result.message().contains("fake-new-c-access"));
    }

    @Test
    void logoutBeforeImportVetoesLegacyAccountEvenIfMarkerCleanupWasMissed() throws Exception {
        AuthTestSupport.write(legacyStore(), AuthTestSupport.legacyJson(AuthTestSupport.microsoftAccount()));
        byte[] legacyBefore = AuthTestSupport.bytes(legacyStore());
        AppPaths.stateDirForLocks();
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);

        AccountStore.clear();
        assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status());
        assertFalse(Files.exists(store()), "退出不得把旧账号复制或导入新目录");
        assertFalse(AppPaths.isLegacyAccountImportPending());
        assertEquals(0, cipher.protectCalls);
        JsonObject meta = readState(state());
        String logoutToken = meta.get("logoutRevision").getAsString();
        assertNotEquals(AccountStore.INITIAL_LOGOUT_REVISION, logoutToken);
        assertTrue(meta.get("legacyImportDone").getAsBoolean());
        assertArrayEquals(legacyBefore, AuthTestSupport.bytes(legacyStore()), "旧账号文件保留，仅提醒手动处理");
        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.MISSING, result.status());
        assertNotNull(result.message());
        assertTrue(result.message().contains("旧版账号目录"), result.message());
        assertTrue(result.message().contains("手动删除"), result.message());
        assertFalse(result.message().contains(AuthTestSupport.ACCESS));
        assertFalse(result.message().contains(AuthTestSupport.REFRESH));
        assertFalse(Files.exists(store()));
        assertEquals(0, cipher.protectCalls);

        // 即使待导入标记因清理失败而残留，持久化的退出标识 / 已完成状态也必须否决导入
        String marker = home.resolve(".nullpointer").resolve(".legacy-account-pending").toString();
        AuthTestSupport.write(Path.of(marker), "");
        assertTrue(AppPaths.isLegacyAccountImportPending());
        AccountStore.LoadResult stillMissing = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.MISSING, stillMissing.status());
        assertFalse(Files.exists(store()), "成功退出后旧账号永远不能回流");
        assertFalse(AppPaths.isLegacyAccountImportPending(), "否决后消费残留标记");
        assertEquals(0, cipher.protectCalls);
        assertEquals(logoutToken, readState(state()).get("logoutRevision").getAsString(), "读取不应改写退出标识");
        assertArrayEquals(legacyBefore, AuthTestSupport.bytes(legacyStore()));

        // 只有初始标识但 legacyImportDone=true（例如导入完成后清理标记失败）同样否决
        Path stateFile = state();
        AuthTestSupport.write(stateFile, "{\"version\":1,\"logoutRevision\":\"initial\",\"legacyImportDone\":true}");
        AuthTestSupport.write(Path.of(marker), "");
        AccountStore.LoadResult doneVeto = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.MISSING, doneVeto.status());
        assertFalse(Files.exists(store()), "已记录导入完成但账号被删时不能再次导入旧账号");
        assertFalse(AppPaths.isLegacyAccountImportPending());
        assertEquals(0, cipher.protectCalls);
        assertArrayEquals(legacyBefore, AuthTestSupport.bytes(legacyStore()));
    }

    @Test
    void existingNewDirectoryWithoutPendingMarkerIsNeverImported() throws Exception {
        // 旧版本遗留的新目录（没有待导入标记）：即使没有账号，也不能从旧目录导入
        Files.createDirectories(home.resolve(".nullpointer"));
        AuthTestSupport.write(legacyStore(), AuthTestSupport.legacyJson(AuthTestSupport.microsoftAccount()));
        byte[] legacyBefore = AuthTestSupport.bytes(legacyStore());
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);

        AccountStore.LoadResult emptyOld = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.MISSING, emptyOld.status());
        assertNull(emptyOld.account());
        assertNotNull(emptyOld.message(), "旧账号文件保留时应提醒");
        assertTrue(emptyOld.message().contains("旧版账号目录"), emptyOld.message());
        assertTrue(emptyOld.message().contains("手动删除"), emptyOld.message());
        assertFalse(Files.exists(store()), "已存在的新目录不会把旧账号导入");
        assertFalse(Files.exists(state()), "没有待导入标记时读取不写状态文件");
        assertEquals(0, cipher.protectCalls);
        assertArrayEquals(legacyBefore, AuthTestSupport.bytes(legacyStore()));

        // 新目录里已有账号 C：旧目录里的旧账号 A 不导入、不覆盖，只提醒
        AccountStore.StoredAccount c = new AccountStore.StoredAccount("microsoft", "NewAccountC",
                "33333333333333333333333333333333", "fake-new-c-access", "fake-new-c-refresh", "3",
                AuthTestSupport.ACQUIRED_AT);
        AccountStore.save(c);
        byte[] cBytes = AuthTestSupport.bytes(store());
        int protectAfterSave = cipher.protectCalls;
        AccountStore.LoadResult withC = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, withC.status());
        assertEquals(c, withC.account());
        assertEquals(protectAfterSave, cipher.protectCalls, "不得对旧账号执行加密导入");
        assertArrayEquals(cBytes, AuthTestSupport.bytes(store()), "C 的字节不得变化");
        assertArrayEquals(legacyBefore, AuthTestSupport.bytes(legacyStore()), "旧账号文件原样保留");
        assertNotNull(withC.message());
        assertTrue(withC.message().contains("旧版账号目录"), withC.message());
        assertTrue(withC.message().contains("手动删除"), withC.message());
        assertFalse(withC.message().contains(AuthTestSupport.ACCESS));
        assertFalse(withC.message().contains("fake-new-c-access"));
    }

    @Test
    void legacyProtectedV2AccountIsCopiedWithoutPlaintextOrRewriting() throws Exception {
        FakeCipher fixture = new FakeCipher();
        JsonObject obj = AuthTestSupport.v2Object(AuthTestSupport.sealedBase64(fixture, AuthTestSupport.defaultTokenJson()));
        obj.addProperty("revision", "legacy-v2-revision");
        String protectedText = AuthTestSupport.GSON.toJson(obj);
        AuthTestSupport.write(legacyStore(), protectedText);
        byte[] legacyBytes = AuthTestSupport.bytes(legacyStore());
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);

        AccountStore.LoadResult result = AccountStore.load();

        assertEquals(AccountStore.LoadStatus.OK, result.status(), String.valueOf(result.message()));
        assertEquals(AuthTestSupport.microsoftAccount(), result.account());
        assertEquals(0, cipher.protectCalls, "已加密的旧账号不应重新加密或引入明文");
        assertEquals(1, cipher.unprotectCalls);
        assertArrayEquals(legacyBytes, AuthTestSupport.bytes(store()), "新目录得到与旧目录相同的密文文件");
        assertTrue(Files.isRegularFile(legacyStore()), "已加密的旧账号副本保持旧版行为，不自动删除");
        assertArrayEquals(legacyBytes, AuthTestSupport.bytes(legacyStore()), "旧目录文件不得被改动");
        assertFalse(AppPaths.isLegacyAccountImportPending());
        assertTrue(readState(state()).get("legacyImportDone").getAsBoolean());
        AccountStore.AccountSnapshot snapshot = AccountStore.loadSnapshot();
        assertEquals("legacy-v2-revision", snapshot.revision());
        assertEquals(AccountStore.LoadStatus.OK, snapshot.status());
        assertNotNull(snapshot.result().message(), "旧目录仍有账号文件时应继续提醒");
        assertTrue(snapshot.result().message().contains("旧版账号目录"), snapshot.result().message());
        assertEquals(0, cipher.protectCalls, "复制已加密的旧账号不需要加密调用");
        assertEquals(2, cipher.unprotectCalls);
    }

    @Test
    void warningOnlyAndRevisionReadDoNotImportOrWriteAccount() throws Exception {
        AuthTestSupport.write(legacyStore(), AuthTestSupport.legacyJson(AuthTestSupport.microsoftAccount()));
        byte[] legacyBefore = AuthTestSupport.bytes(legacyStore());
        Path newDir = home.resolve(".nullpointer");
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);

        String warning = AccountStore.legacyPlaintextWarning();
        assertNotNull(warning);
        assertTrue(warning.contains("旧版账号目录"), warning);
        assertFalse(Files.exists(newDir), "只检查旧副本告警不得创建新目录或触发迁移");

        assertNull(AccountStore.currentRevision(), "只读修订检查不导入旧账号，新目录仍无账号文件");
        assertEquals(0, cipher.protectCalls);
        assertEquals(0, cipher.unprotectCalls);
        assertFalse(Files.exists(store()), "只读修订检查不得写出账号文件");
        assertFalse(Files.exists(state()), "只读修订检查不得写状态文件");
        assertArrayEquals(legacyBefore, AuthTestSupport.bytes(legacyStore()));
        assertEquals(AccountStore.INITIAL_LOGOUT_REVISION, AccountStore.currentStamp().logoutRevision());

        // 之后真正读取时仍按首次迁移规则导入一次
        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, result.status(), String.valueOf(result.message()));
        assertEquals(AuthTestSupport.microsoftAccount(), result.account());
        assertEquals(1, cipher.protectCalls);
        assertTrue(Files.isRegularFile(store()));
    }

    @Test
    void differentLegacyCopyWrittenLaterWarnsWithoutReimport() throws Exception {
        AuthTestSupport.write(legacyStore(), AuthTestSupport.legacyJson(AuthTestSupport.microsoftAccount()));
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        assertEquals(AccountStore.LoadStatus.OK, AccountStore.load().status());
        assertFalse(Files.exists(legacyStore()));
        byte[] importedBytes = AuthTestSupport.bytes(store());

        AccountStore.StoredAccount older = new AccountStore.StoredAccount("microsoft", "OlderPlayer",
                "11111111-1111-1111-1111-111111111111", "older-fake-access", "older-fake-refresh",
                "999", 1600000000000L);
        AuthTestSupport.write(legacyStore(), AuthTestSupport.legacyJson(older));
        byte[] olderBytes = AuthTestSupport.bytes(legacyStore());

        AccountStore.LoadResult result = AccountStore.load();

        assertEquals(AccountStore.LoadStatus.OK, result.status());
        assertEquals(AuthTestSupport.microsoftAccount(), result.account(), "已有导入账号时不得被后来出现的旧文件覆盖");
        assertEquals(1, cipher.protectCalls, "不得再次导入");
        assertEquals(1, cipher.unprotectCalls);
        assertArrayEquals(importedBytes, AuthTestSupport.bytes(store()));
        assertTrue(Files.isRegularFile(legacyStore()), "不同内容的旧副本不得被自动删除");
        assertArrayEquals(olderBytes, AuthTestSupport.bytes(legacyStore()));
        assertNotNull(result.message());
        assertTrue(result.message().contains(legacyStore().toString()), result.message());
        assertTrue(result.message().contains("明文"), result.message());
        assertTrue(result.message().contains("手动删除"), result.message());
        assertFalse(result.message().contains("older-fake-access"));
        assertFalse(result.message().contains("older-fake-refresh"));
        assertFalse(result.message().contains(AuthTestSupport.ACCESS));
    }
}
