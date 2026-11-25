package com.yjx.launcher.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 启动游戏时需要的账号信息（离线或正版统一成这个形状）。
 *
 * @param username    游戏内名字
 * @param uuid        不带连字符的 32 位 UUID
 * @param accessToken 离线固定 "0"；正版是 Minecraft access_token
 * @param userType    "legacy"（离线）/ "msa"（微软正版）
 * @param xuid        Xbox 用户 ID，离线为 "0"
 */
public record AccountInfo(String username, String uuid, String accessToken, String userType, String xuid) {

    /** 离线账号：UUID 按 Mojang 的 OfflinePlayer 规则算出。 */
    public static AccountInfo offline(String username) {
        String name = (username == null || username.isBlank()) ? "Player" : username;
        return new AccountInfo(name, offlineUuid(name), "0", "legacy", "0");
    }

    /** 正版账号。 */
    public static AccountInfo microsoft(MinecraftSession session) {
        return new AccountInfo(session.name(), session.uuid(), session.accessToken(),
                "msa", session.xuid() == null ? "0" : session.xuid());
    }

    public boolean isMicrosoft() {
        return "msa".equals(userType);
    }

    /** 与 {@code UUID.nameUUIDFromBytes(("OfflinePlayer:"+name).getBytes())} 等价（MD5 v3）。 */
    public static String offlineUuid(String username) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] hash = md.digest(("OfflinePlayer:" + username).getBytes(StandardCharsets.UTF_8));
            hash[6] = (byte) ((hash[6] & 0x0f) | 0x30);
            hash[8] = (byte) ((hash[8] & 0x3f) | 0x80);
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16; i++) {
                sb.append(String.format("%02x", hash[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
