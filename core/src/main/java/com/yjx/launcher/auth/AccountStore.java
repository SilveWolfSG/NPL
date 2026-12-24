package com.yjx.launcher.auth;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.yjx.launcher.AppPaths;
import com.yjx.launcher.util.AtomicFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;

/**
 * 账号本地存储：{@code ~/.nullpointer/account.json}。
 *
 * <p>保存 refresh_token 以便下次静默续期，否则每次开启动器都要重新扫码。</p>
 *
 * <p><b>安全说明</b>：access_token / refresh_token 用 Windows DPAPI 按当前用户加密后才落盘
 * （落盘结构带 {@code "protection":"dpapi"}），密钥由系统管理，源码里没有任何硬编码密钥。
 * 只有 type / name / uuid / xuid / acquiredAtMillis 这些非敏感字段明文保存。</p>
 *
 * <p>旧版本的明文 account.json 仍可读取：{@link #load()} 读到旧格式后会立刻用加密格式
 * 原子替换原文件，再返回账号（用户不用重新登录）。迁移失败时保留原文件不动、账号照常返回，
 * 但状态是 {@link LoadStatus#LEGACY_UNPROTECTED} 并带告警原因，由界面提示用户。</p>
 *
 * <p>安全存储不可用（非 Windows、DPAPI 失败）时 {@link #save} 抛
 * {@link AccountStoreException}，<b>绝不</b>回退成明文写入；{@link #load()} 解密失败也
 * 不会悄悄当成「没登录」，而是返回明确的状态和中文原因。没保存过账号是
 * {@link LoadStatus#MISSING}，不算错误。</p>
 *
 * <p>所有读写都在类级锁内串行：加载触发的迁移写回、续期写回、登录落盘互不踩踏。</p>
 */
public final class AccountStore {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** 账号文件读写 / 迁移的互斥锁（同一 JVM 内所有调用方共用）。 */
    private static final Object LOCK = new Object();

    /** 加密落盘格式版本。 */
    private static final int FORMAT_VERSION = 2;
    /** 落盘保护方式：Windows DPAPI（当前用户）。 */
    private static final String PROTECTION_DPAPI = "dpapi";

    /** 落盘结构。acquiredAt 用于判断令牌是否快过期。 */
    public record StoredAccount(String type,
                                String name,
                                String uuid,
                                String accessToken,
                                String refreshToken,
                                String xuid,
                                long acquiredAtMillis) {
    }

    /** 加载状态。除 OK / MISSING 外都带可展示的中文原因。 */
    public enum LoadStatus {
        /** 读取成功（旧版明文在这一步自动加密迁移成功也算 OK）。 */
        OK,
        /** 还没保存过账号（正常情况，不是错误）。 */
        MISSING,
        /** 旧版明文凭据读出来了，但没能迁移到加密存储：账号仍返回，message 是告警。 */
        LEGACY_UNPROTECTED,
        /** 文件内容不是合法 JSON 或缺少必要字段。 */
        CORRUPT,
        /** 加密凭据解密失败（换了 Windows 用户 / 电脑、文件被改动、或当前系统不是 Windows）。 */
        DECRYPT_FAILED,
        /** 文件里的 protection 字段不是当前版本认识的方式。 */
        UNSUPPORTED_FORMAT,
        /** 读取账号文件失败（IO）。 */
        READ_FAILED
    }

    /**
     * 加载结果。
     *
     * @param status  加载状态
     * @param account 读到的账号；失败或没登录过时为 null（LEGACY_UNPROTECTED 时仍可用）
     * @param message 面向用户的中文原因 / 告警；OK 与 MISSING 时为 null
     */
    public record LoadResult(LoadStatus status, StoredAccount account, String message) {

        /** 是否正常读取成功。 */
        public boolean ok() {
            return status == LoadStatus.OK;
        }

        /** 是否拿到了可用账号（LEGACY_UNPROTECTED 时仍为 true，但要留意 message）。 */
        public boolean hasAccount() {
            return account != null;
        }
    }

    /** 加密后的落盘结构（format v2）：令牌只存在于 sealed（DPAPI 密文的 Base64）里。 */
    private record ProtectedAccount(int version,
                                    String protection,
                                    String type,
                                    String name,
                                    String uuid,
                                    String xuid,
                                    long acquiredAtMillis,
                                    String sealed) {
    }

    /** 被 DPAPI 保护的明文内容：只包含敏感令牌。 */
    private record TokenPair(String accessToken, String refreshToken) {
    }

    private AccountStore() {
    }

    public static Path storePath() {
        return AppPaths.configDir().resolve("account.json");
    }

    /**
     * 读取已登录账号，并报告失败原因。
     *
     * <p>读到旧版明文文件时会在这一步立刻用 DPAPI 加密后原子替换原文件；迁移失败不动原文件，
     * 返回 {@link LoadStatus#LEGACY_UNPROTECTED} + 账号 + 告警。没有账号文件返回
     * {@link LoadStatus#MISSING}（不是错误）。</p>
     */
    public static LoadResult load() {
        synchronized (LOCK) {
            Path p = storePath();
            if (!Files.isRegularFile(p)) {
                return new LoadResult(LoadStatus.MISSING, null, null);
            }
            String text;
            try {
                text = Files.readString(p, StandardCharsets.UTF_8);
            } catch (IOException | RuntimeException e) {
                // 具体异常（权限 / 占用等）留在 cause 里，界面只显示可读原因
                return new LoadResult(LoadStatus.READ_FAILED, null,
                        "读取账号文件失败（请检查文件权限或是否被其它程序占用），请重新登录");
            }
            JsonObject obj = parseObject(text);
            if (obj == null) {
                return new LoadResult(LoadStatus.CORRUPT, null, "账号文件内容损坏（不是合法 JSON），请重新登录");
            }
            String protection = optionalString(obj, "protection");
            if (protection == null) {
                return loadLegacyPlaintextLocked(text, obj);
            }
            if (!PROTECTION_DPAPI.equals(protection)) {
                return new LoadResult(LoadStatus.UNSUPPORTED_FORMAT, null,
                        "不支持的账号凭据保护方式（protection=" + safeLabel(protection) + "），请重新登录");
            }
            return loadProtected(obj);
        }
    }

    /** 只要账号、不关心失败原因时的便捷入口；读取 / 解密失败返回 null。 */
    public static StoredAccount loadAccount() {
        return load().account();
    }

    /**
     * 读取旧版明文 account.json 并立刻迁移到 DPAPI 加密格式。
     *
     * <p>迁移写入走原子替换：要么完整得到加密文件，要么原明文文件原封不动。
     * 迁移失败时账号照样返回（用户不会被登出），但状态是 LEGACY_UNPROTECTED。</p>
     */
    private static LoadResult loadLegacyPlaintextLocked(String originalText, JsonObject obj) {
        StoredAccount a;
        try {
            a = GSON.fromJson(obj, StoredAccount.class);
        } catch (RuntimeException e) {
            a = null;
        }
        if (a == null || a.name() == null || a.uuid() == null) {
            return new LoadResult(LoadStatus.CORRUPT, null, "账号文件内容不完整（缺少 name/uuid），请重新登录");
        }
        try {
            saveLocked(a);
        } catch (AccountStoreException e) {
            // 迁移失败：原子写失败不会破坏原文件；账号仍可用，但必须告诉用户还留着明文
            return new LoadResult(LoadStatus.LEGACY_UNPROTECTED, a,
                    "旧版明文账号凭据未能迁移到加密存储：" + e.getMessage());
        }
        // 旧目录 ~/.ylauncher 里如果还留着一模一样的明文副本，一并清掉
        deleteLegacyPlaintextCopy(originalText);
        return new LoadResult(LoadStatus.OK, a, null);
    }

    /** 解析 DPAPI 加密格式：解出令牌后组装成对外的 StoredAccount，明文用完即丢。 */
    private static LoadResult loadProtected(JsonObject obj) {
        ProtectedAccount pa;
        try {
            pa = GSON.fromJson(obj, ProtectedAccount.class);
        } catch (RuntimeException e) {
            pa = null;
        }
        if (pa == null || pa.name() == null || pa.uuid() == null) {
            return new LoadResult(LoadStatus.CORRUPT, null, "账号文件内容不完整（缺少 name/uuid），请重新登录");
        }
        if (pa.version() > FORMAT_VERSION) {
            return new LoadResult(LoadStatus.UNSUPPORTED_FORMAT, null,
                    "账号文件由更新版本的启动器保存（version=" + pa.version() + "），请升级启动器或重新登录");
        }
        if (pa.sealed() == null || pa.sealed().isBlank()) {
            return new LoadResult(LoadStatus.DECRYPT_FAILED, null, "账号文件缺少加密凭据字段，请重新登录");
        }
        byte[] blob;
        try {
            blob = Base64.getDecoder().decode(pa.sealed().strip());
        } catch (IllegalArgumentException e) {
            return new LoadResult(LoadStatus.DECRYPT_FAILED, null,
                    "已保存的账号凭据密文损坏（Base64 解码失败），请重新登录");
        }
        String plain;
        try {
            plain = new String(SecureStorage.unprotect(blob), StandardCharsets.UTF_8);
        } catch (AccountStoreException e) {
            return new LoadResult(LoadStatus.DECRYPT_FAILED, null, e.getMessage());
        }
        TokenPair pair;
        try {
            pair = GSON.fromJson(plain, TokenPair.class);
        } catch (RuntimeException e) {
            pair = null;
        }
        if (pair == null) {
            return new LoadResult(LoadStatus.DECRYPT_FAILED, null, "解密后的账号凭据格式异常，请重新登录");
        }
        String type = (pa.type() == null || pa.type().isBlank()) ? "microsoft" : pa.type();
        StoredAccount a = new StoredAccount(type, pa.name(), pa.uuid(),
                pair.accessToken(), pair.refreshToken(), pa.xuid(), pa.acquiredAtMillis());
        return new LoadResult(LoadStatus.OK, a, null);
    }

    /**
     * 保存（DPAPI 加密 + 原子替换，避免写一半断电把文件写坏）。
     *
     * @throws AccountStoreException 加密失败 / 安全存储不可用 / 写盘失败；失败时不会留下明文
     */
    public static void save(StoredAccount account) throws AccountStoreException {
        if (account == null) {
            return;
        }
        synchronized (LOCK) {
            saveLocked(account);
        }
    }

    /** 调用方必须已持有 {@link #LOCK}。 */
    private static void saveLocked(StoredAccount account) throws AccountStoreException {
        // 1) 只有两个令牌交给 DPAPI 加密；name/uuid 等非敏感字段保留明文
        String sealed = sealTokens(account);
        String type = (account.type() == null || account.type().isBlank()) ? "microsoft" : account.type();
        ProtectedAccount pa = new ProtectedAccount(FORMAT_VERSION, PROTECTION_DPAPI, type, account.name(),
                account.uuid(), account.xuid(), account.acquiredAtMillis(), sealed);
        // 2) 原子写：临时文件 + fsync + 原子改名，写一半断电也不会把账号文件写坏
        try {
            AtomicFile.writeString(storePath(), GSON.toJson(pa));
        } catch (IOException | RuntimeException e) {
            // 具体异常（只读 / 被占用 / 磁盘等）挂在 cause 上，提示文案不带一长串路径
            throw new AccountStoreException(AccountStoreException.Reason.WRITE_FAILED,
                    "写入账号文件失败（请检查账号文件是否只读 / 被占用，或磁盘是否可写）", e);
        }
    }

    /** 把令牌序列化成 JSON 后 DPAPI 加密并 Base64；明文缓冲用完清零。 */
    private static String sealTokens(StoredAccount account) throws AccountStoreException {
        byte[] plain;
        try {
            plain = GSON.toJson(new TokenPair(account.accessToken(), account.refreshToken()))
                    .getBytes(StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            throw new AccountStoreException(AccountStoreException.Reason.ENCRYPT_FAILED,
                    "账号凭据序列化失败，未保存（不会以明文保存）", e);
        }
        try {
            return Base64.getEncoder().encodeToString(SecureStorage.protect(plain));
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    /**
     * 旧目录里若还有和新迁移源内容完全一致的明文 account.json，删除它。
     * 只删内容一致的副本：内容不同（可能是更早的账号）不碰，避免误删用户数据。
     */
    private static void deleteLegacyPlaintextCopy(String originalText) {
        try {
            Path legacy = AppPaths.legacyDir().resolve("account.json");
            Path current = storePath();
            if (!Files.isRegularFile(legacy)
                    || legacy.toAbsolutePath().normalize().equals(current.toAbsolutePath().normalize())) {
                return;
            }
            if (originalText.equals(Files.readString(legacy, StandardCharsets.UTF_8))) {
                Files.deleteIfExists(legacy);
            }
        } catch (IOException | RuntimeException ignored) {
            // 旧目录副本清不掉不影响本次迁移；新文件已经是加密格式
        }
    }

    /** 登出：删掉账号文件。 */
    public static void clear() {
        synchronized (LOCK) {
            try {
                Files.deleteIfExists(storePath());
                Files.deleteIfExists(storePath().resolveSibling("account.json.tmp"));
            } catch (IOException | RuntimeException ignored) {
                // 忽略
            }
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

    // ===== 内部工具 =====

    private static JsonObject parseObject(String text) {
        try {
            JsonElement el = JsonParser.parseString(text);
            return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String optionalString(JsonObject o, String key) {
        JsonElement el = o.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) {
            return null;
        }
        try {
            return el.getAsString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String safeLabel(String s) {
        String clean = s == null ? "" : s.replace('\r', ' ').replace('\n', ' ').strip();
        return clean.length() > 40 ? clean.substring(0, 40) + "..." : clean;
    }
}
