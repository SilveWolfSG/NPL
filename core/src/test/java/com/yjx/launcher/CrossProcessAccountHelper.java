package com.yjx.launcher;

import com.yjx.launcher.auth.AccountStore;
import com.yjx.launcher.auth.AccountLocks;
import com.yjx.launcher.auth.MicrosoftToken;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 跨进程账号测试用的子进程入口：每次只做一个动作，真实运行当前编译出来的
 * {@link LauncherService} / CLI 入口，账号目录由父进程通过 {@code -Duser.home} 指向临时目录。
 *
 * <p>所有网络响应都来自进程内的假 HttpClient，账号与令牌都是明显的虚构值，不访问网络，
 * 不读写真实用户目录。</p>
 */
public final class CrossProcessAccountHelper {

    public static final String UUID_A = "11111111111111111111111111111111";
    public static final String UUID_C = "33333333333333333333333333333333";
    public static final String ACCESS_A = "fake-access-token-a-for-cross-process";
    public static final String REFRESH_A = "fake-refresh-token-a-for-cross-process";
    public static final String ACCESS_C = "fake-mc-access-c-cross-process";
    public static final String REFRESH_C = "fake-refresh-c-for-cross-process";
    public static final String ACCESS_A2 = "fake-mc-access-a2-cross-process";
    public static final String REFRESH_A2 = "fake-refresh-a2-for-cross-process";
    public static final String ROTATED_REFRESH = "fake-rotated-refresh-for-cross-process";
    public static final String REFRESHED_ACCESS = "fake-mc-access-refreshed-cross-process";
    private static final String CLIENT_ID = "fake-client-id-for-cross-process-test";

    private CrossProcessAccountHelper() {
    }

    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        if (args.length < 2) {
            System.err.println("用法: CrossProcessAccountHelper <action> <gameDir>");
            System.exit(2);
            return;
        }
        String action = args[0];
        Path gameDir = Path.of(args[1]);
        switch (action) {
            case "logout" -> runCliLogout(gameDir);
            case "account" -> runCliAccount(gameDir);
            case "login-c" -> login(gameDir, "login-c", "SampleC", UUID_C, ACCESS_C, REFRESH_C);
            case "login-a2" -> login(gameDir, "login-a2", "SampleA", UUID_A, ACCESS_A2, REFRESH_A2);
            case "ensure" -> ensure(gameDir);
            case "load" -> load();
            case "hold-state-lock" -> holdStateLock(args.length > 2 ? args[2] : "1000");
            case "first-run-config" -> firstRunConfig();
            case "first-run-paused" -> firstRunPaused();
            default -> {
                System.err.println("未知动作: " + action);
                System.exit(2);
                return;
            }
        }
        System.out.flush();
    }

    /** 反射调用真实 CLI 入口执行 logout，避免 core 测试编译时依赖 cli 模块。 */
    private static void runCliLogout(Path gameDir) throws Exception {
        try {
            Class<?> main = Class.forName("com.yjx.launcher.cli.Main");
            Method entry = main.getMethod("main", String[].class);
            entry.invoke(null, (Object) new String[]{"logout", "--dir", gameDir.toString()});
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception ex) {
                throw ex;
            }
            throw e;
        }
        System.out.println("HELPER_OK action=logout");
    }

    /** 反射调用真实 CLI 入口查询账号，独立 JVM 中验证退出后的登录状态。 */
    private static void runCliAccount(Path gameDir) throws Exception {
        try {
            Class<?> main = Class.forName("com.yjx.launcher.cli.Main");
            Method entry = main.getMethod("main", String[].class);
            entry.invoke(null, (Object) new String[]{"account", "--dir", gameDir.toString()});
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception ex) {
                throw ex;
            }
            throw e;
        }
        System.out.println("HELPER_OK action=account");
    }

    private static void login(Path gameDir, String action, String name, String uuid,
                              String mcAccess, String refresh) throws Exception {
        FakeHttp http = new FakeHttp(name, uuid, mcAccess);
        try (LauncherService service = new LauncherService(gameDir)) {
            service.useHttpClientForTests(http);
            var account = service.completeMicrosoftLogin(CLIENT_ID,
                    new MicrosoftToken("fake-ms-access-for-" + action, refresh, 3600));
            System.out.println("HELPER_RESULT action=" + action
                    + " user=" + account.username()
                    + " uuid=" + account.uuid()
                    + " mcToken=" + account.accessToken()
                    + " tokenCalls=" + http.tokenCalls.get()
                    + " profileCalls=" + http.profileCalls.get());
        }
    }

    private static void ensure(Path gameDir) throws Exception {
        System.out.println("HELPER_BEGIN action=ensure");
        System.out.flush();
        FakeHttp http = new FakeHttp("SampleA", UUID_A, REFRESHED_ACCESS);
        try (LauncherService service = new LauncherService(gameDir)) {
            service.useHttpClientForTests(http);
            var account = service.ensureMicrosoftAccount(CLIENT_ID);
            System.out.println("HELPER_RESULT action=ensure"
                    + " result=" + (account == null ? "null" : account.username())
                    + " uuid=" + (account == null ? "null" : account.uuid())
                    + " mcToken=" + (account == null ? "null" : account.accessToken())
                    + " tokenCalls=" + http.tokenCalls.get()
                    + " profileCalls=" + http.profileCalls.get());
        }
    }

    private static void load() {
        AccountStore.LoadResult result = AccountStore.load();
        System.out.println("HELPER_RESULT action=load status=" + result.status()
                + " name=" + (result.account() == null ? "null" : result.account().name())
                + " uuid=" + (result.account() == null ? "null" : result.account().uuid()));
    }

    /** 只执行首次目录初始化（创建配置目录并复制非账号配置），不读取或导入账号。 */
    private static void firstRunConfig() {
        Path dir = AppPaths.configDir();
        System.out.println("HELPER_RESULT action=first-run-config dir=" + dir);
    }

    /**
     * 首次目录初始化完成后停在放行点，等父进程通过标准输入发来一行再读取账号，
     * 用来确定地安排「目录已初始化、旧账号尚未导入」这段时间窗口里的退出或新登录。
     */
    private static void firstRunPaused() throws Exception {
        Path dir = AppPaths.configDir();
        System.out.println("HELPER_FIRST_RUN_READY configDir=" + dir);
        System.out.flush();
        int b;
        do {
            b = System.in.read();
        } while (b >= 0 && b != '\n');
        AccountStore.LoadResult result = AccountStore.load();
        System.out.println("HELPER_RESULT action=first-run-paused status=" + result.status()
                + " name=" + (result.account() == null ? "null" : result.account().name())
                + " uuid=" + (result.account() == null ? "null" : result.account().uuid())
                + " hasMessage=" + (result.message() != null));
    }

    /** 持有跨进程状态锁一小段时间，让父进程验证别的进程读盘 / 迁移确实会等待这把锁。 */
    private static void holdStateLock(String millisText) throws Exception {
        long millis = Long.parseLong(millisText);
        try (AccountLocks.Lease ignored = AccountLocks.acquireState()) {
            System.out.println("HELPER_LOCKED action=hold-state-lock");
            System.out.flush();
            Thread.sleep(millis);
        }
        System.out.println("HELPER_RESULT action=hold-state-lock released=1");
    }

    /** 只应答微软 / Xbox / Minecraft 的固定假响应，不发真实网络请求。 */
    private static final class FakeHttp extends HttpClient {

        final AtomicInteger tokenCalls = new AtomicInteger();
        final AtomicInteger profileCalls = new AtomicInteger();
        final AtomicInteger mcLoginCalls = new AtomicInteger();
        private final String profileName;
        private final String profileUuid;
        private final String mcAccess;

        FakeHttp(String profileName, String profileUuid, String mcAccess) {
            this.profileName = profileName;
            this.profileUuid = profileUuid;
            this.mcAccess = mcAccess;
        }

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
            throw new UnsupportedOperationException("测试用假 HttpClient 只实现了 sendAsync");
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
                    body = "{\"access_token\":\"fake-ms-access-changed\",\"refresh_token\":\""
                            + ROTATED_REFRESH + "\",\"expires_in\":3600}";
                }
                case "user.auth.xboxlive.com" ->
                        body = "{\"Token\":\"fake-xbl-token\",\"DisplayClaims\":{\"xui\":[{\"uhs\":\"1\",\"xid\":\"1\"}]}}";
                case "xsts.auth.xboxlive.com" -> body = "{\"Token\":\"fake-xsts-token\"}";
                case "api.minecraftservices.com" -> {
                    if (request.uri().getPath().contains("profile")) {
                        profileCalls.incrementAndGet();
                        body = "{\"id\":\"" + profileUuid + "\",\"name\":\"" + profileName + "\"}";
                    } else {
                        mcLoginCalls.incrementAndGet();
                        body = "{\"access_token\":\"" + mcAccess + "\",\"expires_in\":86400}";
                    }
                }
                default -> throw new AssertionError("测试中出现未模拟的主机：" + host);
            }
            String finalBody = body;
            HttpResponse<T> response = (HttpResponse<T>) java.lang.reflect.Proxy.newProxyInstance(
                    FakeHttp.class.getClassLoader(),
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
