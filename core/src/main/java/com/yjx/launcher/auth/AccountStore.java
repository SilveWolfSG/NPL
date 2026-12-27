package com.yjx.launcher.auth;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.yjx.launcher.AppPaths;
import com.yjx.launcher.util.AtomicFile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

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
 * <p>旧目录 {@code ~/.ylauncher/account.json} 里的明文副本如果内容不同或没能删掉，会原样保留；
 * 之后每次 {@link #load()}（包括已迁移成加密格式、已登出、读取失败等情况）都会附带
 * {@link #legacyPlaintextWarning()} 的残留提醒，直到用户手动删除旧副本为止。</p>
 *
 * <p>安全存储不可用（非 Windows、DPAPI 失败）时 {@link #save} 抛
 * {@link AccountStoreException}，<b>绝不</b>回退成明文写入；{@link #load()} 解密失败也
 * 不会悄悄当成「没登录」，而是返回明确的状态和中文原因。没保存过账号是
 * {@link LoadStatus#MISSING}，不算错误。</p>
 *
 * <p>所有读写都在类级锁内串行：加载触发的迁移写回、续期写回、登录落盘互不踩踏。账号目录是
 * 多个进程共用的（GUI、CLI、正版启动脚本可能各是一个 JVM），所以真正落盘时还会在独立的
 * {@code account.lock} 文件锁内进行；写入遇到已有记录时用持久化的 {@code revision} 做比较，
 * 只有磁盘状态仍是操作开始时看到的那一份才允许覆盖。</p>
 */
public final class AccountStore {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** 账号文件读写 / 迁移的互斥锁（同一 JVM 内所有调用方共用）。 */
    private static final Object LOCK = new Object();

    /** 加密落盘格式版本。 */
    private static final int FORMAT_VERSION = 2;
    /** 落盘保护方式：Windows DPAPI（当前用户）。 */
    private static final String PROTECTION_DPAPI = "dpapi";
    /** 默认账号类型。 */
    private static final String TYPE_MICROSOFT = "microsoft";

    /** 当前使用的加解密实现；正式运行固定为系统 DPAPI，测试可临时换入假实现。 */
    private static volatile AccountCipher cipher = SecureStorage.DPAPI;

    /** 落盘结构。acquiredAt 用于判断令牌是否快过期。 */
    public record StoredAccount(String type,
                                String name,
                                String uuid,
                                String accessToken,
                                String refreshToken,
                                String xuid,
                                long acquiredAtMillis) {
    }

    /**
     * 读盘结果加上当前磁盘账号状态的修订标识。
     *
     * @param result   与 {@link #load()} 相同的加载结果
     * @param revision 不透明修订值：有账号时为文件里保存的 revision（旧文件没有该字段时用原始
     *                 文件字节的 SHA-256 指纹）；确认没有账号文件时为 null
     */
    public record AccountSnapshot(LoadResult result, String revision) {

        /** 读到的账号；失败或没有账号时为 null。 */
        public StoredAccount account() {
            return result.account();
        }

        /** 加载状态。 */
        public LoadStatus status() {
            return result.status();
        }
    }

    /** {@link #saveIfRevision} 的结果。 */
    public enum SaveOutcome {
        /** 磁盘上的修订与预期一致，新账号已经写入。 */
        SAVED,
        /** 磁盘上的账号状态已经变化（被别的线程 / 进程改过），本次没有写入。 */
        STALE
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
     * @param message 面向用户的中文原因 / 告警；没有告警时为 null。除读取 / 迁移失败外，
     *                旧目录里还留着明文副本时也会在这里给出残留提醒（见 {@link #legacyPlaintextWarning()}）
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
                                    String sealed,
                                    String revision) {
    }

    /** 持有类级锁与状态锁期间读到的一份账号状态。 */
    private record AccountState(LoadResult result, String revision) {
    }

    /** 被 DPAPI 保护的明文内容：只包含敏感令牌。 */
    private record TokenPair(String accessToken, String refreshToken) {
    }

    /** 字段校验失败：携带对应的加载状态与可直接展示的中文原因。 */
    private static final class BadFormat extends Exception {

        private static final long serialVersionUID = 1L;
        private final LoadStatus status;

        BadFormat(LoadStatus status, String message) {
            super(message);
            this.status = status;
        }
    }

    private AccountStore() {
    }

    // ===== 测试钩子（包内可见，仅供单元测试替换加解密实现） =====

    static void useCipherForTests(AccountCipher replacement) {
        AccountCipher checked = Objects.requireNonNull(replacement, "replacement");
        synchronized (LOCK) {
            cipher = checked;
        }
    }

    static void resetCipherForTests() {
        synchronized (LOCK) {
            cipher = SecureStorage.DPAPI;
        }
    }

    public static Path storePath() {
        return AppPaths.configDir().resolve("account.json");
    }

    /**
     * 只读检查旧目录 {@code ~/.ylauncher/account.json} 是否仍然存在，按三种结果给出提醒：
     * <ul>
     *   <li>确认不存在：返回 null；</li>
     *   <li>确认存在：提醒旧文件可能仍包含旧的明文凭据；</li>
     *   <li>无法确认（权限不足、路径不可访问等）：返回谨慎的检查提示，不判断文件里是否还有明文。</li>
     * </ul>
     *
     * <p>只看文件属性，不读取、不解析、不回显副本里的任何内容，也不会删除或改动它；检测过程
     * 不经过 {@link AppPaths#configDir()}，不会触发目录迁移或写盘。</p>
     *
     * <p>{@link #load()} 每次都会把这条提醒合并进 {@link LoadResult#message()}，所以重启后读取
     * 加密账号、或者退出登录后主账号文件已删掉，只要旧副本还在或无法确认就会继续提示。</p>
     */
    public static String legacyPlaintextWarning() {
        Path legacy;
        try {
            legacy = AppPaths.legacyDir().resolve("account.json");
        } catch (RuntimeException e) {
            return legacyUnknownWarning("~/.ylauncher/account.json");
        }
        boolean exists;
        try {
            exists = legacyFileChecker.exists(legacy);
        } catch (NoSuchFileException e) {
            // 明确不存在：静默
            return null;
        } catch (IOException | RuntimeException e) {
            // 权限不足、路径不是目录等：无法判断是否存在，只提醒用户手动检查，不断言一定有明文
            return legacyUnknownWarning(legacy.toString());
        }
        if (!exists) {
            return null;
        }
        return "旧版账号目录（~/.ylauncher）中仍留有旧账号文件：" + legacy
                + "。该文件可能仍包含旧的明文凭据，启动器不会自动处理这份旧副本，请确认后手动删除。";
    }

    private static String legacyUnknownWarning(String where) {
        return "无法确认旧版账号文件是否存在（" + where
                + "），请手动检查旧目录（~/.ylauncher）是否留有明文凭据，确认后自行处理。";
    }

    /** 判断旧账号副本是否存在：确认存在返回 true，确认不存在抛 NoSuchFileException，其它异常表示无法判断。 */
    @FunctionalInterface
    interface LegacyFileChecker {
        boolean exists(Path legacyFile) throws IOException;
    }

    private static volatile LegacyFileChecker legacyFileChecker = AccountStore::probeLegacyFile;

    private static boolean probeLegacyFile(Path legacyFile) throws IOException {
        // readAttributes 能区分「文件不存在」与「没有任何权限 / 路径不可访问」；Files.exists 会把两者都变成 false
        Path dir = legacyFile.getParent();
        if (dir != null) {
            BasicFileAttributes dirAttributes;
            try {
                dirAttributes = Files.readAttributes(dir, BasicFileAttributes.class);
            } catch (NoSuchFileException e) {
                // 旧目录本身确认不存在，里面的账号文件自然也不存在
                return false;
            }
            if (!dirAttributes.isDirectory()) {
                // 旧目录路径被普通文件占着：不能因为取不到子路径属性就当成“没有残留”，按无法确认处理
                throw new java.nio.file.FileSystemException(dir.toString(), null, "旧版账号目录路径不是目录，无法确认其中是否有账号文件");
            }
        }
        Files.readAttributes(legacyFile, BasicFileAttributes.class);
        return true;
    }

    /** 测试钩子：替换旧副本存在性探测，用来模拟权限不足 / 其它 IO 失败（包内可见）。 */
    static void useLegacyFileCheckerForTests(LegacyFileChecker checker) {
        legacyFileChecker = Objects.requireNonNull(checker, "checker");
    }

    static void resetLegacyFileCheckerForTests() {
        legacyFileChecker = AccountStore::probeLegacyFile;
    }

    /**
     * 读取已登录账号，并报告失败原因。
     *
     * <p>读到旧版明文文件时会在这一步立刻用 DPAPI 加密后原子替换原文件；迁移失败不动原文件，
     * 返回 {@link LoadStatus#LEGACY_UNPROTECTED} + 账号 + 告警。没有账号文件返回
     * {@link LoadStatus#MISSING}（不是错误）。只要旧目录里还留有明文副本，无论本次读取是什么
     * 状态，返回的告警里都会带上残留提醒（迁移当次已有专门针对该副本的详细告警时不重复追加）。</p>
     */
    public static LoadResult load() {
        return loadSnapshot().result();
    }

    /**
     * 读取账号并附带当前磁盘状态的修订标识，供「只有磁盘仍是我看到的那一份才写回」的提交使用。
     *
     * <p>整个读取（包括旧明文迁移写回）都在类级锁与跨进程状态锁内完成。修订标识在账号文件
     * 确认不存在时为 null；有文件时为文件里保存的 {@code revision}，老版本 v2 文件没有该字段
     * 时退化为原始文件字节的 SHA-256 指纹（只有密文与元数据，不涉及明文令牌）。</p>
     */
    public static AccountSnapshot loadSnapshot() {
        synchronized (LOCK) {
            AccountState state;
            try (AccountLocks.Lease ignored = AccountLocks.acquireState()) {
                state = readStateLocked(true);
            } catch (IOException | RuntimeException e) {
                state = new AccountState(new LoadResult(LoadStatus.READ_FAILED, null,
                        "读取账号文件失败（无法获取账号状态锁，请检查配置目录权限或是否被其它程序占用），请重新登录"),
                        unreadableRevision());
            }
            return new AccountSnapshot(withLegacyPlaintextWarning(state.result()), state.revision());
        }
    }

    /**
     * 当前磁盘账号状态的修订标识：确认没有账号文件时为 null；有账号时为持久化的 revision，
     * 老文件退化为文件指纹；文件存在但读不了时返回一个每次都不相同的不可匹配值。
     * 只读检查，不会触发旧明文迁移写回。
     */
    public static String currentRevision() {
        synchronized (LOCK) {
            try (AccountLocks.Lease ignored = AccountLocks.acquireState()) {
                return readStateLocked(false).revision();
            } catch (IOException | RuntimeException e) {
                return unreadableRevision();
            }
        }
    }

    /** 调用方必须已持有 {@link #LOCK} 与状态锁。migrate=false 时只读检查，不写回、不清理旧副本。 */
    private static AccountState readStateLocked(boolean migrate) {
        Path p = storePath();
        if (!Files.isRegularFile(p)) {
            return new AccountState(new LoadResult(LoadStatus.MISSING, null, null), null);
        }
        String text;
        try {
            text = Files.readString(p, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            // 具体异常（权限 / 占用等）留在 cause 里，界面只显示可读原因；修订值不可匹配，避免覆盖读不了的文件
            return new AccountState(new LoadResult(LoadStatus.READ_FAILED, null,
                    "读取账号文件失败（请检查文件权限或是否被其它程序占用），请重新登录"), unreadableRevision());
        }
        String fileRevision = "file-sha256:" + sha256Hex(text.getBytes(StandardCharsets.UTF_8));
        JsonObject obj = parseObject(text);
        if (obj == null) {
            return new AccountState(new LoadResult(LoadStatus.CORRUPT, null, "账号文件内容损坏（不是合法 JSON），请重新登录"),
                    fileRevision);
        }

        // protection 键本身存在时，无论值是什么类型都按加密格式处理，绝不当作旧明文迁移。
        if (obj.has("protection")) {
            JsonElement protectionEl = obj.get("protection");
            if (protectionEl == null || !isString(protectionEl)) {
                return new AccountState(new LoadResult(LoadStatus.CORRUPT, null,
                        "账号文件的 protection 字段格式错误（应为字符串），请重新登录"), fileRevision);
            }
            String protection = protectionEl.getAsString();
            if (protection.isBlank()) {
                return new AccountState(new LoadResult(LoadStatus.UNSUPPORTED_FORMAT, null,
                        "账号文件的凭据保护方式为空（protection 无效），请重新登录"), fileRevision);
            }
            if (!PROTECTION_DPAPI.equals(protection)) {
                return new AccountState(new LoadResult(LoadStatus.UNSUPPORTED_FORMAT, null,
                        "不支持的账号凭据保护方式（protection=" + safeLabel(protection) + "），请重新登录"), fileRevision);
            }
            return loadProtected(obj, fileRevision);
        }

        // 没有 protection 却带 version / sealed，说明是损坏的加密文件头，同样不能按旧明文迁移。
        if (obj.has("version") || obj.has("sealed")) {
            return new AccountState(new LoadResult(LoadStatus.CORRUPT, null,
                    "账号文件头部损坏（缺少 protection 标记），请重新登录"), fileRevision);
        }
        return loadLegacyPlaintextLocked(text, obj, fileRevision, migrate);
    }

    /**
     * 把旧目录残留明文副本的提醒合并进加载结果：原有失败 / 告警原因保留在前面，残留提醒另起一行。
     * 迁移当次已经给出针对旧副本的详细告警时直接返回，避免同一段话重复出现。
     */
    private static LoadResult withLegacyPlaintextWarning(LoadResult result) {
        if (result.status() == LoadStatus.OK && result.message() != null) {
            // 只有旧明文迁移成功时 OK 才会带 message，且内容已经是旧副本清理 / 残留的专门说明
            return result;
        }
        String warning = legacyPlaintextWarning();
        if (warning == null) {
            return result;
        }
        String message = result.message();
        String merged = message == null || message.isBlank() ? warning : message + "\n" + warning;
        return new LoadResult(result.status(), result.account(), merged);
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
    private static AccountState loadLegacyPlaintextLocked(String originalText, JsonObject obj,
                                                         String fileRevision, boolean migrate) {
        StoredAccount a;
        try {
            String name = requiredText(obj, "name");
            String uuid = requiredText(obj, "uuid");
            String type = normalizeType(optionalText(obj, "type"));
            String xuid = optionalText(obj, "xuid");
            long acquiredAtMillis = readAcquiredAtMillis(obj, false);
            String accessToken = readLegacyToken(obj, "accessToken");
            String refreshToken = readLegacyToken(obj, "refreshToken");
            if (isMicrosoft(type) && accessToken == null && refreshToken == null) {
                return new AccountState(new LoadResult(LoadStatus.CORRUPT, null, "账号文件缺少登录令牌，请重新登录"),
                        fileRevision);
            }
            a = new StoredAccount(type, name, uuid, accessToken, refreshToken, xuid, acquiredAtMillis);
        } catch (BadFormat e) {
            return new AccountState(new LoadResult(LoadStatus.CORRUPT, null, e.getMessage()), fileRevision);
        }
        if (!migrate) {
            // 只读查询修订值：原文件仍是旧明文，修订就是它的指纹，不在这里写盘
            return new AccountState(new LoadResult(LoadStatus.LEGACY_UNPROTECTED, a, null), fileRevision);
        }
        String newRevision;
        try {
            newRevision = saveLocked(a);
        } catch (AccountStoreException e) {
            // 迁移失败：原子写失败不会破坏原文件；账号仍可用，但必须告诉用户还留着明文
            return new AccountState(new LoadResult(LoadStatus.LEGACY_UNPROTECTED, a,
                    "旧版明文账号凭据未能迁移到加密存储：" + e.getMessage()
                            + "。原文件未改动，账号仍可使用，但凭据仍以明文保存在磁盘上，请尽快重新登录以完成加密保存。"),
                    fileRevision);
        }
        // 新加密文件已经落盘，再处理旧目录 ~/.ylauncher 里可能残留的明文副本
        String warning = deleteLegacyPlaintextCopy(originalText);
        return new AccountState(new LoadResult(LoadStatus.OK, a, warning), newRevision);
    }

    /** 解析并校验加密格式：解出令牌后组装成对外的 StoredAccount，可清零的明文缓冲用完即清零。 */
    private static AccountState loadProtected(JsonObject obj, String fileRevision) {
        String type;
        String name;
        String uuid;
        String xuid;
        long acquiredAtMillis;
        String sealed;
        String storedRevision;
        try {
            validateVersion(obj);
            storedRevision = readRevision(obj);
            JsonElement sealedEl = obj.get("sealed");
            if (sealedEl == null) {
                return new AccountState(new LoadResult(LoadStatus.DECRYPT_FAILED, null, "账号文件缺少加密凭据字段，请重新登录"),
                        fileRevision);
            }
            if (!isString(sealedEl)) {
                return new AccountState(new LoadResult(LoadStatus.CORRUPT, null,
                        "账号文件的 sealed 字段格式错误（应为字符串），请重新登录"), fileRevision);
            }
            sealed = sealedEl.getAsString();
            if (sealed.isBlank()) {
                return new AccountState(new LoadResult(LoadStatus.DECRYPT_FAILED, null, "账号文件缺少加密凭据字段，请重新登录"),
                        fileRevision);
            }
            name = requiredText(obj, "name");
            uuid = requiredText(obj, "uuid");
            type = normalizeType(optionalText(obj, "type"));
            xuid = optionalText(obj, "xuid");
            acquiredAtMillis = readAcquiredAtMillis(obj, true);
        } catch (BadFormat e) {
            return new AccountState(new LoadResult(e.status, null, e.getMessage()), fileRevision);
        }

        byte[] blob = null;
        byte[] plainBytes = null;
        try {
            try {
                blob = Base64.getDecoder().decode(sealed.strip());
            } catch (IllegalArgumentException e) {
                return new AccountState(new LoadResult(LoadStatus.DECRYPT_FAILED, null,
                        "已保存的账号凭据密文损坏（Base64 解码失败），请重新登录"), fileRevision);
            }
            try {
                // 解密结果只保存在 byte[] 里，解析期间不创建完整的明文 String
                plainBytes = currentCipher().unprotect(blob);
            } catch (AccountStoreException e) {
                String msg = e.getMessage();
                if (msg == null || msg.isBlank()) {
                    msg = "解密已保存的账号凭据失败，请重新登录";
                }
                return new AccountState(new LoadResult(LoadStatus.DECRYPT_FAILED, null, msg), fileRevision);
            }
            TokenPair pair;
            try {
                pair = parseTokenPair(plainBytes);
            } catch (BadFormat e) {
                return new AccountState(new LoadResult(LoadStatus.DECRYPT_FAILED, null, e.getMessage()), fileRevision);
            }
            if (isMicrosoft(type) && isBlank(pair.accessToken()) && isBlank(pair.refreshToken())) {
                return new AccountState(new LoadResult(LoadStatus.DECRYPT_FAILED, null,
                        "已保存的账号凭据缺少登录令牌，请重新登录"), fileRevision);
            }
            StoredAccount a = new StoredAccount(type, name, uuid,
                    pair.accessToken(), pair.refreshToken(), xuid, acquiredAtMillis);
            // 新文件带 revision；老版本 v2 文件没有该字段，用原始文件指纹作为修订值
            String revision = storedRevision != null ? storedRevision : fileRevision;
            return new AccountState(new LoadResult(LoadStatus.OK, a, null), revision);
        } finally {
            if (plainBytes != null) {
                Arrays.fill(plainBytes, (byte) 0);
            }
            if (blob != null) {
                Arrays.fill(blob, (byte) 0);
            }
        }
    }

    /**
     * 保存（DPAPI 加密 + 原子替换，避免写一半断电把文件写坏）。
     *
     * <p>每次保存都会生成新的随机 revision。需要「磁盘没被别人改过才写」的场景请用
     * {@link #saveIfRevision(String, StoredAccount)}。整个保存在类级锁与跨进程状态锁内完成。</p>
     *
     * @throws AccountStoreException 账号数据不合法 / 加密失败 / 安全存储不可用 / 写盘失败；失败时不会留下明文
     */
    public static void save(StoredAccount account) throws AccountStoreException {
        if (account == null) {
            return;
        }
        synchronized (LOCK) {
            try (AccountLocks.Lease ignored = AccountLocks.acquireState()) {
                saveLocked(account);
            } catch (IOException | RuntimeException e) {
                throw new AccountStoreException(AccountStoreException.Reason.WRITE_FAILED,
                        "写入账号文件失败（无法获取账号状态锁，请检查配置目录权限或是否被其它程序占用）", e);
            }
        }
    }

    /**
     * 只有当前磁盘上的账号修订仍等于 {@code expectedRevision} 时才保存，否则不写盘并返回
     * {@link SaveOutcome#STALE}。比较与写入在类级锁 + 状态锁内是同一个状态转换，跨线程、跨进程
     * 的并发提交只有一个能成功。
     *
     * @param expectedRevision 操作开始时 {@link #loadSnapshot()} 返回的修订值；null 表示当时确认
     *                         没有账号文件（例如首次登录），此时只要磁盘上仍没有账号文件才写
     * @throws AccountStoreException 账号数据不合法 / 加密失败 / 安全存储不可用 / 写盘失败；STALE 不抛异常
     */
    public static SaveOutcome saveIfRevision(String expectedRevision, StoredAccount account)
            throws AccountStoreException {
        if (account == null) {
            throw new AccountStoreException(AccountStoreException.Reason.INVALID_ACCOUNT,
                    "账号信息不完整（缺少账号数据），未保存");
        }
        synchronized (LOCK) {
            try (AccountLocks.Lease ignored = AccountLocks.acquireState()) {
                // 先校验，明显非法的数据直接报错，不因修订过期而被当成 STALE 吞掉
                validateForSave(account);
                AccountState current = readStateLocked(false);
                if (!Objects.equals(current.revision(), expectedRevision)) {
                    return SaveOutcome.STALE;
                }
                saveLocked(account);
                return SaveOutcome.SAVED;
            } catch (IOException | RuntimeException e) {
                throw new AccountStoreException(AccountStoreException.Reason.WRITE_FAILED,
                        "写入账号文件失败（无法获取账号状态锁，请检查配置目录权限或是否被其它程序占用）", e);
            }
        }
    }

    /** 调用方必须已持有 {@link #LOCK} 与状态锁；返回写入后新生成的修订标识。 */
    private static String saveLocked(StoredAccount account) throws AccountStoreException {
        validateForSave(account);
        // 1) 只有两个令牌交给 DPAPI 加密；name/uuid 等非敏感字段保留明文
        String sealed = sealTokens(account);
        String type = normalizeType(account.type());
        // 2) 每次写入生成新的不透明修订值（随机 UUID，不包含任何凭据）；旧修订随之失效
        String revision = UUID.randomUUID().toString();
        ProtectedAccount pa = new ProtectedAccount(FORMAT_VERSION, PROTECTION_DPAPI, type, account.name(),
                account.uuid(), account.xuid(), account.acquiredAtMillis(), sealed, revision);
        // 3) 原子写：临时文件 + fsync + 原子改名，写一半断电也不会把账号文件写坏
        try {
            AtomicFile.writeString(storePath(), GSON.toJson(pa));
        } catch (IOException | RuntimeException e) {
            // 具体异常（只读 / 被占用 / 磁盘等）挂在 cause 上，提示文案不带一长串路径
            throw new AccountStoreException(AccountStoreException.Reason.WRITE_FAILED,
                    "写入账号文件失败（请检查账号文件是否只读 / 被占用，或磁盘是否可写）", e);
        }
        return revision;
    }

    /** 保存前校验账号数据，避免把空凭据或残缺记录写进存储。 */
    private static void validateForSave(StoredAccount account) throws AccountStoreException {
        if (isBlank(account.name()) || isBlank(account.uuid())) {
            throw new AccountStoreException(AccountStoreException.Reason.INVALID_ACCOUNT,
                    "账号信息不完整（缺少名称或 UUID），未保存");
        }
        String type = normalizeType(account.type());
        if (isMicrosoft(type) && isBlank(account.accessToken()) && isBlank(account.refreshToken())) {
            throw new AccountStoreException(AccountStoreException.Reason.INVALID_ACCOUNT,
                    "微软账号缺少登录令牌，未保存（不会以明文保存）");
        }
        if (account.acquiredAtMillis() < 0) {
            throw new AccountStoreException(AccountStoreException.Reason.INVALID_ACCOUNT,
                    "账号记录时间无效，未保存");
        }
    }

    /**
     * 把令牌序列化成 JSON 后加密并 Base64。
     *
     * <p>序列化直接写进可清零的字节缓冲，不生成完整的明文 JSON String；交给加密实现的也是
     * 一份可清零的拷贝，加密结束后无论成败都清零。需要说明的是，{@code StoredAccount} 与
     * {@code TokenPair} 里的 Java String 本身无法保证被清零，这里只是尽力减少明文副本并
     * 清零所有能清零的缓冲。</p>
     */
    private static String sealTokens(StoredAccount account) throws AccountStoreException {
        ZeroableByteArrayOutputStream buffer = new ZeroableByteArrayOutputStream();
        try {
            try (Writer writer = new OutputStreamWriter(buffer, StandardCharsets.UTF_8)) {
                GSON.toJson(new TokenPair(blankToNull(account.accessToken()), blankToNull(account.refreshToken())), writer);
            }
            byte[] plain = buffer.toByteArray();
            try {
                byte[] sealed = currentCipher().protect(plain);
                if (sealed == null || sealed.length == 0) {
                    throw new AccountStoreException(AccountStoreException.Reason.ENCRYPT_FAILED,
                            "账号凭据加密失败：安全存储返回空结果，未保存（不会以明文保存）");
                }
                return Base64.getEncoder().encodeToString(sealed);
            } finally {
                Arrays.fill(plain, (byte) 0);
            }
        } catch (AccountStoreException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new AccountStoreException(AccountStoreException.Reason.ENCRYPT_FAILED,
                    "账号凭据序列化或加密失败，未保存（不会以明文保存）", e);
        } finally {
            buffer.wipe();
        }
    }

    /**
     * 旧目录里若还有和新迁移源内容完全一致的明文 account.json，删除它。
     * 只删内容一致的副本：内容不同（可能是更早的账号）不碰，避免误删用户数据。
     *
     * @return 需要提示用户的告警文本；没有残留或已清理干净时返回 null
     */
    private static String deleteLegacyPlaintextCopy(String originalText) {
        Path legacy;
        Path current;
        try {
            legacy = AppPaths.legacyDir().resolve("account.json");
            current = storePath();
        } catch (RuntimeException e) {
            return "账号已迁移为加密存储，但无法定位旧目录中的明文副本，请手动检查旧目录（~/.ylauncher/account.json）并删除残留的明文凭据。";
        }
        try {
            if (!Files.isRegularFile(legacy)
                    || legacy.toAbsolutePath().normalize().equals(current.toAbsolutePath().normalize())) {
                return null;
            }
        } catch (RuntimeException e) {
            return "账号已迁移为加密存储，但无法检查旧目录中的明文副本：" + legacy
                    + "。该文件可能仍留有明文凭据，建议手动检查并删除。";
        }
        String legacyText;
        try {
            legacyText = Files.readString(legacy, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            return "账号已迁移为加密存储，但旧目录中的旧版账号文件无法读取、未自动删除：" + legacy
                    + "。其中可能留有明文凭据，建议手动检查并删除。";
        }
        if (!originalText.equals(legacyText)) {
            return "账号已迁移为加密存储，但旧目录中还留有一份内容不同的旧账号文件，未自动删除：" + legacy
                    + "。该文件可能包含旧的明文凭据，请确认后自行处理。";
        }
        try {
            Files.deleteIfExists(legacy);
            if (Files.exists(legacy)) {
                return legacyCopyRemainWarning(legacy);
            }
        } catch (IOException | RuntimeException e) {
            return legacyCopyRemainWarning(legacy);
        }
        return null;
    }

    private static String legacyCopyRemainWarning(Path legacy) {
        return "账号已迁移为加密存储，但旧目录中的明文账号副本未能自动删除：" + legacy
                + "。建议手动删除该文件，避免明文凭据继续留在磁盘上。";
    }

    /**
     * 登出：删除账号文件。
     *
     * @throws AccountStoreException 主账号文件删除失败或删除后仍然存在；此时已保存的凭据可能还在
     */
    public static void clear() throws AccountStoreException {
        synchronized (LOCK) {
            AccountLocks.Lease lease;
            try {
                lease = AccountLocks.acquireState();
            } catch (IOException | RuntimeException e) {
                throw new AccountStoreException(AccountStoreException.Reason.CLEAR_FAILED,
                        "删除账号文件失败（可能被占用或只读），已保存的登录凭据仍在，请重试或检查文件权限", e);
            }
            try (lease) {
                Path p;
                try {
                    p = storePath();
                } catch (RuntimeException e) {
                    throw new AccountStoreException(AccountStoreException.Reason.CLEAR_FAILED,
                            "删除账号文件失败（可能被占用或只读），已保存的登录凭据仍在，请重试或检查文件权限", e);
                }
                try {
                    Files.deleteIfExists(p);
                } catch (IOException | RuntimeException e) {
                    throw new AccountStoreException(AccountStoreException.Reason.CLEAR_FAILED,
                            "删除账号文件失败（可能被占用或只读），已保存的登录凭据仍在，请重试或检查文件权限", e);
                }
                boolean stillExists;
                try {
                    stillExists = Files.exists(p);
                } catch (RuntimeException e) {
                    throw new AccountStoreException(AccountStoreException.Reason.CLEAR_FAILED,
                            "删除账号文件失败（可能被占用或只读），已保存的登录凭据仍在，请重试或检查文件权限", e);
                }
                if (stillExists) {
                    throw new AccountStoreException(AccountStoreException.Reason.CLEAR_FAILED,
                            "删除账号文件失败（可能被占用或只读），已保存的登录凭据仍在，请重试或检查文件权限");
                }
                // 主文件已经删除，顺带清理 AtomicFile 写入时可能残留的临时文件：account.json<数字>.tmp。
                // 只删符合该命名的文件，避免误删同目录下的其它文件；清理失败不影响登出结果。
                Path dir = p.getParent();
                if (dir != null) {
                    try (DirectoryStream<Path> leftovers = Files.newDirectoryStream(dir, "account.json*.tmp")) {
                        for (Path leftover : leftovers) {
                            try {
                                Path fileName = leftover.getFileName();
                                if (fileName != null && fileName.toString().matches("account\\.json[0-9]+\\.tmp")) {
                                    Files.deleteIfExists(leftover);
                                }
                            } catch (IOException | RuntimeException ignored) {
                                // 单个临时文件清不掉不影响登出结果
                            }
                        }
                    } catch (IOException | RuntimeException ignored) {
                        // 目录无法遍历也不影响登出结果
                    }
                }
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
                isMicrosoft(stored.type()) ? "msa" : "legacy",
                stored.xuid() == null ? "0" : stored.xuid());
    }

    // ===== 内部工具 =====

    private static AccountCipher currentCipher() {
        return cipher;
    }

    /** 读取 v2 文件里的修订字段：缺失或 null 兼容为老文件（返回 null，由调用方退回文件指纹）。 */
    private static String readRevision(JsonObject obj) throws BadFormat {
        JsonElement el = obj.get("revision");
        if (el == null || el.isJsonNull()) {
            return null;
        }
        if (!isString(el)) {
            throw new BadFormat(LoadStatus.CORRUPT, "账号文件的 revision 字段格式错误（应为非空字符串），请重新登录");
        }
        String value = el.getAsString();
        if (value.isBlank()) {
            throw new BadFormat(LoadStatus.CORRUPT, "账号文件的 revision 字段为空，请重新登录");
        }
        return value;
    }

    /** 原始文件字节的 SHA-256 十六进制指纹，只在老文件没有 revision / 需要识别读不了的文件状态时使用。 */
    private static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            // 所有 Java 运行时都自带 SHA-256，正常不会走到这里
            throw new IllegalStateException("当前 Java 运行时不支持 SHA-256", e);
        }
    }

    /** 账号文件存在但读不了时使用的不可匹配修订值：每次调用都不同，任何旧提交都无法通过比较。 */
    private static String unreadableRevision() {
        return "unreadable:" + UUID.randomUUID();
    }

    private static JsonObject parseObject(String text) {
        try {
            JsonElement el = JsonParser.parseString(text);
            return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean isString(JsonElement el) {
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString();
    }

    /** 严格校验 v2 的 version：必须是整数；高于当前版本或其它整数值都不支持。 */
    private static void validateVersion(JsonObject obj) throws BadFormat {
        JsonElement el = obj.get("version");
        if (el == null) {
            throw new BadFormat(LoadStatus.CORRUPT, "账号文件缺少存储版本信息（缺少 version），请重新登录");
        }
        if (el.isJsonNull() || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            throw new BadFormat(LoadStatus.CORRUPT, "账号文件的 version 字段格式错误（应为整数），请重新登录");
        }
        BigInteger version;
        try {
            version = el.getAsBigDecimal().toBigIntegerExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw new BadFormat(LoadStatus.CORRUPT, "账号文件的 version 字段格式错误（应为整数），请重新登录");
        }
        int cmp = version.compareTo(BigInteger.valueOf(FORMAT_VERSION));
        if (cmp > 0) {
            throw new BadFormat(LoadStatus.UNSUPPORTED_FORMAT,
                    "账号文件由更新版本的启动器保存（存储版本高于当前版本），请升级启动器或重新登录");
        }
        if (cmp != 0) {
            throw new BadFormat(LoadStatus.UNSUPPORTED_FORMAT,
                    "不支持的账号文件存储版本（version 不是当前版本），请重新登录");
        }
    }

    /** 必填的非空文本字段；缺失、类型不对或空白都按损坏处理。 */
    private static String requiredText(JsonObject obj, String key) throws BadFormat {
        JsonElement el = obj.get(key);
        if (el == null) {
            throw new BadFormat(LoadStatus.CORRUPT, "账号文件内容不完整（缺少 " + key + "），请重新登录");
        }
        if (!isString(el)) {
            throw new BadFormat(LoadStatus.CORRUPT, "账号文件的 " + key + " 字段格式错误（应为字符串），请重新登录");
        }
        String value = el.getAsString();
        if (value.isBlank()) {
            throw new BadFormat(LoadStatus.CORRUPT, "账号文件内容不完整（" + key + " 为空），请重新登录");
        }
        return value;
    }

    /** 可选文本字段：只有键缺失时才视为未提供；键存在则必须是字符串。 */
    private static String optionalText(JsonObject obj, String key) throws BadFormat {
        JsonElement el = obj.get(key);
        if (el == null) {
            return null;
        }
        if (!isString(el)) {
            throw new BadFormat(LoadStatus.CORRUPT, "账号文件的 " + key + " 字段格式错误（应为字符串），请重新登录");
        }
        return el.getAsString();
    }

    /**
     * 读取 acquiredAtMillis：必须是非负整数。
     * 加密格式必填；旧明文格式缺失时按 0 兼容，兼容旧版本没有记录时间的文件。
     */
    private static long readAcquiredAtMillis(JsonObject obj, boolean required) throws BadFormat {
        JsonElement el = obj.get("acquiredAtMillis");
        if (el == null) {
            if (required) {
                throw new BadFormat(LoadStatus.CORRUPT, "账号文件内容不完整（缺少 acquiredAtMillis），请重新登录");
            }
            return 0L;
        }
        if (el.isJsonNull() || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            throw new BadFormat(LoadStatus.CORRUPT, "账号文件的 acquiredAtMillis 字段格式错误（应为非负整数），请重新登录");
        }
        BigInteger value;
        try {
            value = el.getAsBigDecimal().toBigIntegerExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw new BadFormat(LoadStatus.CORRUPT, "账号文件的 acquiredAtMillis 字段格式错误（应为非负整数），请重新登录");
        }
        if (value.signum() < 0 || value.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0) {
            throw new BadFormat(LoadStatus.CORRUPT, "账号文件的 acquiredAtMillis 字段格式错误（应为非负整数），请重新登录");
        }
        return value.longValueExact();
    }

    /** 旧明文里的令牌字段：缺失或 null 视为没有；存在则必须是字符串，空白视为没有。 */
    private static String readLegacyToken(JsonObject obj, String key) throws BadFormat {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return null;
        }
        if (!isString(el)) {
            throw new BadFormat(LoadStatus.CORRUPT, "账号文件的 " + key + " 字段格式错误（应为字符串），请重新登录");
        }
        return blankToNull(el.getAsString());
    }

    /** 用流式 Reader 解析解密后的令牌 JSON，并逐字段校验类型，避免 Gson 把数字宽松转成字符串。 */
    private static TokenPair parseTokenPair(byte[] plainBytes) throws BadFormat {
        if (plainBytes == null || plainBytes.length == 0) {
            throw new BadFormat(LoadStatus.DECRYPT_FAILED, "解密后的账号凭据为空，请重新登录");
        }
        JsonElement parsed;
        try (Reader reader = new InputStreamReader(new ByteArrayInputStream(plainBytes), StandardCharsets.UTF_8)) {
            parsed = GSON.fromJson(reader, JsonElement.class);
        } catch (IOException | RuntimeException e) {
            throw new BadFormat(LoadStatus.DECRYPT_FAILED, "解密后的账号凭据格式异常，请重新登录");
        }
        if (parsed == null || !parsed.isJsonObject()) {
            throw new BadFormat(LoadStatus.DECRYPT_FAILED, "解密后的账号凭据格式异常，请重新登录");
        }
        JsonObject o = parsed.getAsJsonObject();
        String accessToken = readTokenField(o, "accessToken");
        String refreshToken = readTokenField(o, "refreshToken");
        return new TokenPair(accessToken, refreshToken);
    }

    private static String readTokenField(JsonObject obj, String key) throws BadFormat {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return null;
        }
        if (!isString(el)) {
            throw new BadFormat(LoadStatus.DECRYPT_FAILED,
                    "解密后的账号凭据格式异常（令牌字段类型错误），请重新登录");
        }
        return blankToNull(el.getAsString());
    }

    private static boolean isMicrosoft(String type) {
        return TYPE_MICROSOFT.equalsIgnoreCase(type);
    }

    private static String normalizeType(String type) {
        return isBlank(type) ? TYPE_MICROSOFT : type;
    }

    private static String blankToNull(String s) {
        return isBlank(s) ? null : s;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String safeLabel(String s) {
        String clean = s == null ? "" : s.replace('\r', ' ').replace('\n', ' ').strip();
        return clean.length() > 40 ? clean.substring(0, 40) + "..." : clean;
    }

    /** 可整体清零的字节缓冲，用来承接令牌 JSON。 */
    private static final class ZeroableByteArrayOutputStream extends ByteArrayOutputStream {

        ZeroableByteArrayOutputStream() {
            super(64);
        }

        void wipe() {
            Arrays.fill(buf, (byte) 0);
            count = 0;
        }
    }
}
