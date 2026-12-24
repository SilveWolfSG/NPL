package com.yjx.launcher.auth;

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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccountStoreClearTest {

    private static final String CLEAR_FAILED_MESSAGE =
            "删除账号文件失败（可能被占用或只读），已保存的登录凭据仍在，请重试或检查文件权限";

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

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    @Test
    void clearDeletesAccountFileAndStaleTempFileThenLoadIsMissing() throws Exception {
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AccountStore.save(AuthTestSupport.microsoftAccount());
        Path dir = store().getParent();
        // AtomicFile 用 createTempFile("account.json", ".tmp") 生成带随机数字的临时文件名
        Path tmp = dir.resolve("account.json123456789.tmp");
        Path tmpShort = dir.resolve("account.json42.tmp");
        Path unrelated = dir.resolve("notes.tmp");
        Path lookalike = dir.resolve("account.jsonabc.tmp");
        AuthTestSupport.write(tmp, "stale-temp-content");
        AuthTestSupport.write(tmpShort, "stale-temp-content-2");
        AuthTestSupport.write(unrelated, "keep-my-notes");
        AuthTestSupport.write(lookalike, "not-an-atomicfile-temp");
        assertTrue(Files.exists(store()));

        AccountStore.clear();

        assertFalse(Files.exists(store()), "正常登出后账号文件应被删除");
        assertFalse(Files.exists(tmp), "主文件删除成功后应顺带清理 AtomicFile 生成的临时文件");
        assertFalse(Files.exists(tmpShort), "不同数字后缀的 AtomicFile 临时文件也应清理");
        assertTrue(Files.exists(unrelated), "不应误删同目录下的无关文件 notes.tmp");
        assertEquals("keep-my-notes", Files.readString(unrelated, StandardCharsets.UTF_8));
        assertTrue(Files.exists(lookalike), "只应清理 account.json<数字>.tmp，不应误删其它相似命名的文件");
        assertEquals("not-an-atomicfile-temp", Files.readString(lookalike, StandardCharsets.UTF_8));
        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.MISSING, result.status());
        assertNull(result.account());
        assertNull(result.message());

        // 再登出一次不应报错
        AccountStore.clear();
        assertTrue(Files.exists(unrelated), "再次登出也不应影响无关文件");
        assertTrue(Files.exists(lookalike), "再次登出也不应影响相似命名的无关文件");
        assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status());
    }

    @Test
    void clearSucceedsWhenNoAccountFileExists() throws Exception {
        Path file = store();
        assertFalse(Files.exists(file));

        AccountStore.clear();

        assertFalse(Files.exists(file));
        assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status());
    }

    @Test
    void clearReportsFailureWhenStorePathIsNonEmptyDirectory() throws Exception {
        Path target = store();
        Files.createDirectories(target);
        Path occupant = target.resolve("keep.txt");
        Files.writeString(occupant, "keep-me", StandardCharsets.UTF_8);

        try {
            AccountStoreException ex = assertThrows(AccountStoreException.class, AccountStore::clear);
            assertEquals(AccountStoreException.Reason.CLEAR_FAILED, ex.reason());
            assertEquals(CLEAR_FAILED_MESSAGE, ex.getMessage());
            assertNotNull(ex.getCause(), "删除失败时应保留原始 IO 异常作为 cause");
            assertTrue(ex.getCause() instanceof IOException);
            assertFalse(ex.getMessage().contains(AuthTestSupport.ACCESS));
            assertTrue(Files.isDirectory(target), "删除失败后原路径内容仍在");
            assertEquals("keep-me", Files.readString(occupant, StandardCharsets.UTF_8));
        } finally {
            Files.deleteIfExists(occupant);
            Files.deleteIfExists(target);
        }
        // 障碍排除后可以正常清理
        AccountStore.clear();
        assertFalse(Files.exists(target));
    }

    @Test
    void clearReportsFailureWhenAccountFileIsReadOnly() throws Exception {
        if (!isWindows()) {
            Assumptions.assumeTrue(false, "用 Windows 只读属性可靠模拟删除失败，仅在 Windows 上运行");
        }
        FakeCipher cipher = new FakeCipher();
        AccountStore.useCipherForTests(cipher);
        AccountStore.save(AuthTestSupport.microsoftAccount());
        Path file = store();
        byte[] before = AuthTestSupport.bytes(file);
        DosFileAttributeView view = Files.getFileAttributeView(file, DosFileAttributeView.class);
        assertNotNull(view);
        view.setReadOnly(true);
        try {
            AccountStoreException ex = assertThrows(AccountStoreException.class, AccountStore::clear);
            assertEquals(AccountStoreException.Reason.CLEAR_FAILED, ex.reason());
            assertEquals(CLEAR_FAILED_MESSAGE, ex.getMessage());
            assertNotNull(ex.getCause());
            assertTrue(ex.getCause() instanceof IOException);
            assertTrue(Files.isRegularFile(file), "只读文件删除失败后应仍在");
            assertArrayEquals(before, AuthTestSupport.bytes(file), "删除失败时原账号文件内容不能被改动");
            AccountStore.LoadResult stillThere = AccountStore.load();
            assertEquals(AccountStore.LoadStatus.OK, stillThere.status(), "删除失败后原账号仍可正常读取");
            assertEquals(AuthTestSupport.microsoftAccount(), stillThere.account());
        } finally {
            view.setReadOnly(false);
        }
        // 去掉只读后重试登出应成功
        AccountStore.clear();
        assertFalse(Files.exists(file));
        assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status());
    }
}
