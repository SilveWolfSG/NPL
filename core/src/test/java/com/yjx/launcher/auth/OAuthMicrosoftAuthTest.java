package com.yjx.launcher.auth;

import com.google.gson.JsonObject;
import com.yjx.launcher.LauncherService;
import com.yjx.launcher.net.Http;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 微软 OAuth 错误分类与敏感信息脱敏的离线单元测试（不发起任何网络请求）。 */
class OAuthMicrosoftAuthTest {

    private static final String CLIENT_ID = "fake-client-id-for-unit-test";
    private static final String ACCESS = "fake-ms-access-token-for-unit-test";
    private static final String REFRESH = "fake-ms-refresh-token-for-unit-test";
    private static final String CLIENT_SECRET = "fake-client-secret-for-unit-test";
    private static final String MC_TOKEN = "demo-MC-marker";
    private static final String XBL_TOKEN = "fake-xbl-token-for-unit-test";
    private static final String XSTS_TOKEN = "fake-xsts-token-for-unit-test";

    private static MicrosoftAuth auth(String clientId) {
        return new MicrosoftAuth(new Http(), clientId);
    }

    private static JsonObject error(String code, String description) {
        JsonObject json = new JsonObject();
        if (code != null) {
            json.addProperty("error", code);
        }
        if (description != null) {
            json.addProperty("error_description", description);
        }
        return json;
    }

    @Test
    void missingClientIdIsClassifiedAsClientConfigBeforeAnyRequest() {
        MicrosoftAuth.AuthException deviceCode = assertThrows(MicrosoftAuth.AuthException.class,
                () -> auth("  ").requestDeviceCode());
        assertEquals(MicrosoftAuth.AuthErrorKind.CLIENT_CONFIG, deviceCode.kind());
        assertEquals("client_id_missing", deviceCode.errorCode());

        MicrosoftAuth.AuthException poll = assertThrows(MicrosoftAuth.AuthException.class,
                () -> auth(null).pollToken("fake-device-code"));
        assertEquals(MicrosoftAuth.AuthErrorKind.CLIENT_CONFIG, poll.kind());

        MicrosoftAuth.AuthException refresh = assertThrows(MicrosoftAuth.AuthException.class,
                () -> auth("").refresh(REFRESH));
        assertEquals(MicrosoftAuth.AuthErrorKind.CLIENT_CONFIG, refresh.kind());
    }

    @Test
    void refreshWithoutRefreshTokenRequiresReauth() {
        MicrosoftAuth.AuthException blank = assertThrows(MicrosoftAuth.AuthException.class,
                () -> auth(CLIENT_ID).refresh("   "));
        assertEquals(MicrosoftAuth.AuthErrorKind.REAUTH_REQUIRED, blank.kind());
        assertEquals("invalid_grant", blank.errorCode());
        assertTrue(blank.getMessage().contains("请重新登录"));

        MicrosoftAuth.AuthException missing = assertThrows(MicrosoftAuth.AuthException.class,
                () -> auth(CLIENT_ID).refresh(null));
        assertEquals(MicrosoftAuth.AuthErrorKind.REAUTH_REQUIRED, missing.kind());
    }

    @Test
    void loginWithEmptyMicrosoftTokenRequiresReauth() {
        MicrosoftAuth.AuthException missing = assertThrows(MicrosoftAuth.AuthException.class,
                () -> auth(CLIENT_ID).loginToMinecraft(null));
        assertEquals(MicrosoftAuth.AuthErrorKind.REAUTH_REQUIRED, missing.kind());
        assertEquals("invalid_grant", missing.errorCode());

        MicrosoftAuth.AuthException blank = assertThrows(MicrosoftAuth.AuthException.class,
                () -> auth(CLIENT_ID).loginToMinecraft(new MicrosoftToken("  ", REFRESH, 3600)));
        assertEquals(MicrosoftAuth.AuthErrorKind.REAUTH_REQUIRED, blank.kind());
    }

    @Test
    void tokenErrorsAreMappedToExpectedKinds() {
        for (String code : new String[]{"invalid_grant", "interaction_required",
                "consent_required", "login_required"}) {
            MicrosoftAuth.AuthException e = MicrosoftAuth.tokenError(error(code, "AADSTS70000: grant expired"));
            assertEquals(MicrosoftAuth.AuthErrorKind.REAUTH_REQUIRED, e.kind(), code);
            assertEquals(code, e.errorCode());
            assertTrue(e.getMessage().contains("请重新登录"), code);
        }
        for (String code : new String[]{"invalid_client", "unauthorized_client"}) {
            MicrosoftAuth.AuthException e = MicrosoftAuth.tokenError(error(code, "AADSTS700016"));
            assertEquals(MicrosoftAuth.AuthErrorKind.CLIENT_CONFIG, e.kind(), code);
            assertEquals(code, e.errorCode());
            assertTrue(e.getMessage().contains("client_id"), code);
        }
        for (String code : new String[]{"temporarily_unavailable", "server_error"}) {
            MicrosoftAuth.AuthException e = MicrosoftAuth.tokenError(error(code, null));
            assertEquals(MicrosoftAuth.AuthErrorKind.TRANSIENT, e.kind(), code);
            assertTrue(e.getMessage().contains("稍后重试"), code);
        }
        MicrosoftAuth.AuthException other = MicrosoftAuth.tokenError(error("access_denied", "user denied"));
        assertEquals(MicrosoftAuth.AuthErrorKind.OTHER, other.kind());
        assertEquals("access_denied", other.errorCode());

        MicrosoftAuth.AuthException unknown = MicrosoftAuth.tokenError(error(null, null));
        assertEquals(MicrosoftAuth.AuthErrorKind.OTHER, unknown.kind());
        assertEquals("unknown_error", unknown.errorCode());
    }

    @Test
    void tokenErrorRedactsKnownSecretsEchoedInDescription() {
        JsonObject json = error("invalid_grant",
                "AADSTS70000: refresh token " + REFRESH + " and access token " + ACCESS + " rejected");
        json.addProperty("refresh_token", REFRESH);
        json.addProperty("client_secret", CLIENT_SECRET);

        MicrosoftAuth.AuthException e = MicrosoftAuth.tokenError(json, ACCESS, REFRESH);
        assertEquals(MicrosoftAuth.AuthErrorKind.REAUTH_REQUIRED, e.kind());
        String message = e.getMessage();
        assertNotNull(message);
        assertFalse(message.contains(ACCESS), "错误信息不应包含 access token");
        assertFalse(message.contains(REFRESH), "错误信息不应包含 refresh token");
        assertFalse(message.contains(CLIENT_SECRET), "错误信息不应包含 client_secret");
        assertTrue(message.contains("***"), "回显的敏感值应被替换成占位符");
        assertTrue(message.contains("invalid_grant"));
    }

    @Test
    void tokenErrorDoesNotIncludeTokenFieldsInResponse() {
        JsonObject json = error("invalid_grant", "token was revoked");
        json.addProperty("access_token", ACCESS);
        json.addProperty("refresh_token", REFRESH);
        json.addProperty("client_secret", CLIENT_SECRET);

        String message = MicrosoftAuth.tokenError(json).getMessage();
        assertNotNull(message);
        assertFalse(message.contains(ACCESS));
        assertFalse(message.contains(REFRESH));
        assertFalse(message.contains(CLIENT_SECRET));
    }

    @Test
    void tokenErrorRedactsTokenCutByTruncationBoundary() {
        String longToken = "fake-refresh-" + "R".repeat(240) + "-tail-123456";
        String description = "AADSTS70000: invalid refresh token " + longToken + " was rejected";
        // 原文超过 200 字上限，且回显的令牌横跨截断点：先截断再脱敏会漏出令牌前缀
        assertTrue(description.length() > 200);
        assertTrue(description.indexOf(longToken) < 200);
        assertTrue(description.indexOf(longToken) + longToken.length() > 200);

        MicrosoftAuth.AuthException e = MicrosoftAuth.tokenError(error("invalid_grant", description), longToken);
        String message = e.getMessage();
        assertNotNull(message);
        assertTrue(message.contains("AADSTS70000"));
        assertTrue(message.contains("***"), "回显的敏感值应被替换成占位符");
        assertFalse(message.contains(longToken.substring(0, 16)), "截断切过敏感值中间也不应漏出令牌前缀片段");
        assertFalse(message.contains(longToken));
    }

    @Test
    void redactSecretsRemovesAlreadyTruncatedSecretPrefix() {
        String longSecret = "fake-access-" + "S".repeat(64) + "-end";
        String truncated = "网关错误：bad token " + longSecret.substring(0, 30) + "…";
        String cleaned = MicrosoftAuth.redactSecrets(truncated, longSecret);
        assertFalse(cleaned.contains(longSecret.substring(0, 16)));
        assertTrue(cleaned.contains("网关错误：bad token ***…"));
    }

    @Test
    void redactSecretsHandlesNullMultipleAndShortValues() {
        assertSame(null, MicrosoftAuth.redactSecrets(null, ACCESS));
        String text = "first " + ACCESS + " second " + REFRESH + " short ab";
        String cleaned = MicrosoftAuth.redactSecrets(text, ACCESS, REFRESH, "ab", null, "");
        assertFalse(cleaned.contains(ACCESS));
        assertFalse(cleaned.contains(REFRESH));
        assertTrue(cleaned.contains("first *** second ***"));
        assertTrue(cleaned.contains("short ab"), "过短的值不应被误替换");
        assertEquals("plain", MicrosoftAuth.redactSecrets("plain"));
        assertEquals("", MicrosoftAuth.redactSecrets("", ACCESS));
    }

    @Test
    void cancelledLoginStopsBeforeTokenExchange(@TempDir Path gameDir) {
        try (LauncherService service = new LauncherService(gameDir)) {
            MicrosoftToken token = new MicrosoftToken(ACCESS, REFRESH, 3600);
            MicrosoftAuth.AuthException e = assertThrows(MicrosoftAuth.AuthException.class,
                    () -> service.completeMicrosoftLogin(CLIENT_ID, token, () -> true));
            assertEquals(MicrosoftAuth.AuthErrorKind.OTHER, e.kind());
            assertEquals("login_cancelled", e.errorCode());
            assertFalse(e.getMessage().contains(ACCESS));
            assertFalse(e.getMessage().contains(REFRESH));
        }
    }

    // ===== Minecraft 游戏档案错误码 / 异常元数据脱敏 =====

    private static JsonObject profile(String error, String errorMessage) {
        JsonObject json = new JsonObject();
        if (error != null) {
            json.addProperty("error", error);
        }
        if (errorMessage != null) {
            json.addProperty("errorMessage", errorMessage);
        }
        return json;
    }

    private static String stackTrace(Throwable e) {
        StringWriter out = new StringWriter();
        e.printStackTrace(new PrintWriter(out));
        return out.toString();
    }

    private static void assertSafeAuthFailure(MicrosoftAuth.AuthException e, String... echoedValues) {
        assertNull(e.getCause(), "登录失败异常不应挂带原始响应内容的 cause");
        assertEquals(0, e.getSuppressed().length, "异常不应带 suppressed");
        String rendered = e.toString() + System.lineSeparator() + stackTrace(e);
        for (String value : echoedValues) {
            assertNotNull(value);
            if (e.getMessage() != null) {
                assertFalse(e.getMessage().contains(value), "异常消息不应包含回显值");
            }
            if (e.errorCode() != null) {
                assertFalse(e.errorCode().contains(value), "errorCode 元数据不应包含回显值");
            }
            assertFalse(rendered.contains(value), "toString / printStackTrace 不应包含回显值");
        }
    }

    @Test
    void profileErrorAllowsKnownCodesAndRedactsUnknownOnes() {
        MicrosoftAuth.SafeError unauthorized = MicrosoftAuth.profileError(
                profile("Unauthorized", "bad token " + MC_TOKEN + " for " + ACCESS),
                ACCESS, REFRESH, MC_TOKEN);
        assertEquals("UNAUTHORIZED", unauthorized.errorCode());
        assertTrue(unauthorized.message().contains("UNAUTHORIZED"));
        assertFalse(unauthorized.message().contains("未购买"));
        assertFalse(unauthorized.message().contains(MC_TOKEN));
        assertFalse(unauthorized.message().contains(ACCESS));
        assertTrue(unauthorized.message().contains("***"));

        MicrosoftAuth.SafeError forbidden = MicrosoftAuth.profileError(profile("Forbidden", null));
        assertEquals("FORBIDDEN", forbidden.errorCode());
        assertTrue(forbidden.message().contains("FORBIDDEN"));
        assertFalse(forbidden.message().contains("未购买"));

        MicrosoftAuth.SafeError tooMany = MicrosoftAuth.profileError(profile("TooManyRequests", "retry later"));
        assertEquals("TOO_MANY_REQUESTS", tooMany.errorCode());
        assertTrue(tooMany.message().contains("TOO_MANY_REQUESTS"));
        assertTrue(tooMany.message().contains("retry later"));

        MicrosoftAuth.SafeError notFound = MicrosoftAuth.profileError(
                profile("NOT_FOUND", "echo " + MC_TOKEN + " " + ACCESS), ACCESS, REFRESH, MC_TOKEN);
        assertEquals("NOT_FOUND", notFound.errorCode());
        assertTrue(notFound.message().contains("没有 Minecraft Java 版游戏档案"));
        assertFalse(notFound.message().contains(MC_TOKEN));
        assertFalse(notFound.message().contains(ACCESS));

        MicrosoftAuth.SafeError missingError = MicrosoftAuth.profileError(
                profile(null, "echo " + MC_TOKEN), ACCESS, REFRESH, MC_TOKEN);
        assertNull(missingError.errorCode());
        assertTrue(missingError.message().contains("可能未购买"));
        assertFalse(missingError.message().contains(MC_TOKEN));
    }

    @Test
    void profileErrorUnknownCodeIsNotEchoedInMessageOrMetadata() {
        String echoCode = "x-profile-code-echo-98765";
        MicrosoftAuth.SafeError failure = MicrosoftAuth.profileError(
                profile(echoCode, "server rejected token " + MC_TOKEN + " and " + ACCESS + " and " + REFRESH),
                ACCESS, REFRESH, MC_TOKEN);
        assertEquals("profile_error", failure.errorCode());
        assertFalse(failure.errorCode().contains("echo"));
        String message = failure.message();
        assertTrue(message.contains("读取 Minecraft 游戏档案失败"));
        assertTrue(message.contains("未知错误"));
        assertTrue(message.contains("***"));
        assertFalse(message.contains(echoCode));
        assertFalse(message.contains(MC_TOKEN));
        assertFalse(message.contains(ACCESS));
        assertFalse(message.contains(REFRESH));
    }

    @Test
    void profileErrorRedactsLongTokenBeforeTruncatingMessage() {
        String longToken = "fake-mc-" + "M".repeat(220) + "-tail";
        String errorMessage = "invalid token " + longToken + " was rejected";
        assertTrue(errorMessage.length() > 200);
        assertTrue(errorMessage.indexOf(longToken) < 200);
        assertTrue(errorMessage.indexOf(longToken) + longToken.length() > 200);
        MicrosoftAuth.SafeError failure = MicrosoftAuth.profileError(
                profile("Unauthorized", errorMessage), longToken);
        assertEquals("UNAUTHORIZED", failure.errorCode());
        assertFalse(failure.message().contains(longToken));
        assertFalse(failure.message().contains(longToken.substring(0, 16)),
                "截断切过令牌中间也不应漏出前缀片段");
        assertTrue(failure.message().contains("***"));
    }

    @Test
    void loginProfileErrorEchoingMinecraftTokenIsNotLeakedAnywhere() throws Exception {
        FakeMicrosoftHttpClient fake = new FakeMicrosoftHttpClient(
                "{\"error\":\"" + MC_TOKEN + "\"}", null, null);
        MicrosoftAuth auth = offlineAuth(fake);
        MicrosoftAuth.AuthException e = assertThrows(MicrosoftAuth.AuthException.class,
                () -> auth.loginToMinecraft(new MicrosoftToken(ACCESS, REFRESH, 3600)));
        assertEquals(MicrosoftAuth.AuthErrorKind.OTHER, e.kind());
        assertEquals("profile_error", e.errorCode());
        assertNotNull(e.getMessage());
        assertTrue(e.getMessage().contains("读取 Minecraft 游戏档案失败"));
        assertTrue(e.getMessage().contains("未知错误"));
        assertSafeAuthFailure(e, MC_TOKEN, ACCESS, REFRESH, XBL_TOKEN, XSTS_TOKEN);
        assertTrue(fake.requests.stream().anyMatch(r -> "api.minecraftservices.com".equals(r.uri().getHost())
                        && r.uri().getPath().endsWith("/minecraft/profile")),
                "应实际走到请求 Minecraft 游戏档案的分支");
    }

    @Test
    void loginProfileUnknownCodeWithEchoedErrorMessageIsSanitized() throws Exception {
        String unknownCode = "x-profile-code-echo-424242";
        String profileBody = "{\"error\":\"" + unknownCode + "\",\"errorMessage\":\"rejected "
                + ACCESS + " / " + REFRESH + " / " + MC_TOKEN + "\"}";
        MicrosoftAuth auth = offlineAuth(new FakeMicrosoftHttpClient(profileBody, null, null));
        MicrosoftAuth.AuthException e = assertThrows(MicrosoftAuth.AuthException.class,
                () -> auth.loginToMinecraft(new MicrosoftToken(ACCESS, REFRESH, 3600)));
        assertEquals(MicrosoftAuth.AuthErrorKind.OTHER, e.kind());
        assertEquals("profile_error", e.errorCode());
        assertTrue(e.getMessage().contains("未知错误"));
        assertTrue(e.getMessage().contains("***"));
        assertSafeAuthFailure(e, unknownCode, MC_TOKEN, ACCESS, REFRESH);
    }

    @Test
    void loginProfileAuthorizationErrorsKeepKnownCodeAndAreNotReportedAsNotPurchased() throws Exception {
        for (String[] pair : new String[][]{{"Unauthorized", "UNAUTHORIZED"}, {"Forbidden", "FORBIDDEN"}}) {
            String profileBody = "{\"error\":\"" + pair[0] + "\",\"errorMessage\":\"token "
                    + MC_TOKEN + " rejected\"}";
            MicrosoftAuth auth = offlineAuth(new FakeMicrosoftHttpClient(profileBody, null, null));
            MicrosoftAuth.AuthException e = assertThrows(MicrosoftAuth.AuthException.class,
                    () -> auth.loginToMinecraft(new MicrosoftToken(ACCESS, REFRESH, 3600)), pair[0]);
            assertEquals(MicrosoftAuth.AuthErrorKind.OTHER, e.kind(), pair[0]);
            assertEquals(pair[1], e.errorCode(), pair[0]);
            assertNotNull(e.getMessage(), pair[0]);
            assertTrue(e.getMessage().contains(pair[1]), pair[0]);
            assertTrue(e.getMessage().contains("***"), pair[0]);
            assertFalse(e.getMessage().contains("未购买"), pair[0]);
            assertFalse(e.getMessage().contains("没有 Minecraft Java 版游戏档案"), pair[0]);
            assertSafeAuthFailure(e, MC_TOKEN, ACCESS, REFRESH);
        }
    }

    @Test
    void loginProfileNotFoundStillShowsFriendlyNotPurchasedMessage() throws Exception {
        String profileBody = "{\"error\":\"NOT_FOUND\",\"errorMessage\":\"echo " + ACCESS + " " + MC_TOKEN + "\"}";
        MicrosoftAuth auth = offlineAuth(new FakeMicrosoftHttpClient(profileBody, null, null));
        MicrosoftAuth.AuthException e = assertThrows(MicrosoftAuth.AuthException.class,
                () -> auth.loginToMinecraft(new MicrosoftToken(ACCESS, REFRESH, 3600)));
        assertEquals(MicrosoftAuth.AuthErrorKind.OTHER, e.kind());
        assertEquals("NOT_FOUND", e.errorCode());
        assertNotNull(e.getMessage());
        assertTrue(e.getMessage().contains("没有 Minecraft Java 版游戏档案"));
        assertFalse(e.getMessage().contains("未知错误"));
        assertSafeAuthFailure(e, ACCESS, REFRESH, MC_TOKEN);
    }

    @Test
    void tokenErrorUnknownCodeIsNotEchoedInMessageOrMetadata() {
        String echoCode = "x-token-code-echo-54321";
        MicrosoftAuth.AuthException e = MicrosoftAuth.tokenError(
                error(echoCode, "desc " + ACCESS + " tail"), ACCESS, REFRESH);
        assertEquals(MicrosoftAuth.AuthErrorKind.OTHER, e.kind());
        assertEquals("unknown_error", e.errorCode());
        assertNotNull(e.getMessage());
        assertTrue(e.getMessage().contains("未知错误"));
        assertTrue(e.getMessage().contains("***"));
        assertFalse(e.getMessage().contains(echoCode));
        assertFalse(e.getMessage().contains(ACCESS));
        assertSafeAuthFailure(e, echoCode, ACCESS, REFRESH);
    }

    @Test
    void loginToMinecraftExchangeEchoIsSanitized() throws Exception {
        String echoCode = "x-exchange-code-echo-13579";
        String loginBody = "{\"error\":\"" + echoCode + "\",\"errorMessage\":\"server rejected "
                + ACCESS + " and " + REFRESH + " and " + XSTS_TOKEN + "\"}";
        MicrosoftAuth auth = offlineAuth(new FakeMicrosoftHttpClient(null, loginBody, null));
        MicrosoftAuth.AuthException e = assertThrows(MicrosoftAuth.AuthException.class,
                () -> auth.loginToMinecraft(new MicrosoftToken(ACCESS, REFRESH, 3600)));
        assertEquals(MicrosoftAuth.AuthErrorKind.OTHER, e.kind());
        assertEquals("minecraft_error", e.errorCode());
        assertTrue(e.getMessage().contains("兑换 Minecraft 令牌失败"));
        assertTrue(e.getMessage().contains("未知错误"));
        assertTrue(e.getMessage().contains("***"));
        assertSafeAuthFailure(e, echoCode, ACCESS, REFRESH, XSTS_TOKEN);
    }

    @Test
    void pollTokenUnknownErrorCodeAndEchoedDeviceCodeAreSanitized() throws Exception {
        String deviceCode = "fake-device-code-echo-24680";
        String echoCode = "x-poll-code-echo-112233";
        String tokenBody = "{\"error\":\"" + echoCode + "\",\"error_description\":\"device "
                + deviceCode + " rejected\"}";
        MicrosoftAuth auth = offlineAuth(new FakeMicrosoftHttpClient(null, null, tokenBody));
        MicrosoftAuth.PollResult result = auth.pollToken(deviceCode);
        assertTrue(result instanceof MicrosoftAuth.Failed, "未知错误码应按不可恢复失败返回");
        String reason = ((MicrosoftAuth.Failed) result).reason();
        assertTrue(reason.contains("未知错误"));
        assertTrue(reason.contains("***"));
        assertFalse(reason.contains(echoCode));
        assertFalse(reason.contains(deviceCode));
    }

    private static MicrosoftAuth offlineAuth(FakeMicrosoftHttpClient fake) throws Exception {
        Http http = new Http();
        Field client = Http.class.getDeclaredField("client");
        client.setAccessible(true);
        client.set(http, fake);
        return new MicrosoftAuth(http, CLIENT_ID);
    }

    /** 内存假 HttpClient：按主机名返回固定的假响应，不发起真实网络请求。 */
    private static final class FakeMicrosoftHttpClient extends HttpClient {
        private final String profileBody;
        private final String loginBody;
        private final String tokenBody;
        private final List<HttpRequest> requests = new ArrayList<>();

        FakeMicrosoftHttpClient(String profileBody, String loginBody, String tokenBody) {
            this.profileBody = profileBody;
            this.loginBody = loginBody;
            this.tokenBody = tokenBody;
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
        public SSLContext sslContext() {
            throw new UnsupportedOperationException();
        }

        @Override
        public SSLParameters sslParameters() {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request,
                                                                HttpResponse.BodyHandler<T> handler,
                                                                HttpResponse.PushPromiseHandler<T> pushHandler) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request,
                                                                HttpResponse.BodyHandler<T> handler) {
            requests.add(request);
            String host = request.uri().getHost();
            String path = request.uri().getPath();
            String body;
            if ("login.microsoftonline.com".equals(host)) {
                body = tokenBody != null ? tokenBody
                        : "{\"access_token\":\"fake-ms-access-rotated\","
                        + "\"refresh_token\":\"fake-ms-refresh-rotated\",\"expires_in\":3600}";
            } else if ("user.auth.xboxlive.com".equals(host)) {
                body = "{\"Token\":\"" + XBL_TOKEN
                        + "\",\"DisplayClaims\":{\"xui\":[{\"uhs\":\"fake-uhs\",\"xid\":\"123\"}]}}";
            } else if ("xsts.auth.xboxlive.com".equals(host)) {
                body = "{\"Token\":\"" + XSTS_TOKEN + "\"}";
            } else if ("api.minecraftservices.com".equals(host)) {
                if (path.endsWith("/minecraft/profile")) {
                    body = profileBody;
                } else if (path.endsWith("/authentication/login_with_xbox")) {
                    body = loginBody != null ? loginBody
                            : "{\"access_token\":\"" + MC_TOKEN + "\",\"expires_in\":86400}";
                } else {
                    throw new AssertionError("未预期的请求路径: " + path);
                }
            } else {
                throw new AssertionError("未预期的请求主机: " + host);
            }
            return CompletableFuture.completedFuture(response(200, body));
        }

        @SuppressWarnings("unchecked")
        private static <T> HttpResponse<T> response(int status, String body) {
            return (HttpResponse<T>) Proxy.newProxyInstance(FakeMicrosoftHttpClient.class.getClassLoader(),
                    new Class<?>[]{HttpResponse.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "body" -> body;
                        case "statusCode" -> status;
                        case "toString" -> "FakeHttpResponse[" + status + "]";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> null;
                    });
        }
    }
}
