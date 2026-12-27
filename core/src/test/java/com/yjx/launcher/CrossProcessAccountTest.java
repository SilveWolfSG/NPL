package com.yjx.launcher;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.yjx.launcher.auth.AccountInfo;
import com.yjx.launcher.auth.AccountStore;
import com.yjx.launcher.auth.MicrosoftAuth;
import com.yjx.launcher.auth.MicrosoftToken;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 跨进程账号提交规则测试：两个独立 JVM 共用同一个临时 user.home，进程一在本 JUnit JVM 里
 * 运行真实的 {@link LauncherService}（网络由内存假 HttpClient 应答并在同步点暂停），进程二用
 * ProcessBuilder 启动 {@link CrossProcessAccountHelper}，真实执行 CLI logout 或
 * completeMicrosoftLogin / ensureMicrosoftAccount。
 *
 * <p>账号文件使用系统 DPAPI 加解密，数据全是虚构值；子进程有超时并在结束时强制清理，
 * 不依赖外部网络、真实账号或真实用户目录。</p>
 */
class CrossProcessAccountTest {

    private static final String CLIENT_ID = "fake-client-id-for-cross-process-test";
    private static final String UUID_A = CrossProcessAccountHelper.UUID_A;
    private static final String UUID_B = "22222222222222222222222222222222";
    private static final String UUID_C = CrossProcessAccountHelper.UUID_C;
    private static final String ACCESS_A = CrossProcessAccountHelper.ACCESS_A;
    private static final String REFRESH_A = CrossProcessAccountHelper.REFRESH_A;
    private static final String ACCESS_C = CrossProcessAccountHelper.ACCESS_C;
    private static final String REFRESH_C = CrossProcessAccountHelper.REFRESH_C;
    private static final String ACCESS_A2 = CrossProcessAccountHelper.ACCESS_A2;
    private static final String REFRESH_A2 = CrossProcessAccountHelper.REFRESH_A2;
    private static final String ROTATED_REFRESH = CrossProcessAccountHelper.ROTATED_REFRESH;
    private static final String REFRESHED_ACCESS = CrossProcessAccountHelper.REFRESHED_ACCESS;
    private static final String STALE_REFRESHED_ACCESS = "fake-mc-access-stale-a";

    @TempDir
    Path tempDir;

    private String previousHome;
    private String previousLocale;
    private Path home;
    private Path gameDir;
    private LauncherService service;
    private ScriptedHttp http;
    private final List<Child> children = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        Assumptions.assumeTrue(isWindows(), "跨进程账号测试使用 Windows DPAPI 加解密账号文件");
        previousHome = System.getProperty("user.home");
        previousLocale = Locale.getDefault().toLanguageTag();
        Locale.setDefault(Locale.ROOT);
        home = tempDir.resolve("home");
        Files.createDirectories(home);
        System.setProperty("user.home", home.toString());
        gameDir = tempDir.resolve("game");
        Files.createDirectories(gameDir);
        service = new LauncherService(gameDir);
        http = new ScriptedHttp();
        service.useHttpClientForTests(http);
    }

    @AfterEach
    void tearDown() {
        for (Child child : children) {
            child.destroy();
        }
        children.clear();
        if (service != null) {
            service.close();
        }
        if (previousHome == null) {
            System.clearProperty("user.home");
        } else {
            System.setProperty("user.home", previousHome);
        }
        if (previousLocale != null) {
            Locale.setDefault(Locale.forLanguageTag(previousLocale));
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    private static AccountStore.StoredAccount accountA(long acquiredAtMillis) {
        return new AccountStore.StoredAccount("microsoft", "SampleA", UUID_A, ACCESS_A, REFRESH_A, "1",
                acquiredAtMillis);
    }

    private static void seedA(long acquiredAtMillis) throws Exception {
        AccountStore.save(accountA(acquiredAtMillis));
    }

    private static AccountStore.StoredAccount diskAccount() {
        AccountStore.LoadResult loaded = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, loaded.status(), "磁盘账号状态：" + loaded.message());
        assertNotNull(loaded.account());
        return loaded.account();
    }

    private static void await(CountDownLatch latch, String what) throws InterruptedException {
        assertTrue(latch.await(15, TimeUnit.SECONDS), "等待超时：" + what);
    }

    // ===== 1) 另一进程 CLI 退出登录后，旧刷新不得把账号写回 =====

    @Test
    void cliLogoutInAnotherProcessWinsOverPausedRefresh() throws Exception {
        seedA(0L);
        http.tokenArrived = new CountDownLatch(1);
        http.tokenRelease = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<AccountInfo> pending = pool.submit(() -> service.ensureMicrosoftAccount(CLIENT_ID));
            await(http.tokenArrived, "父进程的刷新请求");
            assertEquals("SampleA", service.savedAccountName());
            assertEquals(1, http.tokenCalls.get());

            Child logout = runChild("logout", 20);
            assertEquals(0, logout.exitValue(), "CLI logout 应正常退出：" + logout.output());
            assertTrue(logout.output().contains("已退出正版账号"), logout.output());
            assertTrue(logout.output().contains("HELPER_OK action=logout"), logout.output());
            assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status(), "CLI 退出后磁盘应无账号");

            http.tokenRelease.countDown();
            AccountInfo result = pending.get(15, TimeUnit.SECONDS);

            assertNull(result, "另一进程已退出登录，旧刷新必须返回 null");
            assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status(), "旧刷新不能把账号写回");
            assertNull(AccountStore.loadAccount());
            try (LauncherService reopened = new LauncherService(gameDir)) {
                assertEquals(AccountStore.LoadStatus.MISSING, reopened.loadSavedAccount().status());
                assertNull(reopened.savedAccountName());
            }
            assertEquals(1, http.tokenCalls.get());
            assertEquals(1, http.profileCalls.get(), "旧刷新完成了自己的网络流程，但结果必须被丢弃");
        } finally {
            http.tokenRelease.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    // ===== 2) 另一进程登录了新账号后，旧刷新不得覆盖新账号 =====

    @Test
    void loginToNewAccountInAnotherProcessIsNotOverwrittenByPausedRefresh() throws Exception {
        seedA(0L);
        http.tokenArrived = new CountDownLatch(1);
        http.tokenRelease = new CountDownLatch(1);
        http.profileName = "StaleRefreshedA";
        http.profileUuid = UUID_A;
        http.mcAccess = STALE_REFRESHED_ACCESS;
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<AccountInfo> pending = pool.submit(() -> service.ensureMicrosoftAccount(CLIENT_ID));
            await(http.tokenArrived, "父进程的刷新请求");

            Child loginC = runChild("login-c", 20);
            assertEquals(0, loginC.exitValue(), "子进程登录 C 应成功：" + loginC.output());
            assertTrue(loginC.output().contains("HELPER_RESULT action=login-c user=SampleC uuid=" + UUID_C
                    + " mcToken=" + ACCESS_C), loginC.output());
            assertTrue(loginC.output().contains("tokenCalls=0"), loginC.output());
            AccountStore.StoredAccount c = diskAccount();
            assertEquals("SampleC", c.name());
            assertEquals(UUID_C, c.uuid());
            assertEquals(ACCESS_C, c.accessToken());
            assertEquals(REFRESH_C, c.refreshToken());
            byte[] cBytes = Files.readAllBytes(AccountStore.storePath());

            http.tokenRelease.countDown();
            AccountInfo result = pending.get(15, TimeUnit.SECONDS);

            assertNotNull(result);
            assertNotEquals("SampleA", result.username(), "旧进程调用方绝不能拿到旧账号 A");
            assertEquals("SampleC", result.username());
            assertEquals(UUID_C, result.uuid());
            assertEquals(ACCESS_C, result.accessToken());
            assertArrayEquals(cBytes, Files.readAllBytes(AccountStore.storePath()), "旧刷新不得改写新账号 C 的记录");
            AccountStore.StoredAccount after = diskAccount();
            assertEquals("SampleC", after.name());
            assertEquals(UUID_C, after.uuid());
            assertEquals(ACCESS_C, after.accessToken());
            assertEquals(REFRESH_C, after.refreshToken());
            try (LauncherService reopened = new LauncherService(gameDir)) {
                assertEquals("SampleC", reopened.savedAccountName());
                assertEquals(UUID_C, reopened.savedAccount().uuid());
            }
            assertEquals(1, http.tokenCalls.get());
            assertEquals(1, http.profileCalls.get());
        } finally {
            http.tokenRelease.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    // ===== 3) 两个进程同时续期：只真正刷新一次 =====

    @Test
    void concurrentRefreshAcrossProcessesOnlyCallsMicrosoftOnce() throws Exception {
        seedA(0L);
        http.tokenArrived = new CountDownLatch(1);
        http.tokenRelease = new CountDownLatch(1);
        http.profileName = "RefreshedPlayer";
        http.profileUuid = UUID_A;
        http.mcAccess = REFRESHED_ACCESS;
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<AccountInfo> pending = pool.submit(() -> service.ensureMicrosoftAccount(CLIENT_ID));
            await(http.tokenArrived, "父进程的刷新请求");

            Child child = startChild("ensure");
            assertTrue(child.awaitOutput("HELPER_BEGIN action=ensure", 15000),
                    "子进程应启动并进入续期流程：" + child.output());
            Thread.sleep(400);
            assertTrue(child.isAlive(), "父进程持有刷新锁期间，子进程应等待而不是结束：" + child.output());
            assertFalse(child.output().contains("HELPER_RESULT"),
                    "父进程持锁刷新期间，子进程不应完成续期：" + child.output());
            assertEquals(1, http.tokenCalls.get(), "等待期间不应出现第二次令牌刷新请求");

            http.tokenRelease.countDown();
            AccountInfo first = pending.get(15, TimeUnit.SECONDS);
            assertNotNull(first);
            assertEquals("RefreshedPlayer", first.username());
            assertEquals(UUID_A, first.uuid());
            assertEquals(REFRESHED_ACCESS, first.accessToken());
            String bytesAfterParent = Files.readString(AccountStore.storePath(), StandardCharsets.UTF_8);

            assertTrue(child.waitFor(20), "子进程应在父进程释放刷新锁后结束：" + child.output());
            assertEquals(0, child.exitValue(), child.output());
            String childOut = child.output();
            assertTrue(childOut.contains("HELPER_RESULT action=ensure result=RefreshedPlayer uuid=" + UUID_A
                    + " mcToken=" + REFRESHED_ACCESS), childOut);
            assertTrue(childOut.contains("tokenCalls=0"), "子进程应直接读到刚续期的账号，不再请求刷新：" + childOut);
            assertTrue(childOut.contains("profileCalls=0"), "子进程不应再换一次 MC 身份：" + childOut);

            assertEquals(1, http.tokenCalls.get(), "两个进程同时续期只应真正刷新一次");
            assertEquals(bytesAfterParent, Files.readString(AccountStore.storePath(), StandardCharsets.UTF_8),
                    "子进程只读取父进程写回的凭据，不应再次写盘");
            AccountStore.StoredAccount disk = diskAccount();
            assertEquals("RefreshedPlayer", disk.name());
            assertEquals(REFRESHED_ACCESS, disk.accessToken());
            assertEquals(ROTATED_REFRESH, disk.refreshToken());
            assertTrue(disk.acquiredAtMillis() > 0L, "续期结果应写回新的获取时间");
        } finally {
            http.tokenRelease.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    // ===== 4) 退出后同一账号重新登录：新凭据不被旧刷新覆盖 =====

    @Test
    void reloginSameAccountAfterLogoutIsNotOverwrittenByOldRefresh() throws Exception {
        seedA(0L);
        http.tokenArrived = new CountDownLatch(1);
        http.tokenRelease = new CountDownLatch(1);
        http.profileName = "StaleRefreshedA";
        http.profileUuid = UUID_A;
        http.mcAccess = STALE_REFRESHED_ACCESS;
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<AccountInfo> pending = pool.submit(() -> service.ensureMicrosoftAccount(CLIENT_ID));
            await(http.tokenArrived, "父进程的刷新请求");

            Child logout = runChild("logout", 20);
            assertEquals(0, logout.exitValue(), logout.output());
            assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status());
            Child loginA2 = runChild("login-a2", 20);
            assertEquals(0, loginA2.exitValue(), loginA2.output());
            assertTrue(loginA2.output().contains("HELPER_RESULT action=login-a2 user=SampleA uuid=" + UUID_A
                    + " mcToken=" + ACCESS_A2), loginA2.output());
            AccountStore.StoredAccount a2 = diskAccount();
            assertEquals("SampleA", a2.name());
            assertEquals(UUID_A, a2.uuid());
            assertEquals(ACCESS_A2, a2.accessToken());
            assertEquals(REFRESH_A2, a2.refreshToken());
            byte[] a2Bytes = Files.readAllBytes(AccountStore.storePath());

            http.tokenRelease.countDown();
            AccountInfo result = pending.get(15, TimeUnit.SECONDS);

            assertNotNull(result);
            assertEquals("SampleA", result.username());
            assertEquals(UUID_A, result.uuid());
            assertEquals(ACCESS_A2, result.accessToken(), "旧刷新不得把重新登录前的令牌交给调用方");
            assertArrayEquals(a2Bytes, Files.readAllBytes(AccountStore.storePath()), "旧刷新不得覆盖重新登录后的账号");
            AccountStore.StoredAccount after = diskAccount();
            assertEquals(ACCESS_A2, after.accessToken());
            assertEquals(REFRESH_A2, after.refreshToken());
            assertEquals("SampleA", after.name());
            try (LauncherService reopened = new LauncherService(gameDir)) {
                assertEquals("SampleA", reopened.savedAccountName());
                assertEquals(ACCESS_A2, reopened.savedAccount().accessToken());
            }
            assertEquals(1, http.tokenCalls.get());
        } finally {
            http.tokenRelease.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    // ===== 5) 刷新令牌轮换后换取 MC 令牌失败的补保存 =====

    @Test
    void rotatedRefreshIsSavedWhenMinecraftLoginFails() throws Exception {
        seedA(0L);
        http.refreshResponseRefresh = ROTATED_REFRESH;
        http.failMcLogin = true;

        Exception thrown = assertThrows(Exception.class, () -> service.ensureMicrosoftAccount(CLIENT_ID));

        assertTrue(thrown instanceof MicrosoftAuth.AuthException, String.valueOf(thrown));
        assertEquals(1, http.tokenCalls.get());
        assertEquals(1, http.mcLoginCalls.get());
        AccountStore.StoredAccount disk = diskAccount();
        assertEquals("SampleA", disk.name());
        assertEquals(UUID_A, disk.uuid());
        assertEquals(ACCESS_A, disk.accessToken(), "换取 MC 令牌失败时保留原 access token");
        assertEquals(ROTATED_REFRESH, disk.refreshToken(), "轮换后的 refresh_token 必须补保存，否则下次只能重新登录");
        assertEquals(0L, disk.acquiredAtMillis(), "补保存沿用原获取时间");
    }

    @Test
    void rotatedRefreshSupplementIsDiscardedWhenAnotherProcessLogsOut() throws Exception {
        seedA(0L);
        http.refreshResponseRefresh = ROTATED_REFRESH;
        http.failMcLogin = true;
        http.xblArrived = new CountDownLatch(1);
        http.xblRelease = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<AccountInfo> pending = pool.submit(() -> service.ensureMicrosoftAccount(CLIENT_ID));
            await(http.xblArrived, "父进程拿到轮换后的 refresh_token 并进入换取 MC 令牌");

            Child logout = runChild("logout", 20);
            assertEquals(0, logout.exitValue(), logout.output());
            assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status());

            http.xblRelease.countDown();
            AccountInfo result = pending.get(15, TimeUnit.SECONDS);

            assertNull(result, "另一进程已退出，旧补保存应被丢弃并按当前状态返回 null");
            assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status(), "轮换后的 refresh_token 不得写回");
            assertNull(AccountStore.loadAccount());
            try (LauncherService reopened = new LauncherService(gameDir)) {
                assertEquals(AccountStore.LoadStatus.MISSING, reopened.loadSavedAccount().status());
            }
            assertEquals(1, http.tokenCalls.get());
        } finally {
            http.xblRelease.countDown();
            http.tokenRelease.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void rotatedRefreshSupplementDoesNotOverwriteAccountSwitchedInAnotherProcess() throws Exception {
        seedA(0L);
        http.refreshResponseRefresh = ROTATED_REFRESH;
        http.failMcLogin = true;
        http.xblArrived = new CountDownLatch(1);
        http.xblRelease = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<AccountInfo> pending = pool.submit(() -> service.ensureMicrosoftAccount(CLIENT_ID));
            await(http.xblArrived, "父进程拿到轮换后的 refresh_token 并进入换取 MC 令牌");

            Child loginC = runChild("login-c", 20);
            assertEquals(0, loginC.exitValue(), loginC.output());
            AccountStore.StoredAccount c = diskAccount();
            assertEquals("SampleC", c.name());
            assertEquals(ACCESS_C, c.accessToken());
            assertEquals(REFRESH_C, c.refreshToken());
            byte[] cBytes = Files.readAllBytes(AccountStore.storePath());

            http.xblRelease.countDown();
            AccountInfo result = pending.get(15, TimeUnit.SECONDS);

            assertNotNull(result);
            assertEquals("SampleC", result.username(), "旧补保存应被丢弃并返回当前磁盘上的账号 C");
            assertEquals(ACCESS_C, result.accessToken());
            assertArrayEquals(cBytes, Files.readAllBytes(AccountStore.storePath()), "旧账号的补保存不得覆盖 C");
            AccountStore.StoredAccount after = diskAccount();
            assertEquals(ACCESS_C, after.accessToken());
            assertEquals(REFRESH_C, after.refreshToken());
            assertEquals("SampleC", after.name());
            assertEquals(1, http.tokenCalls.get());
        } finally {
            http.xblRelease.countDown();
            http.tokenRelease.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    // ===== 6) 登录提交遇到另一进程换号 / 退出 =====

    // ===== 7) 跨进程状态锁与旧明文迁移 =====

    @Test
    void stateLockBlocksAnotherProcessUntilReleasedThenLegacyMigrationWritesEncryptedRevision() throws Exception {
        Path dir = home.resolve(".nullpointer");
        Files.createDirectories(dir);
        Path file = dir.resolve("account.json");
        String plaintext = "{\"type\":\"microsoft\",\"name\":\"SampleA\",\"uuid\":\"" + UUID_A
                + "\",\"accessToken\":\"" + ACCESS_A + "\",\"refreshToken\":\"" + REFRESH_A
                + "\",\"xuid\":\"1\",\"acquiredAtMillis\":0}";
        Files.writeString(file, plaintext, StandardCharsets.UTF_8);
        byte[] plaintextBytes = Files.readAllBytes(file);

        Child holder = startChild("hold-state-lock", "1200");
        assertTrue(holder.awaitOutput("HELPER_LOCKED action=hold-state-lock", 15000),
                "子进程应已拿到跨进程状态锁：" + holder.output());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<AccountStore.LoadResult> loading = pool.submit(AccountStore::load);
            Thread.sleep(300);
            assertFalse(loading.isDone(), "另一个进程持有状态锁时，读取（含迁移写回）必须等待");
            assertTrue(holder.isAlive(), holder.output());
            assertArrayEquals(plaintextBytes, Files.readAllBytes(file), "等待锁期间原明文文件不应被并发改写");

            assertTrue(holder.waitFor(20), "持锁子进程应自行退出：" + holder.output());
            assertEquals(0, holder.exitValue(), holder.output());
            assertTrue(holder.output().contains("HELPER_RESULT action=hold-state-lock released=1"), holder.output());

            AccountStore.LoadResult result = loading.get(15, TimeUnit.SECONDS);
            assertEquals(AccountStore.LoadStatus.OK, result.status(), String.valueOf(result.message()));
            assertNull(result.message());
            assertEquals("SampleA", result.account().name());
            assertEquals(ACCESS_A, result.account().accessToken());
            assertEquals(REFRESH_A, result.account().refreshToken());

            String onDisk = Files.readString(file, StandardCharsets.UTF_8);
            assertTrue(onDisk.contains("\"version\": 2"), onDisk);
            assertTrue(onDisk.contains("\"protection\": \"dpapi\""), onDisk);
            assertFalse(onDisk.contains(ACCESS_A), "迁移后不应保留明文令牌");
            assertFalse(onDisk.contains(REFRESH_A), "迁移后不应保留明文令牌");
            JsonObject obj = JsonParser.parseString(onDisk).getAsJsonObject();
            String revision = obj.get("revision").getAsString();
            assertFalse(revision.isBlank());
            AccountStore.AccountSnapshot snapshot = AccountStore.loadSnapshot();
            assertEquals(AccountStore.LoadStatus.OK, snapshot.status());
            assertEquals(revision, snapshot.revision());
            assertEquals(revision, AccountStore.currentRevision());
        } finally {
            holder.destroy();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void loginSupersededByAnotherProcessIsRejectedAndKeepsNewAccount() throws Exception {
        seedA(System.currentTimeMillis());
        http.profileArrived = new CountDownLatch(1);
        http.profileRelease = new CountDownLatch(1);
        http.profileName = "LateLogin";
        http.profileUuid = UUID_B;
        http.mcAccess = "fake-mc-access-late-login";
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<AccountInfo> pending = pool.submit(() -> service.completeMicrosoftLogin(CLIENT_ID,
                    new MicrosoftToken("fake-ms-access-parent-login", "fake-refresh-parent-login", 3600)));
            await(http.profileArrived, "父进程已进入读取 MC 档案");

            Child loginC = runChild("login-c", 20);
            assertEquals(0, loginC.exitValue(), loginC.output());
            AccountStore.StoredAccount c = diskAccount();
            assertEquals("SampleC", c.name());
            assertEquals(ACCESS_C, c.accessToken());
            assertEquals(REFRESH_C, c.refreshToken());
            byte[] cBytes = Files.readAllBytes(AccountStore.storePath());

            http.profileRelease.countDown();
            ExecutionException thrown = assertThrows(ExecutionException.class,
                    () -> pending.get(15, TimeUnit.SECONDS));
            assertTrue(thrown.getCause() instanceof MicrosoftAuth.AuthException, String.valueOf(thrown.getCause()));
            MicrosoftAuth.AuthException auth = (MicrosoftAuth.AuthException) thrown.getCause();
            assertEquals("login_superseded", auth.errorCode());
            assertEquals(MicrosoftAuth.AuthErrorKind.OTHER, auth.kind());
            assertFalse(auth.getMessage().contains("fake-refresh-parent-login"), auth.getMessage());
            assertFalse(auth.getMessage().contains(ACCESS_C), auth.getMessage());
            assertFalse(auth.getMessage().contains(REFRESH_C), auth.getMessage());

            assertArrayEquals(cBytes, Files.readAllBytes(AccountStore.storePath()), "跨进程已被换号，旧登录不得覆盖 C");
            AccountStore.StoredAccount after = diskAccount();
            assertEquals("SampleC", after.name());
            assertEquals(ACCESS_C, after.accessToken());
            assertEquals(REFRESH_C, after.refreshToken());
            try (LauncherService reopened = new LauncherService(gameDir)) {
                assertEquals("SampleC", reopened.savedAccountName());
            }
        } finally {
            http.profileRelease.countDown();
            http.tokenRelease.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void loginDuringLogoutInAnotherProcessIsReportedAsLoggedOut() throws Exception {
        seedA(System.currentTimeMillis());
        http.profileArrived = new CountDownLatch(1);
        http.profileRelease = new CountDownLatch(1);
        http.profileName = "LateLogin";
        http.profileUuid = UUID_B;
        http.mcAccess = "fake-mc-access-late-login";
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<AccountInfo> pending = pool.submit(() -> service.completeMicrosoftLogin(CLIENT_ID,
                    new MicrosoftToken("fake-ms-access-parent-login", "fake-refresh-parent-login", 3600)));
            await(http.profileArrived, "父进程已进入读取 MC 档案");

            Child logout = runChild("logout", 20);
            assertEquals(0, logout.exitValue(), logout.output());
            assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status());

            http.profileRelease.countDown();
            ExecutionException thrown = assertThrows(ExecutionException.class,
                    () -> pending.get(15, TimeUnit.SECONDS));
            assertTrue(thrown.getCause() instanceof MicrosoftAuth.AuthException, String.valueOf(thrown.getCause()));
            MicrosoftAuth.AuthException auth = (MicrosoftAuth.AuthException) thrown.getCause();
            assertEquals("logged_out_during_login", auth.errorCode());
            assertEquals(MicrosoftAuth.AuthErrorKind.OTHER, auth.kind());
            assertFalse(auth.getMessage().contains("fake-refresh-parent-login"), auth.getMessage());

            assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status(), "跨进程退出后旧登录不得写回");
            assertNull(AccountStore.loadAccount());
        } finally {
            http.profileRelease.countDown();
            http.tokenRelease.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    // ===== 8) 起始无账号的旧登录，不能跨过另一进程的退出或换号 =====

    private static final String LEGACY_NAME = "LegacyDemo";
    private static final String LEGACY_UUID = "44444444444444444444444444444444";
    private static final String LEGACY_ACCESS = "fake-legacy-access-for-first-run";
    private static final String LEGACY_REFRESH = "fake-legacy-refresh-for-first-run";

    private Path newDir() {
        return home.resolve(".nullpointer");
    }

    private Path legacyDir() {
        return home.resolve(".ylauncher");
    }

    private static void assertNoSavedAccount() {
        assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status(), "起始磁盘应无账号");
        assertNull(AccountStore.loadAccount());
        assertFalse(Files.exists(AccountStore.storePath()));
    }

    private static void assertNoLoginSecrets(String message) {
        assertNotNull(message);
        for (String secret : new String[]{"fake-refresh-parent-login", ACCESS_A, REFRESH_A, ACCESS_C, REFRESH_C}) {
            assertFalse(message.contains(secret), "错误信息不得包含凭据：" + message);
        }
    }

    /** 从磁盘上的状态文件读取退出标识；文件不存在时按旧版兼容初值处理。 */
    private String stateTokenOnDisk() throws IOException {
        Path state = newDir().resolve("account.state.json");
        if (!Files.isRegularFile(state)) {
            return "initial";
        }
        JsonObject obj = JsonParser.parseString(Files.readString(state, StandardCharsets.UTF_8)).getAsJsonObject();
        return obj.get("logoutRevision").getAsString();
    }

    private JsonObject stateOnDisk() throws IOException {
        Path state = newDir().resolve("account.state.json");
        assertTrue(Files.isRegularFile(state), "应存在不含凭据的账号状态文件：" + state);
        return JsonParser.parseString(Files.readString(state, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private void configureParentLogin(String name, String uuid, String mcAccess) {
        http.profileName = name;
        http.profileUuid = uuid;
        http.mcAccess = mcAccess;
        http.profileArrived = null;
        http.profileRelease = new CountDownLatch(0);
    }

    private static void awaitDirectory(Path dir, long timeoutMillis) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (!Files.isDirectory(dir)) {
            if (System.nanoTime() >= deadline) {
                throw new AssertionError("等待目录创建超时：" + dir);
            }
            Thread.sleep(1);
        }
    }

    @Test
    void emptyAccountLoginIsRejectedAfterCliLogoutInAnotherProcess() throws Exception {
        assertNoSavedAccount();
        String tokenBefore = stateTokenOnDisk();
        http.profileArrived = new CountDownLatch(1);
        http.profileRelease = new CountDownLatch(1);
        http.profileName = "SampleA";
        http.profileUuid = UUID_A;
        http.mcAccess = ACCESS_A;
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<AccountInfo> pending = pool.submit(() -> service.completeMicrosoftLogin(CLIENT_ID,
                    new MicrosoftToken("fake-ms-access-parent-login", "fake-refresh-parent-login", 3600)));
            await(http.profileArrived, "父进程已进入读取 MC 档案");
            assertFalse(pending.isDone(), "父进程登录应停在档案响应处");

            Child logout = runChild("logout", 25);
            assertEquals(0, logout.exitValue(), "CLI logout 应正常退出：" + logout.output());
            assertTrue(logout.output().contains("已退出正版账号"), logout.output());
            assertTrue(logout.output().contains("HELPER_OK action=logout"), logout.output());
            assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status(), "CLI 退出后磁盘应无账号");
            assertFalse(Files.exists(AccountStore.storePath()));

            http.profileRelease.countDown();
            ExecutionException thrown = assertThrows(ExecutionException.class,
                    () -> pending.get(15, TimeUnit.SECONDS), "退出后旧登录不得再保存或返回旧身份");
            assertTrue(thrown.getCause() instanceof MicrosoftAuth.AuthException, String.valueOf(thrown.getCause()));
            MicrosoftAuth.AuthException auth = (MicrosoftAuth.AuthException) thrown.getCause();
            assertEquals("logged_out_during_login", auth.errorCode());
            assertEquals(MicrosoftAuth.AuthErrorKind.OTHER, auth.kind());
            assertNoLoginSecrets(auth.getMessage());

            JsonObject state = stateOnDisk();
            assertNotEquals(tokenBefore, state.get("logoutRevision").getAsString(), "原本无账号时退出也必须推进退出标识");
            assertFalse(state.get("logoutRevision").getAsString().isBlank());
            assertTrue(state.get("legacyImportDone").getAsBoolean(), state.toString());
            assertFalse(Files.readString(newDir().resolve("account.state.json"), StandardCharsets.UTF_8)
                    .contains("fake-"), "状态文件不得包含任何凭据");
            assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status(), "旧登录不得把账号写回");
            assertNull(AccountStore.loadAccount());
            assertFalse(Files.exists(AccountStore.storePath()), "旧登录不得重新生成账号文件");
            try (LauncherService reopened = new LauncherService(gameDir)) {
                assertEquals(AccountStore.LoadStatus.MISSING, reopened.loadSavedAccount().status());
                assertNull(reopened.savedAccountName());
            }
            Child fresh = runChild("load", 25);
            assertEquals(0, fresh.exitValue(), fresh.output());
            assertTrue(fresh.output().contains("HELPER_RESULT action=load status=MISSING name=null uuid=null"),
                    "全新 JVM 重读应为无账号：" + fresh.output());
            assertEquals(1, http.profileCalls.get(), "旧登录完成了自己的网络流程");
            assertEquals(1, http.mcLoginCalls.get());
        } finally {
            http.profileRelease.countDown();
            http.tokenRelease.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void emptyAccountLoginIsRejectedAfterLoginThenCliLogoutInAnotherProcess() throws Exception {
        assertNoSavedAccount();
        http.profileArrived = new CountDownLatch(1);
        http.profileRelease = new CountDownLatch(1);
        http.profileName = "SampleA";
        http.profileUuid = UUID_A;
        http.mcAccess = ACCESS_A;
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<AccountInfo> pending = pool.submit(() -> service.completeMicrosoftLogin(CLIENT_ID,
                    new MicrosoftToken("fake-ms-access-parent-login", "fake-refresh-parent-login", 3600)));
            await(http.profileArrived, "父进程已进入读取 MC 档案");

            Child loginC = runChild("login-c", 25);
            assertEquals(0, loginC.exitValue(), "子进程登录 C 应成功：" + loginC.output());
            assertTrue(loginC.output().contains("HELPER_RESULT action=login-c user=SampleC uuid=" + UUID_C
                    + " mcToken=" + ACCESS_C), loginC.output());
            AccountStore.StoredAccount c = diskAccount();
            assertEquals("SampleC", c.name());
            assertEquals(ACCESS_C, c.accessToken());
            assertEquals(REFRESH_C, c.refreshToken());
            String tokenAfterLoginC = stateTokenOnDisk();

            Child logout = runChild("logout", 25);
            assertEquals(0, logout.exitValue(), "CLI logout 应正常退出：" + logout.output());
            assertTrue(logout.output().contains("已退出正版账号"), logout.output());
            assertTrue(logout.output().contains("HELPER_OK action=logout"), logout.output());
            assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status(), "CLI 退出后磁盘应无账号");
            assertFalse(Files.exists(AccountStore.storePath()));

            http.profileRelease.countDown();
            ExecutionException thrown = assertThrows(ExecutionException.class,
                    () -> pending.get(15, TimeUnit.SECONDS), "换号再退出后，旧登录不得写回旧身份");
            assertTrue(thrown.getCause() instanceof MicrosoftAuth.AuthException, String.valueOf(thrown.getCause()));
            MicrosoftAuth.AuthException auth = (MicrosoftAuth.AuthException) thrown.getCause();
            assertEquals("logged_out_during_login", auth.errorCode());
            assertNoLoginSecrets(auth.getMessage());

            JsonObject state = stateOnDisk();
            assertNotEquals(tokenAfterLoginC, state.get("logoutRevision").getAsString(), "登录 C 后再退出也要推进退出标识");
            assertTrue(state.get("legacyImportDone").getAsBoolean(), state.toString());
            assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status());
            assertNull(AccountStore.loadAccount());
            assertFalse(Files.exists(AccountStore.storePath()));
            Child fresh = runChild("load", 25);
            assertEquals(0, fresh.exitValue(), fresh.output());
            assertTrue(fresh.output().contains("HELPER_RESULT action=load status=MISSING name=null uuid=null"),
                    fresh.output());
            assertEquals(1, http.profileCalls.get());
            assertEquals(1, http.mcLoginCalls.get());
        } finally {
            http.profileRelease.countDown();
            http.tokenRelease.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void emptyAccountLoginIsSupersededByAnotherProcessLogin() throws Exception {
        assertNoSavedAccount();
        http.profileArrived = new CountDownLatch(1);
        http.profileRelease = new CountDownLatch(1);
        http.profileName = "SampleA";
        http.profileUuid = UUID_A;
        http.mcAccess = ACCESS_A;
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<AccountInfo> pending = pool.submit(() -> service.completeMicrosoftLogin(CLIENT_ID,
                    new MicrosoftToken("fake-ms-access-parent-login", "fake-refresh-parent-login", 3600)));
            await(http.profileArrived, "父进程已进入读取 MC 档案");
            Child loginC = runChild("login-c", 25);
            assertEquals(0, loginC.exitValue(), loginC.output());
            AccountStore.StoredAccount c = diskAccount();
            assertEquals("SampleC", c.name());
            assertEquals(ACCESS_C, c.accessToken());
            byte[] cBytes = Files.readAllBytes(AccountStore.storePath());

            http.profileRelease.countDown();
            ExecutionException thrown = assertThrows(ExecutionException.class,
                    () -> pending.get(15, TimeUnit.SECONDS));
            assertTrue(thrown.getCause() instanceof MicrosoftAuth.AuthException, String.valueOf(thrown.getCause()));
            MicrosoftAuth.AuthException auth = (MicrosoftAuth.AuthException) thrown.getCause();
            assertEquals("login_superseded", auth.errorCode(), "只有新登录时保留原有 login_superseded 语义");
            assertNoLoginSecrets(auth.getMessage());

            assertArrayEquals(cBytes, Files.readAllBytes(AccountStore.storePath()), "旧登录不得覆盖 C");
            AccountStore.StoredAccount after = diskAccount();
            assertEquals("SampleC", after.name());
            assertEquals(ACCESS_C, after.accessToken());
            assertEquals(REFRESH_C, after.refreshToken());
            Child fresh = runChild("load", 25);
            assertEquals(0, fresh.exitValue(), fresh.output());
            assertTrue(fresh.output().contains("HELPER_RESULT action=load status=OK name=SampleC uuid=" + UUID_C),
                    fresh.output());
            assertEquals(1, http.profileCalls.get());
        } finally {
            http.profileRelease.countDown();
            http.tokenRelease.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void emptyAccountLoginAndFreshLoginAfterLogoutSucceedWithoutConcurrency() throws Exception {
        assertNoSavedAccount();
        configureParentLogin("SampleA", UUID_A, ACCESS_A);
        AccountInfo first = service.completeMicrosoftLogin(CLIENT_ID,
                new MicrosoftToken("fake-ms-access-parent-login", REFRESH_A, 3600));
        assertNotNull(first);
        assertEquals("SampleA", first.username());
        assertEquals(UUID_A, first.uuid());
        assertEquals(ACCESS_A, first.accessToken());
        AccountStore.StoredAccount onDisk = diskAccount();
        assertEquals("SampleA", onDisk.name());
        assertEquals(REFRESH_A, onDisk.refreshToken());
        Child loaded = runChild("load", 25);
        assertTrue(loaded.output().contains("HELPER_RESULT action=load status=OK name=SampleA uuid=" + UUID_A),
                loaded.output());

        for (int round = 1; round <= 2; round++) {
            String tokenBefore = stateTokenOnDisk();
            service.logout();
            assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status());
            assertFalse(Files.exists(AccountStore.storePath()));
            assertNotEquals(tokenBefore, stateOnDisk().get("logoutRevision").getAsString(), "每次成功退出都要换新标识");
            Child afterLogout = runChild("load", 25);
            assertTrue(afterLogout.output().contains("HELPER_RESULT action=load status=MISSING name=null uuid=null"),
                    afterLogout.output());

            // 退出完成后全新发起的登录：读取到新的退出标识，提交匹配，正常保存并返回
            configureParentLogin("SampleA", UUID_A, ACCESS_A2);
            AccountInfo fresh = service.completeMicrosoftLogin(CLIENT_ID,
                    new MicrosoftToken("fake-ms-access-parent-login", REFRESH_A2, 3600));
            assertNotNull(fresh);
            assertEquals("SampleA", fresh.username());
            assertEquals(UUID_A, fresh.uuid());
            assertEquals(ACCESS_A2, fresh.accessToken());
            AccountStore.StoredAccount saved = diskAccount();
            assertEquals(ACCESS_A2, saved.accessToken());
            assertEquals(REFRESH_A2, saved.refreshToken());
            Child reloaded = runChild("load", 25);
            assertTrue(reloaded.output().contains("HELPER_RESULT action=load status=OK name=SampleA uuid=" + UUID_A),
                    reloaded.output());
        }
    }

    @Test
    void staleEmptyAccountLoginCannotOverwriteFreshLoginAfterLogout() throws Exception {
        assertNoSavedAccount();
        http.profileArrived = new CountDownLatch(1);
        CountDownLatch oldRelease = new CountDownLatch(1);
        http.profileRelease = oldRelease;
        http.profileName = "SampleA";
        http.profileUuid = UUID_A;
        http.mcAccess = ACCESS_A;
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<AccountInfo> stale = pool.submit(() -> service.completeMicrosoftLogin(CLIENT_ID,
                    new MicrosoftToken("fake-ms-access-parent-login", "fake-refresh-parent-login", 3600)));
            await(http.profileArrived, "旧登录已进入读取 MC 档案");
            Child logout = runChild("logout", 25);
            assertEquals(0, logout.exitValue(), logout.output());
            assertTrue(logout.output().contains("已退出正版账号"), logout.output());
            assertFalse(Files.exists(AccountStore.storePath()));

            configureParentLogin("SampleA", UUID_A, ACCESS_A2);
            AccountInfo freshResult = service.completeMicrosoftLogin(CLIENT_ID,
                    new MicrosoftToken("fake-ms-access-parent-login", REFRESH_A2, 3600));
            assertNotNull(freshResult);
            assertEquals("SampleA", freshResult.username());
            assertEquals(ACCESS_A2, freshResult.accessToken());
            AccountStore.StoredAccount a2 = diskAccount();
            assertEquals(ACCESS_A2, a2.accessToken());
            assertEquals(REFRESH_A2, a2.refreshToken());
            byte[] a2Bytes = Files.readAllBytes(AccountStore.storePath());

            oldRelease.countDown();
            ExecutionException thrown = assertThrows(ExecutionException.class,
                    () -> stale.get(15, TimeUnit.SECONDS));
            assertTrue(thrown.getCause() instanceof MicrosoftAuth.AuthException, String.valueOf(thrown.getCause()));
            MicrosoftAuth.AuthException auth = (MicrosoftAuth.AuthException) thrown.getCause();
            assertEquals("login_superseded", auth.errorCode());
            assertNoLoginSecrets(auth.getMessage());

            assertArrayEquals(a2Bytes, Files.readAllBytes(AccountStore.storePath()), "旧登录不得覆盖退出后的新登录 A2");
            AccountStore.StoredAccount after = diskAccount();
            assertEquals(ACCESS_A2, after.accessToken());
            assertEquals(REFRESH_A2, after.refreshToken());
            Child reloaded = runChild("load", 25);
            assertTrue(reloaded.output().contains("HELPER_RESULT action=load status=OK name=SampleA uuid=" + UUID_A),
                    reloaded.output());
            assertEquals(2, http.profileCalls.get());
        } finally {
            oldRelease.countDown();
            http.tokenRelease.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    // ===== 9) 首次迁移旧目录：账号一次性导入与退出 / 换号共用状态规则 =====

    private static String legacyAccountJson() {
        return "{\"type\":\"microsoft\",\"name\":\"" + LEGACY_NAME + "\",\"uuid\":\"" + LEGACY_UUID
                + "\",\"accessToken\":\"" + LEGACY_ACCESS + "\",\"refreshToken\":\"" + LEGACY_REFRESH
                + "\",\"xuid\":\"9\",\"acquiredAtMillis\":1600000000000}";
    }

    /** 只准备旧目录：旧账号明文 + 非账号配置 / 嵌套文件。自动化同步不依赖文件数量或复制速度。 */
    private void seedLegacyHome(int fixtureFiles) throws IOException {
        Path legacy = legacyDir();
        Files.createDirectories(legacy);
        for (int i = 0; i < fixtureFiles; i++) {
            Files.writeString(legacy.resolve(String.format("00-file-%03d", i)), "fixture-" + i, StandardCharsets.UTF_8);
        }
        Files.createDirectories(legacy.resolve("nested"));
        Files.writeString(legacy.resolve("nested").resolve("settings.txt"), "nested-settings", StandardCharsets.UTF_8);
        Files.writeString(legacy.resolve("config.json"), "{\"legacyConfig\":true}", StandardCharsets.UTF_8);
        Files.writeString(legacy.resolve("account.json"), legacyAccountJson(), StandardCharsets.UTF_8);
    }

    private void assertLegacyNonAccountConfigCopied() throws IOException {
        assertEquals("{\"legacyConfig\":true}",
                Files.readString(newDir().resolve("config.json"), StandardCharsets.UTF_8), "非账号配置应复制到新目录");
        assertEquals("nested-settings",
                Files.readString(newDir().resolve("nested").resolve("settings.txt"), StandardCharsets.UTF_8));
    }

    @Test
    void firstRunConfigStopsBeforeLegacyImportAndLogoutThenPreventsImport() throws Exception {
        seedLegacyHome(3);
        byte[] legacyBefore = Files.readAllBytes(legacyDir().resolve("account.json"));
        Child child = startChild("first-run-paused");
        try {
            assertTrue(child.awaitOutput("HELPER_FIRST_RUN_READY", 15000),
                    "子进程应完成首次目录初始化并停在放行点：" + child.output());
            assertTrue(Files.isDirectory(newDir()));
            assertLegacyNonAccountConfigCopied();
            assertFalse(Files.exists(newDir().resolve("account.json")), "首次目录初始化不得把旧账号文件直接复制进新目录");
            assertTrue(Files.isRegularFile(legacyDir().resolve("account.json")), "旧目录账号文件不得被迁移删除");

            // 父进程在旧账号导入前成功退出（与子进程是不同 JVM）
            service.logout();
            assertFalse(Files.exists(AccountStore.storePath()));
            JsonObject state = stateOnDisk();
            assertNotEquals("initial", state.get("logoutRevision").getAsString());
            assertTrue(state.get("legacyImportDone").getAsBoolean(), state.toString());

            child.releaseInput();
            assertTrue(child.waitFor(25), "放行后子进程应结束：" + child.output());
            assertEquals(0, child.exitValue(), child.output());
            assertTrue(child.output().contains("HELPER_RESULT action=first-run-paused status=MISSING name=null uuid=null"),
                    "退出后放行的导入不得把旧账号读回来：" + child.output());
            assertFalse(Files.exists(AccountStore.storePath()));

            Child fresh = runChild("load", 25);
            assertEquals(0, fresh.exitValue(), fresh.output());
            assertTrue(fresh.output().contains("HELPER_RESULT action=load status=MISSING name=null uuid=null"),
                    "全新 JVM 重读应为无账号：" + fresh.output());
            assertFalse(Files.exists(newDir().resolve("account.json")));
            assertTrue(Files.isRegularFile(legacyDir().resolve("account.json")), "旧目录数据保留，不整目录删除");
            assertArrayEquals(legacyBefore, Files.readAllBytes(legacyDir().resolve("account.json")));
            assertLegacyNonAccountConfigCopied();
        } finally {
            child.releaseInput();
            child.destroy();
        }
    }

    @Test
    void firstRunImportCompletingAfterLogoutWindowCannotOverrideLogout() throws Exception {
        seedLegacyHome(400);
        byte[] legacyBefore = Files.readAllBytes(legacyDir().resolve("account.json"));
        Child migration = startChild("first-run-config");
        try {
            awaitDirectory(newDir(), 15000);
            // 目录刚创建、旧目录复制仍在进行时，父进程成功退出；退出结果不依赖复制速度
            service.logout();
            assertTrue(migration.waitFor(30), "首次目录初始化应结束：" + migration.output());
            assertEquals(0, migration.exitValue(), migration.output());
            assertTrue(migration.output().contains("HELPER_RESULT action=first-run-config dir=" + newDir()),
                    migration.output());

            assertFalse(Files.exists(newDir().resolve("account.json")), "目录复制结束后不得出现旧账号文件");
            assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status());
            Child fresh = runChild("load", 25);
            assertTrue(fresh.output().contains("HELPER_RESULT action=load status=MISSING name=null uuid=null"),
                    fresh.output());
            assertFalse(Files.exists(AccountStore.storePath()));
            assertTrue(Files.isDirectory(legacyDir()), "旧目录不能因迁移或退出被整体删除");
            assertTrue(Files.isRegularFile(legacyDir().resolve("account.json")));
            assertArrayEquals(legacyBefore, Files.readAllBytes(legacyDir().resolve("account.json")));
            assertLegacyNonAccountConfigCopied();
            assertTrue(Files.isRegularFile(newDir().resolve("00-file-399")), "非账号配置文件应完成复制");
        } finally {
            migration.destroy();
        }
    }

    @Test
    void firstRunImportKeepsOnlyNewAccountWhenLoginCompletesFirst() throws Exception {
        seedLegacyHome(3);
        byte[] legacyBefore = Files.readAllBytes(legacyDir().resolve("account.json"));
        Child child = startChild("first-run-paused");
        try {
            assertTrue(child.awaitOutput("HELPER_FIRST_RUN_READY", 15000), child.output());
            assertFalse(Files.exists(newDir().resolve("account.json")));

            configureParentLogin("SampleC", UUID_C, ACCESS_C);
            AccountInfo c = service.completeMicrosoftLogin(CLIENT_ID,
                    new MicrosoftToken("fake-ms-access-parent-login", REFRESH_C, 3600));
            assertNotNull(c);
            assertEquals("SampleC", c.username());
            assertEquals(UUID_C, c.uuid());
            assertEquals(ACCESS_C, c.accessToken());
            AccountStore.StoredAccount onDisk = diskAccount();
            assertEquals("SampleC", onDisk.name());
            assertEquals(REFRESH_C, onDisk.refreshToken());
            byte[] cBytes = Files.readAllBytes(AccountStore.storePath());

            child.releaseInput();
            assertTrue(child.waitFor(25), child.output());
            assertEquals(0, child.exitValue(), child.output());
            assertTrue(child.output().contains("HELPER_RESULT action=first-run-paused status=OK name=SampleC uuid=" + UUID_C),
                    "已有新账号时不得再导入旧账号：" + child.output());
            assertArrayEquals(cBytes, Files.readAllBytes(AccountStore.storePath()), "迁移收尾不得覆盖已登录的 C");
            AccountStore.StoredAccount after = diskAccount();
            assertEquals("SampleC", after.name());
            assertEquals(ACCESS_C, after.accessToken());
            assertEquals(REFRESH_C, after.refreshToken());

            Child fresh = runChild("load", 25);
            assertEquals(0, fresh.exitValue(), fresh.output());
            assertTrue(fresh.output().contains("HELPER_RESULT action=load status=OK name=SampleC uuid=" + UUID_C),
                    fresh.output());
            assertArrayEquals(cBytes, Files.readAllBytes(AccountStore.storePath()));
            // 登录开始时若已导入旧账号，随后也必须被 C 完整取代；最终磁盘上只能有 C
            String finalText = Files.readString(AccountStore.storePath(), StandardCharsets.UTF_8);
            assertFalse(finalText.contains(LEGACY_NAME), "最终磁盘不得保留旧账号身份");
            assertFalse(finalText.contains(LEGACY_ACCESS));
            assertFalse(finalText.contains(LEGACY_REFRESH));
            AccountStore.LoadResult loaded = AccountStore.load();
            assertEquals(AccountStore.LoadStatus.OK, loaded.status());
            assertEquals("SampleC", loaded.account().name());
            assertEquals(REFRESH_C, loaded.account().refreshToken());
            if (Files.exists(legacyDir().resolve("account.json"))) {
                // 若旧文件未被一致的导入清理掉，必须原样保留并继续提醒手动处理
                assertArrayEquals(legacyBefore, Files.readAllBytes(legacyDir().resolve("account.json")));
                assertNotNull(loaded.message());
                assertTrue(loaded.message().contains("明文"), loaded.message());
                assertTrue(loaded.message().contains("手动删除"), loaded.message());
                assertFalse(loaded.message().contains(LEGACY_ACCESS));
                assertFalse(loaded.message().contains(LEGACY_REFRESH));
            } else {
                assertFalse(Files.exists(legacyDir().resolve("account.json")));
            }
        } finally {
            child.releaseInput();
            child.destroy();
        }
    }

    @Test
    void firstRunImportEncryptsLegacyAccountAndCopiesNonAccountConfig() throws Exception {
        seedLegacyHome(3);
        Child child = startChild("first-run-paused");
        try {
            assertTrue(child.awaitOutput("HELPER_FIRST_RUN_READY", 15000), child.output());
            assertFalse(Files.exists(AccountStore.storePath()));
            child.releaseInput();
            assertTrue(child.waitFor(30), child.output());
            assertEquals(0, child.exitValue(), child.output());
            String out = child.output();
            assertTrue(out.contains("HELPER_RESULT action=first-run-paused status=OK name=" + LEGACY_NAME
                    + " uuid=" + LEGACY_UUID), out);
            assertTrue(out.contains("hasMessage=false"), "正常首次导入不应有残留告警：" + out);

            String onDisk = Files.readString(AccountStore.storePath(), StandardCharsets.UTF_8);
            assertFalse(onDisk.contains(LEGACY_ACCESS), "新目录账号文件不得保留明文令牌");
            assertFalse(onDisk.contains(LEGACY_REFRESH), "新目录账号文件不得保留明文令牌");
            assertTrue(onDisk.contains("\"version\": 2"), onDisk);
            assertTrue(onDisk.contains("\"protection\": \"dpapi\""), onDisk);
            assertTrue(onDisk.contains("\"sealed\""), onDisk);
            JsonObject obj = JsonParser.parseString(onDisk).getAsJsonObject();
            String revision = obj.get("revision").getAsString();
            assertFalse(revision.isBlank());

            assertFalse(Files.exists(legacyDir().resolve("account.json")),
                    "与导入源完全一致的旧明文副本在导入成功后清理");
            assertTrue(Files.isDirectory(legacyDir()), "旧目录本身保留");
            assertLegacyNonAccountConfigCopied();
            JsonObject state = stateOnDisk();
            assertTrue(state.get("legacyImportDone").getAsBoolean(), state.toString());
            assertFalse(state.get("logoutRevision").getAsString().isBlank());

            Child fresh = runChild("load", 25);
            assertEquals(0, fresh.exitValue(), fresh.output());
            assertTrue(fresh.output().contains("HELPER_RESULT action=load status=OK name=" + LEGACY_NAME
                    + " uuid=" + LEGACY_UUID), "全新 JVM 应能用 DPAPI 解密导入的账号：" + fresh.output());
            AccountStore.AccountSnapshot snapshot = AccountStore.loadSnapshot();
            assertEquals(AccountStore.LoadStatus.OK, snapshot.status(), String.valueOf(snapshot.result().message()));
            assertEquals(LEGACY_NAME, snapshot.account().name());
            assertEquals(LEGACY_UUID, snapshot.account().uuid());
            assertEquals(LEGACY_ACCESS, snapshot.account().accessToken());
            assertEquals(LEGACY_REFRESH, snapshot.account().refreshToken());
            assertEquals(revision, snapshot.revision());
            byte[] afterImport = Files.readAllBytes(AccountStore.storePath());
            assertEquals(AccountStore.LoadStatus.OK, AccountStore.load().status());
            assertArrayEquals(afterImport, Files.readAllBytes(AccountStore.storePath()), "再次读取不应重写已导入账号");
        } finally {
            child.releaseInput();
            child.destroy();
        }
    }

    @Test
    void firstRunImportCompletesThenLogoutInAnotherProcessLeavesNoAccount() throws Exception {
        seedLegacyHome(2);
        Child imported = runChild("load", 30);
        assertEquals(0, imported.exitValue(), imported.output());
        assertTrue(imported.output().contains("HELPER_RESULT action=load status=OK name=" + LEGACY_NAME
                + " uuid=" + LEGACY_UUID), "首次读取应导入旧账号：" + imported.output());
        String onDisk = Files.readString(AccountStore.storePath(), StandardCharsets.UTF_8);
        assertTrue(onDisk.contains("\"version\": 2"));
        assertTrue(onDisk.contains("\"protection\": \"dpapi\""));
        assertFalse(onDisk.contains(LEGACY_ACCESS));
        String tokenAfterImport = stateOnDisk().get("logoutRevision").getAsString();

        // 另一个进程（父 JVM）在导入完成后再退出
        service.logout();
        assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status());
        assertFalse(Files.exists(AccountStore.storePath()));
        assertNotEquals(tokenAfterImport, stateOnDisk().get("logoutRevision").getAsString());
        Child fresh = runChild("load", 25);
        assertTrue(fresh.output().contains("HELPER_RESULT action=load status=MISSING name=null uuid=null"),
                fresh.output());
        Child again = runChild("load", 25);
        assertTrue(again.output().contains("HELPER_RESULT action=load status=MISSING name=null uuid=null"),
                again.output());
    }

    @Test
    void firstRunImportCompletesThenLoginInAnotherProcessKeepsNewAccount() throws Exception {
        seedLegacyHome(2);
        Child imported = runChild("load", 30);
        assertTrue(imported.output().contains("HELPER_RESULT action=load status=OK name=" + LEGACY_NAME
                + " uuid=" + LEGACY_UUID), imported.output());

        configureParentLogin("SampleC", UUID_C, ACCESS_C);
        AccountInfo c = service.completeMicrosoftLogin(CLIENT_ID,
                new MicrosoftToken("fake-ms-access-parent-login", REFRESH_C, 3600));
        assertNotNull(c);
        assertEquals("SampleC", c.username());
        assertEquals(UUID_C, c.uuid());
        assertEquals(ACCESS_C, c.accessToken());
        AccountStore.StoredAccount after = diskAccount();
        assertEquals("SampleC", after.name());
        assertEquals(UUID_C, after.uuid());
        assertEquals(ACCESS_C, after.accessToken());
        assertEquals(REFRESH_C, after.refreshToken());
        byte[] cBytes = Files.readAllBytes(AccountStore.storePath());

        Child fresh = runChild("load", 25);
        assertTrue(fresh.output().contains("HELPER_RESULT action=load status=OK name=SampleC uuid=" + UUID_C),
                fresh.output());
        assertArrayEquals(cBytes, Files.readAllBytes(AccountStore.storePath()));
    }

    @Test
    void logoutBeforeAnyImportNeverImportsRemainingLegacyAccount() throws Exception {
        seedLegacyHome(2);
        byte[] legacyBefore = Files.readAllBytes(legacyDir().resolve("account.json"));
        service.logout();
        assertFalse(Files.exists(AccountStore.storePath()), "退出不得把旧目录账号复制或导入新目录");
        assertTrue(stateOnDisk().get("legacyImportDone").getAsBoolean());
        assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status());
        Child fresh = runChild("load", 25);
        assertTrue(fresh.output().contains("HELPER_RESULT action=load status=MISSING name=null uuid=null"),
                fresh.output());
        Child again = runChild("load", 25);
        assertTrue(again.output().contains("HELPER_RESULT action=load status=MISSING name=null uuid=null"),
                again.output());
        assertFalse(Files.exists(AccountStore.storePath()), "退出后即使旧目录里仍有旧账号也不能回流");
        assertTrue(Files.isRegularFile(legacyDir().resolve("account.json")), "旧账号文件保留，仅提醒手动处理");
        assertArrayEquals(legacyBefore, Files.readAllBytes(legacyDir().resolve("account.json")));
    }

    /** 新目录里除账号文件本身外还可能有状态文件；在读取账号前按不区分大小写检查根目录。 */
    private void assertNoAccountFileInNewDirBeforeRead() throws IOException {
        assertTrue(Files.isDirectory(newDir()), "首次退出或迁移后应存在配置目录");
        try (var entries = Files.list(newDir())) {
            List<String> names = entries.map(p -> p.getFileName().toString()).toList();
            for (String name : names) {
                String lower = name.toLowerCase(Locale.ROOT);
                boolean accountEntry = "account.json".equals(lower) || lower.matches("account\\.json[0-9]+\\.tmp");
                assertFalse(accountEntry, "读取账号之前新目录不得出现账号文件：" + name);
            }
        }
    }

    private void assertLogoutThenFirstRunConfigLeavesLoggedOut(String legacyFileName) throws Exception {
        Path legacy = legacyDir();
        Files.createDirectories(legacy);
        Path legacyAccount = legacy.resolve(legacyFileName);
        Files.writeString(legacyAccount, legacyAccountJson(), StandardCharsets.UTF_8);
        Files.writeString(legacy.resolve("config.json"), "{\"legacyConfig\":true}", StandardCharsets.UTF_8);
        byte[] legacyBefore = Files.readAllBytes(legacyAccount);

        // 1) 真实 CLI 退出：留下状态文件并清除待导入标记，不读取/迁移旧账号
        Child logout = runChild("logout", 25);
        assertEquals(0, logout.exitValue(), "CLI logout 应返回 0：" + logout.output());
        assertTrue(logout.output().contains("已退出正版账号"), logout.output());
        assertTrue(logout.output().contains("HELPER_OK action=logout"), logout.output());
        assertNoAccountFileInNewDirBeforeRead();
        Path state = newDir().resolve("account.state.json");
        assertTrue(Files.isRegularFile(state), "退出应写入账号状态文件");
        byte[] stateAfterLogout = Files.readAllBytes(state);
        JsonObject stateJson = JsonParser.parseString(new String(stateAfterLogout, StandardCharsets.UTF_8))
                .getAsJsonObject();
        assertNotEquals("initial", stateJson.get("logoutRevision").getAsString());
        assertTrue(stateJson.get("legacyImportDone").getAsBoolean(), stateJson.toString());
        assertTrue(Files.isRegularFile(legacyAccount), "旧目录账号应保留供提醒，不整目录删除");
        assertArrayEquals(legacyBefore, Files.readAllBytes(legacyAccount));
        assertFalse(Files.exists(newDir().resolve("config.json")), "退出本身不复制普通配置");

        // 2) 另一个 JVM 只做目录初始化/普通配置复制，不读取账号
        Child migration = runChild("first-run-config", 25);
        assertEquals(0, migration.exitValue(), migration.output());
        assertTrue(migration.output().contains("HELPER_RESULT action=first-run-config dir=" + newDir()),
                migration.output());
        assertNoAccountFileInNewDirBeforeRead();
        assertArrayEquals(stateAfterLogout, Files.readAllBytes(state), "退出生成的账号状态文件内容不得被迁移覆盖");
        assertEquals("{\"legacyConfig\":true}", Files.readString(newDir().resolve("config.json"), StandardCharsets.UTF_8),
                "普通配置仍按原样复制");
        assertTrue(Files.isRegularFile(legacyAccount));
        assertArrayEquals(legacyBefore, Files.readAllBytes(legacyAccount));

        // 3) 再起全新 JVM 执行真实 CLI account：必须仍未登录，状态文件保持退出时内容
        Child account = runChild("account", 30);
        assertEquals(0, account.exitValue(), "CLI account 应返回 0：" + account.output());
        assertTrue(account.output().contains("HELPER_OK action=account"), account.output());
        assertTrue(account.output().contains("尚未登录正版账号"), "退出并迁移后新进程应仍未登录：" + account.output());
        assertFalse(account.output().contains("已登录: " + LEGACY_NAME), account.output());
        assertFalse(account.output().contains(LEGACY_UUID), account.output());
        assertNoAccountFileInNewDirBeforeRead();
        assertArrayEquals(stateAfterLogout, Files.readAllBytes(state), "退出后的状态文件不得被读取或迁移改写");
        assertTrue(Files.isRegularFile(legacyAccount), "旧账号文件保留并持续提醒");
    }

    @Test
    void cliLogoutThenFirstRunConfigSkipsLowercaseLegacyAccountAndStaysLoggedOut() throws Exception {
        assertLogoutThenFirstRunConfigLeavesLoggedOut("account.json");
    }

    @Test
    void cliLogoutThenFirstRunConfigSkipsMixedCaseLegacyAccountAndStaysLoggedOut() throws Exception {
        assertLogoutThenFirstRunConfigLeavesLoggedOut("Account.json");
    }

    @Test
    void legacyImportRetriesAfterWriteFailureWithoutConsumingPendingImport() throws Exception {
        seedLegacyHome(2);
        Child init = runChild("first-run-config", 25);
        assertEquals(0, init.exitValue(), init.output());
        assertTrue(init.output().contains("HELPER_RESULT action=first-run-config dir=" + newDir()), init.output());
        assertFalse(Files.exists(AccountStore.storePath()), "首次目录初始化不应写出账号文件");
        assertLegacyNonAccountConfigCopied();
        byte[] legacyBefore = Files.readAllBytes(legacyDir().resolve("account.json"));

        Path obstacle = AccountStore.storePath();
        Path occupant = obstacle.resolve("keep.txt");
        Files.createDirectories(obstacle);
        Files.writeString(occupant, "keep-me", StandardCharsets.UTF_8);
        try {
            Child failed = runChild("load", 30);
            assertEquals(0, failed.exitValue(), failed.output());
            assertTrue(failed.output().contains("HELPER_RESULT action=load status=LEGACY_UNPROTECTED name=" + LEGACY_NAME
                    + " uuid=" + LEGACY_UUID), "写盘失败时账号仍可用并提示未加密：" + failed.output());
            assertTrue(Files.isRegularFile(legacyDir().resolve("account.json")), "导入失败不得删除旧数据");
            assertArrayEquals(legacyBefore, Files.readAllBytes(legacyDir().resolve("account.json")));
            assertEquals("keep-me", Files.readString(occupant, StandardCharsets.UTF_8));
            Path state = newDir().resolve("account.state.json");
            if (Files.exists(state)) {
                JsonObject obj = JsonParser.parseString(Files.readString(state, StandardCharsets.UTF_8)).getAsJsonObject();
                assertFalse(obj.get("legacyImportDone").getAsBoolean(), "导入失败不得标记完成");
            }
        } finally {
            Files.deleteIfExists(occupant);
            Files.deleteIfExists(obstacle);
        }

        Child retried = runChild("load", 30);
        assertEquals(0, retried.exitValue(), retried.output());
        assertTrue(retried.output().contains("HELPER_RESULT action=load status=OK name=" + LEGACY_NAME
                + " uuid=" + LEGACY_UUID), "障碍排除后下一次进程应重试加密导入：" + retried.output());
        String onDisk = Files.readString(AccountStore.storePath(), StandardCharsets.UTF_8);
        assertTrue(onDisk.contains("\"version\": 2"));
        assertTrue(onDisk.contains("\"protection\": \"dpapi\""));
        assertFalse(onDisk.contains(LEGACY_ACCESS));
        assertFalse(onDisk.contains(LEGACY_REFRESH));
        assertFalse(Files.exists(legacyDir().resolve("account.json")));
        assertTrue(stateOnDisk().get("legacyImportDone").getAsBoolean());
        Child fresh = runChild("load", 25);
        assertTrue(fresh.output().contains("HELPER_RESULT action=load status=OK name=" + LEGACY_NAME
                + " uuid=" + LEGACY_UUID), fresh.output());
    }

    // ===== 子进程管理 =====

    private Child startChild(String action, String... extra) throws IOException {
        String java = Path.of(System.getProperty("java.home"), "bin", isWindows() ? "java.exe" : "java").toString();
        List<String> cmd = new ArrayList<>(List.of(
                java,
                "-Duser.home=" + home,
                "-Dfile.encoding=UTF-8",
                "-Dsun.stdout.encoding=UTF-8",
                "-Dsun.stderr.encoding=UTF-8",
                "-cp", childClasspath(),
                CrossProcessAccountHelper.class.getName(),
                action,
                gameDir.toString()));
        cmd.addAll(List.of(extra));
        ProcessBuilder builder = new ProcessBuilder(cmd);
        builder.directory(gameDir.toFile());
        builder.redirectErrorStream(true);
        Child child = new Child(builder.start());
        children.add(child);
        return child;
    }

    private Child runChild(String action, long timeoutSeconds) throws Exception {
        Child child = startChild(action);
        if (!child.waitFor(timeoutSeconds)) {
            child.destroy();
            throw new AssertionError("子进程执行 " + action + " 超时，已输出：" + child.output());
        }
        return child;
    }

    private static String childClasspath() {
        LinkedHashSet<String> entries = new LinkedHashSet<>();
        for (String entry : System.getProperty("java.class.path", "").split(Pattern.quote(File.pathSeparator))) {
            if (!entry.isBlank()) {
                entries.add(entry);
            }
        }
        addCodeSource(entries, CrossProcessAccountTest.class);
        addCodeSource(entries, AccountStore.class);
        addCodeSource(entries, Gson.class);
        try {
            addCodeSource(entries, Class.forName("com.sun.jna.Native"));
        } catch (ClassNotFoundException ignored) {
            // 账号流程不依赖 JNA；没有时不影响子进程
        }
        entries.add(cliClassesDir().toString());
        return String.join(File.pathSeparator, entries);
    }

    private static String baseClasspath() {
        LinkedHashSet<String> entries = new LinkedHashSet<>();
        String current = System.getProperty("java.class.path", "");
        for (String entry : current.split(Pattern.quote(File.pathSeparator))) {
            if (!entry.isBlank()) {
                entries.add(entry);
            }
        }
        addCodeSource(entries, CrossProcessAccountTest.class);
        addCodeSource(entries, AccountStore.class);
        addCodeSource(entries, Gson.class);
        try {
            addCodeSource(entries, Class.forName("com.sun.jna.Native"));
        } catch (ClassNotFoundException ignored) {
            // 账号流程不依赖 JNA；没有时不影响子进程
        }
        return String.join(File.pathSeparator, entries);
    }

    private static void addCodeSource(LinkedHashSet<String> entries, Class<?> type) {
        try {
            var source = type.getProtectionDomain().getCodeSource();
            if (source == null || source.getLocation() == null) {
                return;
            }
            entries.add(Path.of(source.getLocation().toURI()).toString());
        } catch (Exception e) {
            throw new IllegalStateException("无法定位类路径：" + type.getName(), e);
        }
    }

    private static volatile Path cliClassesDir;

    /**
     * 子进程通过反射调用真实 CLI Main。core 测试的运行时类路径里没有 cli 模块，所以这里把当前
     * 工作区的 cli 源码直接编译到临时目录加入子进程类路径：不依赖 :cli:compileJava 的任务顺序，
     * 也不会误用旧的构建产物。
     */
    private static synchronized Path cliClassesDir() {
        if (cliClassesDir != null) {
            return cliClassesDir;
        }
        Path workspace = findWorkspaceRoot();
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (workspace != null && compiler != null) {
            try {
                Path out = Files.createTempDirectory("npl-cross-process-cli-");
                Runtime.getRuntime().addShutdownHook(new Thread(() -> deleteTree(out), "npl-cli-classes-cleanup"));
                Path cliMain = workspace.resolve("cli").resolve("src").resolve("main").resolve("java")
                        .resolve("com").resolve("yjx").resolve("launcher").resolve("cli");
                ByteArrayOutputStream errors = new ByteArrayOutputStream();
                int code;
                try (PrintStream err = new PrintStream(errors, true, StandardCharsets.UTF_8)) {
                    code = compiler.run(null, null, err,
                            "-encoding", "UTF-8",
                            "-classpath", baseClasspath(),
                            "-d", out.toString(),
                            cliMain.resolve("Main.java").toString(),
                            cliMain.resolve("ResourceCommand.java").toString());
                }
                Path compiledMain = out.resolve("com").resolve("yjx").resolve("launcher").resolve("cli").resolve("Main.class");
                if (code != 0 || !Files.isRegularFile(compiledMain)) {
                    throw new IllegalStateException("编译 CLI 源码失败（退出码 " + code + "）："
                            + errors.toString(StandardCharsets.UTF_8));
                }
                cliClassesDir = out;
                return out;
            } catch (IOException e) {
                throw new IllegalStateException("无法为子进程准备 CLI 类目录", e);
            }
        }
        cliClassesDir = locateCompiledCliClasses();
        return cliClassesDir;
    }

    private static void deleteTree(Path root) {
        try (var walk = Files.walk(root)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 临时目录清理失败不影响测试结果
                }
            });
        } catch (IOException ignored) {
            // 临时目录清理失败不影响测试结果
        }
    }

    private static Path findWorkspaceRoot() {
        Path cursor = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        for (int i = 0; i < 4 && cursor != null; i++, cursor = cursor.getParent()) {
            if (Files.isRegularFile(cursor.resolve("cli").resolve("src").resolve("main").resolve("java")
                    .resolve("com").resolve("yjx").resolve("launcher").resolve("cli").resolve("Main.java"))) {
                return cursor;
            }
        }
        return null;
    }

    /** 编译器不可用时的退路：使用已编译的 cli 主类目录。 */
    private static Path locateCompiledCliClasses() {
        Path cursor = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        for (int i = 0; i < 4 && cursor != null; i++, cursor = cursor.getParent()) {
            Path candidate = cursor.resolve("cli").resolve("build").resolve("classes").resolve("java").resolve("main");
            if (Files.isRegularFile(candidate.resolve("com").resolve("yjx").resolve("launcher").resolve("cli").resolve("Main.class"))) {
                return candidate;
            }
        }
        throw new IllegalStateException("找不到 CLI 源码或已编译的 cli/build/classes/java/main，无法准备子进程类路径");
    }

    private static final class Child {
        final Process process;
        private final StringBuilder output = new StringBuilder();

        Child(Process process) {
            this.process = process;
            Thread reader = new Thread(() -> {
                try (BufferedReader in = new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = in.readLine()) != null) {
                        synchronized (this) {
                            output.append(line).append('\n');
                            notifyAll();
                        }
                    }
                } catch (IOException ignored) {
                    // 进程被销毁时流会关闭，忽略
                }
            }, "account-helper-output");
            reader.setDaemon(true);
            reader.start();
        }

        synchronized String output() {
            return output.toString();
        }

        synchronized boolean awaitOutput(String marker, long timeoutMillis) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
            while (output.indexOf(marker) < 0) {
                long remainMillis = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (remainMillis <= 0) {
                    return false;
                }
                wait(remainMillis);
            }
            return true;
        }

        boolean waitFor(long timeoutSeconds) throws InterruptedException {
            return process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        }

        boolean isAlive() {
            return process.isAlive();
        }

        int exitValue() {
            return process.exitValue();
        }

        void destroy() {
            if (!process.isAlive()) {
                return;
            }
            process.destroyForcibly();
            try {
                process.waitFor(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        /** 向子进程的标准输入写入一行，用于放行停在同步点的首次初始化动作。 */
        void releaseInput() {
            try {
                OutputStream in = process.getOutputStream();
                in.write('\n');
                in.flush();
            } catch (IOException ignored) {
                // 子进程已经退出时写入会失败，不影响断言
            }
        }
    }

    // ===== 父进程使用的假 HttpClient：只应答微软 / Xbox / Minecraft，并可在指定请求处暂停 =====

    private static final class ScriptedHttp extends HttpClient {

        final AtomicInteger tokenCalls = new AtomicInteger();
        final AtomicInteger xblCalls = new AtomicInteger();
        final AtomicInteger xstsCalls = new AtomicInteger();
        final AtomicInteger mcLoginCalls = new AtomicInteger();
        final AtomicInteger profileCalls = new AtomicInteger();

        volatile CountDownLatch tokenArrived;
        volatile CountDownLatch tokenRelease = new CountDownLatch(0);
        volatile CountDownLatch xblArrived;
        volatile CountDownLatch xblRelease = new CountDownLatch(0);
        volatile CountDownLatch profileArrived;
        volatile CountDownLatch profileRelease = new CountDownLatch(0);
        volatile String refreshResponseRefresh = ROTATED_REFRESH;
        volatile String profileName = "RefreshedPlayer";
        volatile String profileUuid = UUID_A;
        volatile String mcAccess = REFRESHED_ACCESS;
        volatile boolean failMcLogin;

        @Override
        public Optional<CookieHandler> cookieHandler() {
            return Optional.empty();
        }

        @Override
        public Optional<Duration> connectTimeout() {
            return Optional.empty();
        }

        @Override
        public Redirect followRedirects() {
            return Redirect.NEVER;
        }

        @Override
        public Optional<ProxySelector> proxy() {
            return Optional.empty();
        }

        @Override
        public SSLContext sslContext() {
            return null;
        }

        @Override
        public SSLParameters sslParameters() {
            return null;
        }

        @Override
        public Optional<Authenticator> authenticator() {
            return Optional.empty();
        }

        @Override
        public Version version() {
            return Version.HTTP_1_1;
        }

        @Override
        public Optional<Executor> executor() {
            return Optional.empty();
        }

        @Override
        public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
            throw new UnsupportedOperationException("测试用内存 HttpClient 只实现了 sendAsync");
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
            return CompletableFuture.completedFuture(respond(request));
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler,
                                                                HttpResponse.PushPromiseHandler<T> pushPromiseHandler) {
            return sendAsync(request, handler);
        }

        private static void pause(CountDownLatch arrived, CountDownLatch release) {
            if (arrived != null) {
                arrived.countDown();
            }
            if (release != null) {
                try {
                    if (!release.await(20, TimeUnit.SECONDS)) {
                        throw new AssertionError("等待放行超时");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("等待放行被中断", e);
                }
            }
        }

        @SuppressWarnings("unchecked")
        private <T> HttpResponse<T> respond(HttpRequest request) {
            String host = request.uri().getHost();
            String body;
            switch (host) {
                case "login.microsoftonline.com" -> {
                    tokenCalls.incrementAndGet();
                    pause(tokenArrived, tokenRelease);
                    body = "{\"access_token\":\"fake-ms-access-refreshed\",\"refresh_token\":\""
                            + refreshResponseRefresh + "\",\"expires_in\":3600}";
                }
                case "user.auth.xboxlive.com" -> {
                    xblCalls.incrementAndGet();
                    pause(xblArrived, xblRelease);
                    body = "{\"Token\":\"fake-xbl-token\",\"DisplayClaims\":{\"xui\":[{\"uhs\":\"1\",\"xid\":\"1\"}]}}";
                }
                case "xsts.auth.xboxlive.com" -> {
                    xstsCalls.incrementAndGet();
                    body = "{\"Token\":\"fake-xsts-token\"}";
                }
                case "api.minecraftservices.com" -> {
                    if (request.uri().getPath().contains("profile")) {
                        profileCalls.incrementAndGet();
                        pause(profileArrived, profileRelease);
                        body = "{\"id\":\"" + profileUuid + "\",\"name\":\"" + profileName + "\"}";
                    } else {
                        mcLoginCalls.incrementAndGet();
                        body = failMcLogin
                                ? "{\"error\":\"UNAUTHORIZED\",\"errorMessage\":\"fake minecraft login failure\"}"
                                : "{\"access_token\":\"" + mcAccess + "\",\"expires_in\":86400}";
                    }
                }
                default -> throw new AssertionError("测试中出现未模拟的主机：" + host);
            }
            String finalBody = body;
            HttpResponse<T> response = (HttpResponse<T>) java.lang.reflect.Proxy.newProxyInstance(
                    ScriptedHttp.class.getClassLoader(),
                    new Class<?>[]{HttpResponse.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "body" -> finalBody;
                        case "statusCode" -> 200;
                        case "uri" -> request.uri();
                        case "toString" -> "FakeHttpResponse[" + request.uri() + "]";
                        default -> null;
                    });
            return response;
        }
    }
}
