package com.yjx.launcher.auth;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * 账号本地存储：{@code ~/.ylauncher/account.json}。
 *
 * <p>保存 refresh_token 以便下次静默续期，否则每次开启动器都要重新扫码。</p>
 *
 * <p><b>安全说明</b>：这里用明文 JSON。它防不住能读你用户目录的程序，
 * 但和绝大多数自用启动器的做法一致。真要更安全，应接入系统凭据管理器
 * （Windows Credential Manager）而不是自己造加密。</p>
 */
public final class AccountStore {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** 落盘结构。acquiredAt 用于判断令牌是否快过期。 */
    public record StoredAccount(String type,
                                String name,
                                String uuid,
                                String accessToken,
                                String refreshToken,
                                String xuid,
                                long acquiredAtMillis) {
    }

    private AccountStore() {
    }

    public static Path storePath() {
        return Paths.get(System.getProperty("user.home"), ".ylauncher", "account.json");
    }

    /** 读取已登录账号；没有、损坏或不完整时返回 null。 */
    public static StoredAccount load() {
        Path p = storePath();
        if (!Files.isRegularFile(p)) {
            return null;
        }
        try {
            StoredAccount a = GSON.fromJson(Files.readString(p, StandardCharsets.UTF_8), StoredAccount.class);
            if (a == null || a.name() == null || a.uuid() == null) {
                return null;
            }
            return a;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** 保存（原子替换，避免写一半断电把文件写坏）。 */
    public static void save(StoredAccount account) {
        if (account == null) {
            return;
        }
        Path p = storePath();
        try {
            Files.createDirectories(p.getParent());
            Path tmp = p.resolveSibling("account.json.tmp");
            Files.writeString(tmp, GSON.toJson(account), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException ignored) {
            // 写不进去只影响下次自动登录
        }
    }

    /** 登出：删掉账号文件。 */
    public static void clear() {
        try {
            Files.deleteIfExists(storePath());
            Files.deleteIfExists(storePath().resolveSibling("account.json.tmp"));
        } catch (IOException ignored) {
            // 忽略
        }
    }

    /** 从一次完整登录结果构造待保存记录。 */
    public static StoredAccount fromSession(MinecraftSession session) {
        return new StoredAccount("microsoft", session.name(), session.uuid(), session.accessToken(),
                session.refreshToken(), session.xuid(), System.currentTimeMillis());
    }

    /** 转成启动参数用的账号信息。 */
    public static AccountInfo toAccountInfo(StoredAccount stored) {
        if (stored == null) {
            return null;
        }
        return new AccountInfo(stored.name(), stored.uuid(), stored.accessToken(),
                "microsoft".equals(stored.type()) ? "msa" : "legacy",
                stored.xuid() == null ? "0" : stored.xuid());
    }
}
