package com.yjx.launcher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/**
 * 启动器的本地数据目录。
 *
 * <p>正式名为 NullPointer Launcher，所以目录是 {@code ~/.nullpointer}。
 * 早期版本用的是 {@code ~/.ylauncher}，这里做一次性迁移：
 * 新目录首次创建、旧目录存在时，把旧目录里的非账号配置复制过去，
 * 用户的游戏目录、选中版本、背景参数等都保留。</p>
 *
 * <p>账号文件 {@code account.json}（连同它的原子写临时文件和账号状态文件）不参与这里的通用复制，
 * 由 {@link com.yjx.launcher.auth.AccountStore} 在跨进程状态锁内一次性判定是否导入。
 * 定位账号锁 / 账号状态时使用 {@link #stateDirForLocks()}，只创建目录并写下一次性待迁移标记，
 * 不会在这里复制任何配置，避免锁文件定位反过来触发目录迁移。</p>
 */
public final class AppPaths {

    private static final String NEW_DIR = ".nullpointer";
    private static final String LEGACY_DIR = ".ylauncher";
    /** 非账号配置还没从旧目录复制到新目录时存在的一次性标记。 */
    private static final String CONFIG_PENDING_MARKER = ".legacy-config-pending";
    /** 旧目录账号还没被账号存储判定过一次时存在的一次性标记。 */
    private static final String ACCOUNT_PENDING_MARKER = ".legacy-account-pending";

    private AppPaths() {
    }

    /** 配置根目录（自动创建；首次创建时复制旧目录里的非账号配置）。 */
    public static Path configDir() {
        Path home = Paths.get(System.getProperty("user.home"));
        Path dir = home.resolve(NEW_DIR);
        Path legacy = home.resolve(LEGACY_DIR);
        boolean legacyDir = Files.isDirectory(legacy);

        if (!Files.exists(dir)) {
            if (legacyDir) {
                createDirWithPendingMarkers(dir);
            } else {
                try {
                    Files.createDirectories(dir);
                } catch (IOException ignored) {
                    // 建不出来时调用方各自兜底
                }
            }
        }
        if (legacyDir && Files.isRegularFile(dir.resolve(CONFIG_PENDING_MARKER))) {
            migrate(legacy, dir);
            try {
                Files.deleteIfExists(dir.resolve(CONFIG_PENDING_MARKER));
            } catch (IOException | RuntimeException ignored) {
                // 标记删不掉时下次再补一次非账号配置复制，复制本身不会覆盖已有内容之外的账号数据
            }
        }
        try {
            Files.createDirectories(dir);
        } catch (IOException ignored) {
            // 建不出来时调用方各自兜底
        }
        return dir;
    }

    /**
     * 账号锁 / 账号状态使用的目录：只保证目录存在，不复制旧目录里的任何文件。
     *
     * <p>如果新目录是这里首次创建的且旧目录存在，会写入两条一次性待处理标记：
     * 普通非账号配置等下一次 {@link #configDir()} 再复制，旧账号等账号存储在状态锁内判定是否导入。
     * 已存在的 {@code ~/.nullpointer}（例如旧版本留下的）不会被补写标记。</p>
     */
    public static Path stateDirForLocks() {
        Path home = Paths.get(System.getProperty("user.home"));
        Path dir = home.resolve(NEW_DIR);
        Path legacy = home.resolve(LEGACY_DIR);
        if (!Files.exists(dir)) {
            if (Files.isDirectory(legacy)) {
                createDirWithPendingMarkers(dir);
            } else {
                try {
                    Files.createDirectories(dir);
                } catch (IOException ignored) {
                    // 建不出来时由调用方按加锁 / 读盘失败处理
                }
            }
        }
        try {
            Files.createDirectories(dir);
        } catch (IOException ignored) {
            // 建不出来时由调用方按加锁 / 读盘失败处理
        }
        return dir;
    }

    /** 旧目录（迁移后仍保留，不删，免得用户意外丢东西）。 */
    public static Path legacyDir() {
        return Paths.get(System.getProperty("user.home"), LEGACY_DIR);
    }

    /**
     * 旧目录账号是否还没被处理过（导入成功、用户退出或已有新账号都会消费这条标记）。
     * 只检查标记文件是否存在，不创建任何目录、不读取或改动旧账号。
     */
    public static boolean isLegacyAccountImportPending() {
        Path marker = Paths.get(System.getProperty("user.home"), NEW_DIR, ACCOUNT_PENDING_MARKER);
        return Files.isRegularFile(marker);
    }

    /**
     * 消费「旧账号待导入」标记，返回标记是否已不存在。只删除新目录里的标记文件，
     * 不会改动旧目录里的账号或配置。
     */
    public static boolean clearPendingLegacyAccountImport() {
        Path marker = Paths.get(System.getProperty("user.home"), NEW_DIR, ACCOUNT_PENDING_MARKER);
        try {
            Files.deleteIfExists(marker);
        } catch (IOException | RuntimeException ignored) {
            // 删除失败时由调用方的持久化状态继续阻止重复导入
        }
        try {
            return !Files.exists(marker);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * 首次创建新目录：先在暂存目录里放好两条待处理标记，再整体改名为目标目录，
     * 这样其它进程看到新目录时标记已经就绪，不会误判成旧版本遗留目录。
     * 目标已存在（被其它进程抢先创建）时只清理暂存目录，不碰已有目录。
     */
    private static void createDirWithPendingMarkers(Path dir) {
        Path staging = dir.resolveSibling(NEW_DIR + ".init-" + UUID.randomUUID());
        try {
            Files.createDirectory(staging);
            writeMarker(staging.resolve(CONFIG_PENDING_MARKER));
            writeMarker(staging.resolve(ACCOUNT_PENDING_MARKER));
            try {
                Files.move(staging, dir, StandardCopyOption.ATOMIC_MOVE);
                return;
            } catch (AtomicMoveNotSupportedException e) {
                cleanupStaging(staging);
            } catch (IOException | RuntimeException e) {
                cleanupStaging(staging);
                if (Files.exists(dir)) {
                    // 其它进程先创建了目录，按已存在目录处理
                    return;
                }
            }
        } catch (IOException | RuntimeException e) {
            cleanupStaging(staging);
        }
        // 退路：文件系统不支持目录原子改名时，逐个创建目录并写标记
        boolean created = false;
        try {
            Files.createDirectory(dir);
            created = true;
        } catch (IOException | RuntimeException ignored) {
            // 目录已存在或无法创建
        }
        if (created) {
            writeMarkerQuietly(dir.resolve(CONFIG_PENDING_MARKER));
            writeMarkerQuietly(dir.resolve(ACCOUNT_PENDING_MARKER));
        }
    }

    private static void writeMarker(Path marker) throws IOException {
        Files.writeString(marker, "", StandardCharsets.UTF_8);
    }

    private static void writeMarkerQuietly(Path marker) {
        try {
            writeMarker(marker);
        } catch (IOException | RuntimeException ignored) {
            // 标记写不成最多不自动复制 / 不自动导入，不能影响目录本身的使用
        }
    }

    private static void cleanupStaging(Path staging) {
        try {
            Files.deleteIfExists(staging.resolve(CONFIG_PENDING_MARKER));
            Files.deleteIfExists(staging.resolve(ACCOUNT_PENDING_MARKER));
            Files.deleteIfExists(staging);
        } catch (IOException | RuntimeException ignored) {
            // 暂存目录清理失败不影响主流程
        }
    }

    private static void migrate(Path from, Path to) {
        try {
            Files.createDirectories(to);
            Files.walk(from).forEach(src -> {
                try {
                    Path rel = from.relativize(src);
                    if (rel.getNameCount() == 0) {
                        Files.createDirectories(to);
                        return;
                    }
                    if (isAccountOwnedPath(rel)) {
                        // 账号文件及其临时文件 / 状态文件由账号存储在状态锁内处理，不在这里复制
                        return;
                    }
                    Path dst = to.resolve(rel.toString());
                    if (Files.isDirectory(src)) {
                        Files.createDirectories(dst);
                    } else if (Files.isRegularFile(src)) {
                        Files.createDirectories(dst.getParent());
                        Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (IOException | RuntimeException ignored) {
                    // 单个文件失败不阻断整体迁移
                }
            });
        } catch (IOException | RuntimeException ignored) {
            // 迁移失败就让新目录以空配置启动
        }
    }

    /** 旧目录根部属于账号存储的文件：账号文件 / 状态文件以及 AtomicFile 可能留下的临时文件。 */
    private static boolean isAccountOwnedPath(Path relative) {
        if (relative.getNameCount() != 1) {
            return false;
        }
        Path name = relative.getFileName();
        if (name == null) {
            return false;
        }
        // Windows 文件系统通常不区分大小写，统一转为小写后比较，避免 Account.json / ACCOUNT.STATE.JSON 等漏拦
        String text = name.toString().toLowerCase(java.util.Locale.ROOT);
        if ("account.json".equals(text) || "account.state.json".equals(text)) {
            return true;
        }
        return text.matches("account\\.json[0-9]+\\.tmp")
                || text.matches("account\\.state\\.json[0-9]+\\.tmp");
    }
}
