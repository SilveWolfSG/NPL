package com.yjx.launcher.auth;

import com.google.gson.JsonObject;
import com.yjx.launcher.LauncherService;
import com.yjx.launcher.net.Http;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 微软 OAuth 错误分类与敏感信息脱敏的离线单元测试（不发起任何网络请求）。 */
class OAuthMicrosoftAuthTest {

    private static final String CLIENT_ID = "fake-client-id-for-unit-test";
    private static final String ACCESS = "fake-ms-access-token-for-unit-test";
    private static final String REFRESH = "fake-ms-refresh-token-for-unit-test";
    private static final String CLIENT_SECRET = "fake-client-secret-for-unit-test";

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
}
