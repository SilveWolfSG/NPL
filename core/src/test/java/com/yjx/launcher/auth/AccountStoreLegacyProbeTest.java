package com.yjx.launcher.auth;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 旧目录明文副本存在性检查的三态测试：确认不存在时静默、确认存在时提醒可能仍有明文、
 * 无法确认（权限不足 / 路径不可访问 / 其它 IO 或运行时异常）时给出谨慎的手动检查提示。
 * 通过包内可见的探测钩子模拟失败，不改真实旧目录，也不触碰任何真实用户目录权限。
 */
class AccountStoreLegacyProbeTest {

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
        AccountStore.resetLegacyFileCheckerForTests();
        AccountStore.resetCipherForTests();
        if (previousHome == null) {
            System.clearProperty("user.home");
        } else {
            System.setProperty("user.home", previousHome);
        }
    }

    private Path legacyPath() {
        return AuthTestSupport.legacyStorePath(home);
    }

    private static void assertCautious(String warning, Path legacyPath) {
        assertNotNull(warning, "无法确认旧副本状态时不能静默");
        assertTrue(warning.contains("无法确认旧版账号文件是否存在"), warning);
        assertTrue(warning.contains(legacyPath.toString()), warning);
        assertTrue(warning.contains("请手动检查"), warning);
        assertTrue(warning.contains("明文"), warning);
        assertFalse(warning.contains("仍留有旧账号文件"), "无法确认时不能断言旧文件存在：" + warning);
        assertFalse(warning.contains("可能仍包含旧的明文凭据"), "无法确认时不能断言可能有明文：" + warning);
        assertFalse(warning.contains("older-fake"), warning);
        assertFalse(warning.contains("UnitTestPlayer"), warning);
    }

    @Test
    void confirmedMissingIsSilentInWarningAndLoad() {
        AccountStore.useLegacyFileCheckerForTests(path -> {
            throw new NoSuchFileException(path.toString());
        });

        assertNull(AccountStore.legacyPlaintextWarning(), "确认旧副本不存在时应静默");

        AccountStore.LoadResult missing = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.MISSING, missing.status());
        assertNull(missing.account());
        assertNull(missing.message(), "确认不存在时加载结果不应带任何旧副本告警");
    }

    @Test
    void confirmedPresentWarnsItMayStillContainPlaintextAndMergesIntoLoad() throws Exception {
        Path expected = legacyPath();
        AtomicReference<Path> probed = new AtomicReference<>();
        AccountStore.useLegacyFileCheckerForTests(path -> {
            probed.set(path);
            return true;
        });

        String warning = AccountStore.legacyPlaintextWarning();

        assertEquals(expected, probed.get(), "探测钩子应收到旧目录里的 account.json 路径");
        assertNotNull(warning);
        assertTrue(warning.contains("旧版账号目录（~/.ylauncher）中仍留有旧账号文件"), warning);
        assertTrue(warning.contains(expected.toString()), warning);
        assertTrue(warning.contains("可能仍包含旧的明文凭据"), warning);
        assertTrue(warning.contains("手动删除"), warning);
        assertFalse(warning.contains("older-fake"), warning);

        // 确认存在时 load 的提醒保持不变，并合并进加密账号的读取结果
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AccountStore.save(AuthTestSupport.microsoftAccount());
        AccountStore.LoadResult loaded = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, loaded.status());
        assertEquals(AuthTestSupport.microsoftAccount(), loaded.account());
        assertEquals(warning, loaded.message());
    }

    @Test
    void accessDeniedIsReportedAsUncertainForMissingAndExistingAccount() throws Exception {
        AccountStore.useLegacyFileCheckerForTests(path -> {
            throw new AccessDeniedException(path.toString());
        });

        String warning = AccountStore.legacyPlaintextWarning();
        assertCautious(warning, legacyPath());

        AccountStore.LoadResult missing = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.MISSING, missing.status());
        assertNull(missing.account());
        assertEquals(warning, missing.message(), "主账号不存在时也要带上无法确认的旧副本提醒");

        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AccountStore.save(AuthTestSupport.microsoftAccount());
        AccountStore.LoadResult loaded = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, loaded.status());
        assertEquals(AuthTestSupport.microsoftAccount(), loaded.account());
        assertEquals(warning, loaded.message(), "读取已有加密账号时也要带上无法确认的旧副本提醒");
    }

    @Test
    void otherIoAndRuntimeFailuresAreReportedAsUncertain() {
        Path expected = legacyPath();

        AccountStore.useLegacyFileCheckerForTests(path -> {
            throw new FileSystemException(path.toString(), null, "模拟路径不可访问");
        });
        assertCautious(AccountStore.legacyPlaintextWarning(), expected);

        AccountStore.useLegacyFileCheckerForTests(path -> {
            throw new IOException("模拟磁盘读取错误");
        });
        assertCautious(AccountStore.legacyPlaintextWarning(), expected);

        AccountStore.useLegacyFileCheckerForTests(path -> {
            throw new SecurityException("模拟安全管理器拒绝访问");
        });
        assertCautious(AccountStore.legacyPlaintextWarning(), expected);

        AccountStore.useLegacyFileCheckerForTests(path -> false);
        assertNull(AccountStore.legacyPlaintextWarning(), "明确返回不存在时静默");
    }

    @Test
    void realLegacyPathBlockedByRegularFileIsReportedAsUncertainWithoutTouchingIt() throws Exception {
        // 不用钩子，直接把 ~/.ylauncher 做成普通文件：其下的 account.json 路径无法访问，属于“无法确认”
        Path blocked = home.resolve(".ylauncher");
        Files.writeString(blocked, "not-a-directory", java.nio.charset.StandardCharsets.UTF_8);

        String warning = AccountStore.legacyPlaintextWarning();

        assertCautious(warning, legacyPath());
        assertEquals("not-a-directory", Files.readString(blocked, java.nio.charset.StandardCharsets.UTF_8),
                "只读检查不能改动阻挡路径的文件");
        assertTrue(Files.isRegularFile(blocked));

        AccountStore.LoadResult missing = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.MISSING, missing.status());
        assertNull(missing.account());
        assertCautious(missing.message(), legacyPath());
        assertEquals("not-a-directory", Files.readString(blocked, java.nio.charset.StandardCharsets.UTF_8));
    }
}
