package com.yjx.launcher.auth;

/**
 * 完成登录后的 Minecraft 会话身份。
 *
 * @param uuid           不带连字符的 32 位玩家 UUID
 * @param name           游戏内名字
 * @param accessToken    Minecraft 服务访问令牌，启动游戏时传给 --accessToken
 * @param expiresInSeconds 令牌有效期（通常 24 小时）
 * @param refreshToken   微软的 refresh_token，用于过期后静默续期
 * @param xuid            Xbox 用户 ID，来自 XSTS 的 DisplayClaims
 */
public record MinecraftSession(String uuid,
                               String name,
                               String accessToken,
                               long expiresInSeconds,
                               String refreshToken,
                               String xuid) {

    /** 剩余有效期是否不足 10 分钟，需要刷新。 */
    public boolean needsRefresh(long acquiredAtMillis) {
        long expiresAt = acquiredAtMillis + expiresInSeconds * 1000L;
        return System.currentTimeMillis() > expiresAt - 10 * 60 * 1000L;
    }
}
