package com.yjx.launcher;

import com.yjx.launcher.auth.AccountInfo;
import com.yjx.launcher.auth.AccountStore;
import com.yjx.launcher.auth.AccountStoreException;
import com.yjx.launcher.auth.MicrosoftAuth;
import com.yjx.launcher.auth.MicrosoftToken;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import java.io.IOException;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.DosFileAttributeView;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 账号流程的时序测试：登录取消与提交的先后、续期单飞、续期期间登出 / 新登录、写盘失败。
 *
 * <p>网络全部由内存里的 {@link FakeMicrosoftHttp} 应答，不访问任何真实服务；账号文件只读写
 * {@code @TempDir} 下的临时 user.home，使用系统 DPAPI 加解密的也都是明显的虚构数据。</p>
 */
class AccountConcurrencyTest {

    private static final String CLIENT_ID = "fake-client-id-for-unit-test";
    private static final String UUID_A = "11111111111111111111111111111111";
    private static final String UUID_B = "22222222222222222222222222222222";
    private static final String ACCESS_A = "fake-access-token-a-for-unit-test";
    private static final String REFRESH_A = "fake-refresh-token-a-for-unit-test";
    private static final String ACCESS_B = "fake-ms-access-token-b-for-unit-test";
    private static final String REFRESH_B = "fake-ms-refresh-token-b-for-unit-test";
    private static final String ROTATED_REFRESH = "rotated-fake-refresh";
    private static final String MC_ACCESS = "fake-mc-access-token";

    @TempDir
    Path tempDir;

    private String previousHome;
    private Path home;
    private LauncherService service;
    private FakeMicrosoftHttp http;

    @BeforeEach
    void setUp() throws IOException {
        previousHome = System.getProperty("user.home");
        home = tempDir.resolve("home");
        Files.createDirectories(home);
        System.setProperty("user.home", home.toString());
        Path gameDir = tempDir.resolve("game");
        Files.createDirectories(gameDir);
        service = new LauncherService(gameDir);
        http = new FakeMicrosoftHttp();
        service.useHttpClientForTests(http);
    }

    @AfterEach
    void tearDown() {
        if (service != null) {
            service.close();
        }
        if (previousHome == null) {
            System.clearProperty("user.home");
        } else {
            System.setProperty("user.home", previousHome);
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    private static AccountStore.StoredAccount accountA(long acquiredAtMillis) {
        return new AccountStore.StoredAccount("microsoft", "SampleA", UUID_A, ACCESS_A, REFRESH_A, "1",
                acquiredAtMillis);
    }

    private static MicrosoftToken tokenB() {
        return new MicrosoftToken(ACCESS_B, REFRESH_B, 3600);
    }

    private static void seedA(long acquiredAtMillis) throws Exception {
        AccountStore.save(new AccountStore.StoredAccount("microsoft", "SampleA", UUID_A,
                ACCESS_A, REFRESH_A, "1", acquiredAtMillis));
    }

    private static AccountStore.StoredAccount diskAccount() {
        AccountStore.LoadResult loaded = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, loaded.status(), "磁盘账号状态：" + loaded.message());
        assertNotNull(loaded.account());
        return loaded.account();
    }

    // ===== 登录取消与提交的先后 =====

    @Test
    void cancelledBeforeTokenExchangeKeepsPreviousAccount() throws Exception {
        long acquiredAt = System.currentTimeMillis();
        seedA(acquiredAt);
        AtomicInteger checks = new AtomicInteger();

        MicrosoftAuth.AuthException e = assertThrows(MicrosoftAuth.AuthException.class,
                () -> service.completeMicrosoftLogin(CLIENT_ID, tokenB(), () -> {
                    checks.incrementAndGet();
                    return true;
                }));

        assertEquals("login_cancelled", e.errorCode());
        assertEquals(MicrosoftAuth.AuthErrorKind.OTHER, e.kind());
        assertFalse(e.getMessage().contains(ACCESS_B));
        assertFalse(e.getMessage().contains(REFRESH_B));
        assertEquals(1, checks.get(), "入口检查已取消就不应继续往下走");
        assertEquals(0, http.tokenCalls.get());
        assertEquals(0, http.profileCalls.get(), "取消发生在换令牌之前，不应访问任何账号服务");
        AccountStore.LoadResult after = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, after.status());
        assertEquals(accountA(acquiredAt), after.account(), "旧账号 A 必须原样保留");
        assertNull(after.message());
        assertEquals("SampleA", service.savedAccountName());
        assertFalse(Files.readString(AccountStore.storePath(), StandardCharsets.UTF_8).contains("SampleB"));
    }

    @Test
    void cancelledAtCommitCheckKeepsPreviousAccountAndDoesNotSaveNewOne() throws Exception {
        long acquiredAt = System.currentTimeMillis();
        seedA(acquiredAt);
        http.profileNames = List.of("SampleB");
        AtomicInteger checks = new AtomicInteger();

        MicrosoftAuth.AuthException e = assertThrows(MicrosoftAuth.AuthException.class,
                () -> service.completeMicrosoftLogin(CLIENT_ID, tokenB(), () -> checks.incrementAndGet() >= 2));

        assertEquals("login_cancelled", e.errorCode());
        assertEquals(2, checks.get(), "入口检查返回 false，落盘前检查返回 true");
        assertEquals(0, http.tokenCalls.get());
        assertEquals(1, http.profileCalls.get(), "取消在提交检查点生效，但换取令牌的网络请求已经发生过");
        assertEquals(4, http.xblCalls.get() + http.xstsCalls.get() + http.mcLoginCalls.get() + http.profileCalls.get());
        AccountStore.LoadResult after = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, after.status());
        assertEquals(accountA(acquiredAt), after.account(), "提交检查时已取消：旧账号 A 不能被覆盖或清除");
        assertNull(after.message());
        assertEquals("SampleA", service.savedAccountName());
        String onDisk = Files.readString(AccountStore.storePath(), StandardCharsets.UTF_8);
        assertFalse(onDisk.contains("SampleB"), "B 不应落盘");
        assertEquals("SampleA", AccountStore.loadAccount().name());
    }

    @Test
    void cancelRequestedAfterFinalCheckDoesNotUndoCommittedLogin() throws Exception {
        seedA(System.currentTimeMillis());
        http.profileNames = List.of("SampleB");
        // 前两次检查返回 false，如果保存后还有第三次检查它会返回 true。
        // 提交检查点通过后 save 即提交，第三次检查不再存在，结果必须是已提交的 B。
        AtomicInteger checks = new AtomicInteger();

        AccountInfo result = service.completeMicrosoftLogin(CLIENT_ID, tokenB(),
                () -> checks.incrementAndGet() >= 3);

        assertEquals(2, checks.get(), "只应在入口和落盘前各检查一次，保存后不再复查取消");
        assertEquals("SampleB", result.username());
        assertEquals(UUID_B, result.uuid());
        assertEquals("msa", result.userType());
        AccountStore.LoadResult after = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, after.status(), "提交成功后不能清成 MISSING");
        assertNotNull(after.account());
        assertEquals("SampleB", after.account().name());
        assertEquals(UUID_B, after.account().uuid());
        assertEquals(MC_ACCESS, after.account().accessToken());
        assertEquals(REFRESH_B, after.account().refreshToken());
        assertEquals("SampleB", service.savedAccountName());
        assertNull(after.message());
    }

    @Test
    void cancelArrivingDuringSaveDoesNotClearCommittedAccount() throws Exception {
        long acquiredAt = System.currentTimeMillis();
        seedA(acquiredAt);
        http.profileNames = List.of("SampleB");
        AtomicBoolean cancelRequested = new AtomicBoolean(false);
        AtomicInteger checks = new AtomicInteger();
        BooleanSupplier cancelled = () -> {
            int n = checks.incrementAndGet();
            boolean alreadyRequested = cancelRequested.get();
            if (n == 2) {
                // 第二次检查刚读到「未取消」并返回 false，取消请求紧接着到达（等价于保存过程中点了取消）
                cancelRequested.set(true);
            }
            return alreadyRequested;
        };

        AccountInfo result = service.completeMicrosoftLogin(CLIENT_ID, tokenB(), cancelled);

        assertTrue(cancelRequested.get(), "取消请求确实已经在保存前到达");
        assertEquals(2, checks.get(), "保存后不应再检查取消，也不应回滚");
        assertEquals("SampleB", result.username());
        AccountStore.LoadResult after = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, after.status());
        assertNotNull(after.account());
        assertEquals("SampleB", after.account().name());
        assertEquals(MC_ACCESS, after.account().accessToken());
        assertEquals(REFRESH_B, after.account().refreshToken());
        assertFalse(accountA(acquiredAt).equals(after.account()), "旧账号 A 已被提交的新账号 B 取代");
    }

    @Test
    void loginSaveFailurePropagatesAccountStoreExceptionAndKeepsPreviousAccount() throws Exception {
        Assumptions.assumeTrue(isWindows(), "用 Windows 只读属性模拟写盘失败");
        long acquiredAt = System.currentTimeMillis();
        seedA(acquiredAt);
        Path file = AccountStore.storePath();
        byte[] before = Files.readAllBytes(file);
        http.profileNames = List.of("SampleB");
        DosFileAttributeView view = Files.getFileAttributeView(file, DosFileAttributeView.class);
        assertNotNull(view);
        view.setReadOnly(true);
        try {
            AccountStoreException e = assertThrows(AccountStoreException.class,
                    () -> service.completeMicrosoftLogin(CLIENT_ID, tokenB(), null));
            assertEquals(AccountStoreException.Reason.WRITE_FAILED, e.reason());
            assertTrue(e.getMessage().contains("写入账号文件失败"), e.getMessage());
            assertArrayEquals(before, Files.readAllBytes(file), "写盘失败时旧账号文件一个字节都不能变");
        } finally {
            view.setReadOnly(false);
        }
        AccountStore.LoadResult after = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, after.status());
        assertEquals(accountA(acquiredAt), after.account(), "登录保存失败不能把旧账号清掉");
        assertEquals("SampleA", service.savedAccountName());
    }

    // ===== 续期并发：单飞、登出优先、新登录优先、写盘失败 =====

    @Test
    void concurrentRefreshesOnlyRefreshOnce() throws Exception {
        seedA(0L);
        http.tokenArrived = new CountDownLatch(1);
        http.tokenRelease = new CountDownLatch(1);
        http.profileNames = List.of("RefreshedPlayer");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<AccountInfo> first = pool.submit(() -> service.ensureMicrosoftAccount(CLIENT_ID));
            assertTrue(http.tokenArrived.await(5, TimeUnit.SECONDS), "第一次续期应发出令牌刷新请求");
            Future<AccountInfo> second = pool.submit(() -> service.ensureMicrosoftAccount(CLIENT_ID));
            Thread.sleep(150);
            assertFalse(second.isDone(), "第二次调用应等待第一次续期完成，而不是自己再发一次刷新");
            assertEquals(1, http.tokenCalls.get(), "等待期间不应出现第二次令牌刷新请求");

            http.tokenRelease.countDown();
            AccountInfo one = first.get(10, TimeUnit.SECONDS);
            AccountInfo two = second.get(10, TimeUnit.SECONDS);

            assertNotNull(one);
            assertNotNull(two);
            assertEquals("RefreshedPlayer", one.username());
            assertEquals(one.username(), two.username());
            assertEquals(one.uuid(), two.uuid());
            assertEquals(one.accessToken(), two.accessToken());
            assertEquals(1, http.tokenCalls.get(), "并发两次续期只应刷新一次");
            assertEquals(1, http.profileCalls.get(), "后到的线程读到刚写回的令牌后不应再换 MC 身份");
            AccountStore.StoredAccount disk = diskAccount();
            assertEquals("RefreshedPlayer", disk.name());
            assertEquals(MC_ACCESS, disk.accessToken());
            assertEquals(ROTATED_REFRESH, disk.refreshToken());
            assertTrue(disk.acquiredAtMillis() > 0L, "续期结果应写回新的获取时间");
        } finally {
            http.tokenRelease.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void logoutDuringRefreshWinsAndOldRefreshResultIsNotWrittenBack() throws Exception {
        seedA(0L);
        http.tokenArrived = new CountDownLatch(1);
        http.tokenRelease = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<AccountInfo> refresh = pool.submit(() -> service.ensureMicrosoftAccount(CLIENT_ID));
            assertTrue(http.tokenArrived.await(5, TimeUnit.SECONDS), "续期应停在令牌刷新请求上");

            service.logout();
            assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status(), "登出后主账号文件应已删除");

            http.tokenRelease.countDown();
            assertNull(refresh.get(10, TimeUnit.SECONDS), "续期期间已登出，旧续期结果必须丢弃并返回 null");
            assertEquals(AccountStore.LoadStatus.MISSING, AccountStore.load().status(), "旧续期不能把账号写回");
            assertNull(AccountStore.loadAccount());
            assertNull(service.savedAccountName());
            assertEquals(1, http.tokenCalls.get());
        } finally {
            http.tokenRelease.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void newLoginCompletedDuringRefreshIsNotOverwrittenByOldRefresh() throws Exception {
        seedA(0L);
        http.tokenArrived = new CountDownLatch(1);
        http.tokenRelease = new CountDownLatch(1);
        // 第 1 次 profile 属于新登录 B；旧续期放行后拿到的是旧账号的档案，名字不同便于识别是否被覆盖
        http.profileNames = List.of("SampleB", "StaleRefreshedA");
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<AccountInfo> oldRefresh = pool.submit(() -> service.ensureMicrosoftAccount(CLIENT_ID));
            assertTrue(http.tokenArrived.await(5, TimeUnit.SECONDS), "旧续期应停在令牌刷新请求上");

            AccountInfo loginB = service.completeMicrosoftLogin(CLIENT_ID, tokenB(), null);
            assertEquals("SampleB", loginB.username(), "旧续期的网络阻塞不应挡住新登录");
            AccountStore.StoredAccount diskAfterLogin = diskAccount();
            assertEquals("SampleB", diskAfterLogin.name());
            assertEquals(MC_ACCESS, diskAfterLogin.accessToken());
            assertEquals(REFRESH_B, diskAfterLogin.refreshToken());
            assertEquals(1, http.tokenCalls.get(), "新登录不应再单独发起令牌刷新");
            assertEquals(1, http.profileCalls.get());

            http.tokenRelease.countDown();
            AccountInfo afterRefresh = oldRefresh.get(10, TimeUnit.SECONDS);

            assertNotNull(afterRefresh);
            assertEquals("SampleB", afterRefresh.username(), "旧续期应改为返回磁盘上的新账号");
            AccountStore.StoredAccount diskAfterOldRefresh = diskAccount();
            assertEquals("SampleB", diskAfterOldRefresh.name());
            assertEquals(MC_ACCESS, diskAfterOldRefresh.accessToken());
            assertEquals(REFRESH_B, diskAfterOldRefresh.refreshToken(), "旧续期的 refresh_token 不能覆盖新登录");
            assertEquals(2, http.profileCalls.get(), "确认旧续期确实完成过自己的网络流程");
            assertEquals(1, http.tokenCalls.get());
        } finally {
            http.tokenRelease.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void refreshSaveFailureThrowsAccountStoreExceptionAndKeepsOldRecord() throws Exception {
        Assumptions.assumeTrue(isWindows(), "用 Windows 只读属性模拟写盘失败");
        seedA(0L);
        http.profileNames = List.of("RefreshedPlayer");
        Path file = AccountStore.storePath();
        byte[] before = Files.readAllBytes(file);
        DosFileAttributeView view = Files.getFileAttributeView(file, DosFileAttributeView.class);
        assertNotNull(view);
        view.setReadOnly(true);
        try {
            AccountStoreException e = assertThrows(AccountStoreException.class,
                    () -> service.ensureMicrosoftAccount(CLIENT_ID));
            assertEquals(AccountStoreException.Reason.WRITE_FAILED, e.reason());
            assertTrue(e.getMessage().contains("刷新后的凭据未能保存"), e.getMessage());
            assertNotNull(e.getCause());
            assertTrue(e.getCause() instanceof AccountStoreException, "原始保存异常应保留为 cause");
            assertEquals(AccountStoreException.Reason.WRITE_FAILED, ((AccountStoreException) e.getCause()).reason());
            assertArrayEquals(before, Files.readAllBytes(file), "写盘失败时旧账号文件不能被写坏");
        } finally {
            view.setReadOnly(false);
        }
        AccountStore.LoadResult after = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, after.status());
        assertEquals(accountA(0L), after.account(), "刷新保存失败后旧记录（含旧 refresh_token）应仍在");
        assertEquals(0L, after.account().acquiredAtMillis());
        assertEquals(REFRESH_A, after.account().refreshToken());
        assertEquals(1, http.tokenCalls.get());
    }

    // ===== 测试用内存 HttpClient：只应答微软 / Xbox / Minecraft 的固定假响应 =====

    private static final class FakeMicrosoftHttp extends HttpClient {

        final AtomicInteger tokenCalls = new AtomicInteger();
        final AtomicInteger xblCalls = new AtomicInteger();
        final AtomicInteger xstsCalls = new AtomicInteger();
        final AtomicInteger mcLoginCalls = new AtomicInteger();
        final AtomicInteger profileCalls = new AtomicInteger();

        /** 非空时，令牌刷新请求到达后先 countDown，再等 release 放行。 */
        volatile CountDownLatch tokenArrived;
        volatile CountDownLatch tokenRelease;
        /** 依次返回的档案名字；用完后沿用最后一个。 */
        volatile List<String> profileNames = List.of("RefreshedPlayer");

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

        @SuppressWarnings("unchecked")
        private <T> HttpResponse<T> respond(HttpRequest request) {
            String host = request.uri().getHost();
            String body;
            switch (host) {
                case "login.microsoftonline.com" -> {
                    tokenCalls.incrementAndGet();
                    CountDownLatch arrived = tokenArrived;
                    CountDownLatch release = tokenRelease;
                    if (arrived != null) {
                        arrived.countDown();
                    }
                    if (release != null) {
                        try {
                            if (!release.await(10, TimeUnit.SECONDS)) {
                                throw new AssertionError("等待放行超时");
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new AssertionError("等待放行被中断", e);
                        }
                    }
                    body = "{\"access_token\":\"fake-ms-access-refreshed\",\"refresh_token\":\""
                            + ROTATED_REFRESH + "\",\"expires_in\":3600}";
                }
                case "user.auth.xboxlive.com" -> {
                    xblCalls.incrementAndGet();
                    body = "{\"Token\":\"fake-xbl-token\",\"DisplayClaims\":{\"xui\":[{\"uhs\":\"1\",\"xid\":\"1\"}]}}";
                }
                case "xsts.auth.xboxlive.com" -> {
                    xstsCalls.incrementAndGet();
                    body = "{\"Token\":\"fake-xsts-token\"}";
                }
                case "api.minecraftservices.com" -> {
                    if (request.uri().getPath().contains("profile")) {
                        int index = profileCalls.getAndIncrement();
                        List<String> names = profileNames;
                        String name = names.get(Math.min(index, names.size() - 1));
                        String id = index == 0 ? UUID_B : String.format("%032x", index + 0x100);
                        body = "{\"id\":\"" + id + "\",\"name\":\"" + name + "\"}";
                    } else {
                        mcLoginCalls.incrementAndGet();
                        body = "{\"access_token\":\"" + MC_ACCESS + "\",\"expires_in\":86400}";
                    }
                }
                default -> throw new AssertionError("测试中出现未模拟的主机：" + host);
            }
            String finalBody = body;
            HttpResponse<T> response = (HttpResponse<T>) java.lang.reflect.Proxy.newProxyInstance(
                    FakeMicrosoftHttp.class.getClassLoader(),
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
