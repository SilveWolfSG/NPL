package com.yjx.launcher.cli;

import com.yjx.launcher.auth.AccountStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CLI 账号命令的告警输出测试：所有 user.home / 游戏目录都在 @TempDir 下，账号数据全是虚构值。
 */
class MainAccountTest {

    private static final String UUID_NEW = "33333333333333333333333333333333";
    private static final String UUID_OLD = "11111111111111111111111111111111";
    private static final String NEW_ACCESS = "fake-new-access-marker-for-cli-test";
    private static final String NEW_REFRESH = "fake-new-refresh-marker-for-cli-test";
    private static final String OLD_ACCESS = "fake-old-access-marker-for-cli-test";
    private static final String OLD_REFRESH = "fake-old-refresh-marker-for-cli-test";

    @TempDir
    Path tempDir;

    private String previousHome;
    private Path home;
    private Path gameDir;
    private PrintStream originalOut;
    private PrintStream originalErr;

    @BeforeEach
    void setUp() throws IOException {
        previousHome = System.getProperty("user.home");
        home = tempDir.resolve("home");
        Files.createDirectories(home);
        System.setProperty("user.home", home.toString());
        gameDir = tempDir.resolve("game");
        Files.createDirectories(gameDir);
        originalOut = System.out;
        originalErr = System.err;
    }

    @AfterEach
    void tearDown() {
        System.setOut(originalOut);
        System.setErr(originalErr);
        if (previousHome == null) {
            System.clearProperty("user.home");
        } else {
            System.setProperty("user.home", previousHome);
        }
    }

    private record CliResult(String out, String err) {
    }

    /** 调用真实的 Main.main（成功路径不会 System.exit），分别捕获 stdout / stderr。 */
    private CliResult runMain(String... args) {
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        System.setOut(out);
        System.setErr(err);
        try {
            Main.main(args);
            out.flush();
            err.flush();
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
            out.close();
            err.close();
        }
        return new CliResult(outBytes.toString(StandardCharsets.UTF_8), errBytes.toString(StandardCharsets.UTF_8));
    }

    private Path newStore() {
        return home.resolve(".nullpointer").resolve("account.json");
    }

    private Path legacyStore() {
        return home.resolve(".ylauncher").resolve("account.json");
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static AccountStore.StoredAccount newAccount() {
        return new AccountStore.StoredAccount("microsoft", "SampleNew", UUID_NEW,
                NEW_ACCESS, NEW_REFRESH, "3", 1700000000000L);
    }

    private static String olderPlaintext() {
        return """
                {
                  "type": "microsoft",
                  "name": "OlderSample",
                  "uuid": "%s",
                  "accessToken": "%s",
                  "refreshToken": "%s",
                  "xuid": "1",
                  "acquiredAtMillis": 1600000000000
                }
                """.formatted(UUID_OLD, OLD_ACCESS, OLD_REFRESH);
    }

    private static String newPlaintext() {
        return """
                {
                  "type": "microsoft",
                  "name": "SampleNew",
                  "uuid": "%s",
                  "accessToken": "%s",
                  "refreshToken": "%s",
                  "xuid": "3",
                  "acquiredAtMillis": 1700000000000
                }
                """.formatted(UUID_NEW, NEW_ACCESS, NEW_REFRESH);
    }

    private static void assertNoFakeMarkers(String text, String where) {
        for (String marker : new String[]{NEW_ACCESS, NEW_REFRESH, OLD_ACCESS, OLD_REFRESH}) {
            assertFalse(text.contains(marker), where + " 不能出现凭据标记 " + marker + "：" + text);
        }
    }

    @Test
    void accountMigratesPlaintextAndWarnsAboutDifferentLegacyCopyOnStderr() throws Exception {
        write(newStore(), newPlaintext());
        write(legacyStore(), olderPlaintext());
        byte[] legacyBefore = Files.readAllBytes(legacyStore());

        CliResult result = runMain("account", "--dir", gameDir.toString());

        assertTrue(result.out().contains("已登录: SampleNew"), result.out());
        assertTrue(result.out().contains("uuid=" + UUID_NEW), result.out());
        assertTrue(result.err().contains("警告"), "首次读取触发迁移并发现不同内容的旧副本，必须告警：" + result.err());
        assertTrue(result.err().contains("内容不同"), result.err());
        assertTrue(result.err().contains("未自动删除"), result.err());
        assertTrue(result.err().contains(legacyStore().toString()), result.err());
        assertNoFakeMarkers(result.out(), "stdout");
        assertNoFakeMarkers(result.err(), "stderr");

        String onDisk = Files.readString(newStore(), StandardCharsets.UTF_8);
        assertTrue(onDisk.contains("\"version\": 2"), "新目录账号文件应已迁移为 v2 密文");
        assertTrue(onDisk.contains("\"protection\": \"dpapi\""), onDisk);
        assertFalse(onDisk.contains(NEW_ACCESS), "迁移后新账号文件不应留有明文令牌");
        assertFalse(onDisk.contains(NEW_REFRESH), "迁移后新账号文件不应留有明文令牌");
        assertTrue(Files.isRegularFile(legacyStore()), "内容不同的旧副本必须保留，不能自动删除");
        assertArrayEquals(legacyBefore, Files.readAllBytes(legacyStore()), "旧副本内容不能被改动");
    }

    @Test
    void accountKeepsWarningOnEveryReadUntilLegacyCopyIsManuallyDeleted() throws Exception {
        AccountStore.save(newAccount());
        write(legacyStore(), olderPlaintext());
        byte[] legacyBefore = Files.readAllBytes(legacyStore());
        byte[] encryptedBefore = Files.readAllBytes(newStore());

        for (int i = 1; i <= 2; i++) {
            CliResult result = runMain("account", "--dir", gameDir.toString());
            assertTrue(result.out().contains("已登录: SampleNew"), result.out());
            assertTrue(result.err().contains("警告"), "第 " + i + " 次 account 仍应提示旧目录残留：" + result.err());
            assertTrue(result.err().contains(legacyStore().toString()), result.err());
            assertTrue(result.err().contains("明文"), result.err());
            assertTrue(result.err().contains("手动删除"), result.err());
            assertFalse(result.err().contains("内容不同"), "读取已有 v2 时走通用残留提醒：" + result.err());
            assertNoFakeMarkers(result.out(), "stdout");
            assertNoFakeMarkers(result.err(), "stderr");
            assertArrayEquals(encryptedBefore, Files.readAllBytes(newStore()), "读取 v2 不应改写加密账号文件");
            assertArrayEquals(legacyBefore, Files.readAllBytes(legacyStore()), "旧副本不能被自动删除或改动");
        }

        // 用户手动处理掉旧副本后，告警消失
        Files.delete(legacyStore());
        CliResult clean = runMain("account", "--dir", gameDir.toString());
        assertTrue(clean.out().contains("已登录: SampleNew"), clean.out());
        assertEquals("", clean.err().trim(), "旧副本不存在时 stderr 不应有告警：" + clean.err());
    }

    @Test
    void logoutWarnsWhileDifferentLegacyCopyRemainsAndAccountStillWarnsAfterLogout() throws Exception {
        AccountStore.save(newAccount());
        write(legacyStore(), olderPlaintext());
        byte[] legacyBefore = Files.readAllBytes(legacyStore());

        CliResult logout = runMain("logout", "--dir", gameDir.toString());

        assertTrue(logout.out().contains("已退出正版账号"), logout.out());
        assertTrue(logout.err().contains("警告"), "退出登录后旧目录明文副本仍在，必须提示：" + logout.err());
        assertTrue(logout.err().contains(legacyStore().toString()), logout.err());
        assertTrue(logout.err().contains("明文"), logout.err());
        assertTrue(logout.err().contains("手动删除"), logout.err());
        assertFalse(logout.err().contains("内容不同"), logout.err());
        assertNoFakeMarkers(logout.out(), "logout stdout");
        assertNoFakeMarkers(logout.err(), "logout stderr");
        assertFalse(Files.exists(newStore()), "logout 应删除主账号文件");
        assertTrue(Files.isRegularFile(legacyStore()), "logout 不能删除旧目录明文副本");
        assertArrayEquals(legacyBefore, Files.readAllBytes(legacyStore()), "logout 不能改动旧副本");

        CliResult accountAfterLogout = runMain("account", "--dir", gameDir.toString());
        assertTrue(accountAfterLogout.out().contains("尚未登录正版账号"), accountAfterLogout.out());
        assertTrue(accountAfterLogout.err().contains("警告"), accountAfterLogout.err());
        assertTrue(accountAfterLogout.err().contains(legacyStore().toString()), accountAfterLogout.err());
        assertTrue(accountAfterLogout.err().contains("明文"), accountAfterLogout.err());
        assertTrue(accountAfterLogout.err().contains("手动删除"), accountAfterLogout.err());
        assertNoFakeMarkers(accountAfterLogout.out(), "account stdout");
        assertNoFakeMarkers(accountAfterLogout.err(), "account stderr");
        assertFalse(Files.exists(newStore()));
        assertArrayEquals(legacyBefore, Files.readAllBytes(legacyStore()));
    }

    @Test
    void logoutWithoutLegacyCopyStaysSilentOnStderr() throws Exception {
        AccountStore.save(newAccount());

        CliResult logout = runMain("logout", "--dir", gameDir.toString());

        assertTrue(logout.out().contains("已退出正版账号"), logout.out());
        assertEquals("", logout.err().trim(), "没有旧副本时 logout 不应输出告警：" + logout.err());
        assertFalse(Files.exists(newStore()));
    }

    @Test
    void accountMergesCorruptReasonWithLegacyWarningOnStderr() throws Exception {
        write(newStore(), "{broken-json");
        write(legacyStore(), olderPlaintext());
        byte[] legacyBefore = Files.readAllBytes(legacyStore());

        CliResult result = runMain("account", "--dir", gameDir.toString());

        assertTrue(result.out().contains("尚未登录正版账号"), result.out());
        assertTrue(result.err().contains("警告"), result.err());
        assertTrue(result.err().contains("损坏"), "主账号文件损坏的原因不能丢：" + result.err());
        assertTrue(result.err().contains(legacyStore().toString()), result.err());
        assertTrue(result.err().lines().count() >= 2, "损坏原因与旧副本残留提醒应分别输出：" + result.err());
        assertNoFakeMarkers(result.out(), "stdout");
        assertNoFakeMarkers(result.err(), "stderr");
        assertTrue(Files.isRegularFile(legacyStore()));
        assertArrayEquals(legacyBefore, Files.readAllBytes(legacyStore()), "读取失败时也不能动旧副本");
        assertEquals("{broken-json", Files.readString(newStore(), StandardCharsets.UTF_8));
    }

    @Test
    void legacyPathThatCannotBeCheckedWarnsCautiouslyAcrossAccountLogoutAccount() throws Exception {
        // 把 ~/.ylauncher 做成普通文件：旧目录里的 account.json 路径无法访问，属于“无法确认是否存在”
        Path blocked = home.resolve(".ylauncher");
        Files.writeString(blocked, "not-a-directory", StandardCharsets.UTF_8);
        AccountStore.save(newAccount());
        byte[] encryptedBefore = Files.readAllBytes(newStore());

        CliResult account = runMain("account", "--dir", gameDir.toString());
        assertTrue(account.out().contains("已登录: SampleNew"), account.out());
        assertCautiousLegacyWarning(account.err(), "account");
        assertNoFakeMarkers(account.out(), "account stdout");
        assertNoFakeMarkers(account.err(), "account stderr");
        assertArrayEquals(encryptedBefore, Files.readAllBytes(newStore()), "只读检查不应改写账号文件");
        assertEquals("not-a-directory", Files.readString(blocked, StandardCharsets.UTF_8), "不能改动阻挡路径的文件");
        assertTrue(Files.isRegularFile(blocked));

        CliResult logout = runMain("logout", "--dir", gameDir.toString());
        assertTrue(logout.out().contains("已退出正版账号"), logout.out());
        assertCautiousLegacyWarning(logout.err(), "logout");
        assertNoFakeMarkers(logout.out(), "logout stdout");
        assertNoFakeMarkers(logout.err(), "logout stderr");
        assertFalse(Files.exists(newStore()), "logout 仍应删除主账号文件");
        assertEquals("not-a-directory", Files.readString(blocked, StandardCharsets.UTF_8));
        assertTrue(Files.isRegularFile(blocked));

        CliResult afterLogout = runMain("account", "--dir", gameDir.toString());
        assertTrue(afterLogout.out().contains("尚未登录正版账号"), afterLogout.out());
        assertCautiousLegacyWarning(afterLogout.err(), "account after logout");
        assertNoFakeMarkers(afterLogout.out(), "account after logout stdout");
        assertNoFakeMarkers(afterLogout.err(), "account after logout stderr");
        assertFalse(Files.exists(newStore()));
        assertEquals("not-a-directory", Files.readString(blocked, StandardCharsets.UTF_8));
        assertTrue(Files.isRegularFile(blocked));
    }

    private void assertCautiousLegacyWarning(String err, String where) {
        assertTrue(err.contains("警告"), where + " 无法确认旧副本状态时必须告警：" + err);
        assertTrue(err.contains("无法确认旧版账号文件是否存在"), where + " 应说明无法确认存在性：" + err);
        assertTrue(err.contains(legacyStore().toString()), where + " 应带上旧文件路径：" + err);
        assertTrue(err.contains("请手动检查"), where + " 应提示手动检查：" + err);
        assertTrue(err.contains("明文"), where + " 应提醒留意明文凭据：" + err);
        assertFalse(err.contains("仍留有旧账号文件"), where + " 无法确认时不能断言旧文件存在：" + err);
        assertFalse(err.contains("可能仍包含旧的明文凭据"), where + " 无法确认时不能断言可能有明文：" + err);
    }
}
