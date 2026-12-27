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
