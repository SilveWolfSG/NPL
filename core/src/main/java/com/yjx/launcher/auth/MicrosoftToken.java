package com.yjx.launcher.auth;

/** 微软 OAuth 拿到的令牌。refresh_token 能长期续期，务必保存好。 */
public record MicrosoftToken(String accessToken, String refreshToken, int expiresInSeconds) {

    /** 是否即将过期（留 5 分钟余量）。 */
    public boolean isExpiringSoon(long acquiredAtMillis) {
        long expiresAt = acquiredAtMillis + expiresInSeconds * 1000L;
        return System.currentTimeMillis() > expiresAt - 5 * 60 * 1000L;
    }
}
