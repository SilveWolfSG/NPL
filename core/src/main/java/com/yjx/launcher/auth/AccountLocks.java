package com.yjx.launcher.auth;

import com.yjx.launcher.AppPaths;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * 账号的跨进程文件锁：GUI、CLI、脚本入口可能各自启动一个 JVM，共用一个账号目录，
 * 只在各自进程里的 synchronized / 代次计数管不到别的进程，所以用独立的锁文件在进程之间串行。
 *
 * <p>两把锁分开：</p>
 * <ul>
 *   <li><b>状态锁</b> {@code account.lock}：只保护很短的读盘 / 写盘 / 删除 / 迁移 / 一次性导入，任何进程
 *       读或改账号文件前先拿它，拿到后重新读盘，因此不会看到写了一半的状态。锁文件本身
 *       不会被替换或删除，不能在 {@code account.json} 上加锁——那个文件是原子改名替换的，
 *       每次替换都是新的文件。</li>
 *   <li><b>刷新锁</b> {@code account-refresh.lock}：只有需要向微软续期时才拿，并且会跨网络请求
 *       一直持有，保证两个进程不会同时用同一个会轮换的 refresh_token 去续期。登出、登录提交
 *       不拿刷新锁，只拿状态锁，所以续期进行期间别的进程仍然可以退出或换号。</li>
 * </ul>
 *
 * <p>拿锁顺序固定为：刷新锁 → 状态锁；持有状态锁时不会再去等刷新锁。锁由操作系统维护，
 * 进程崩溃时自动释放，不需要清理残留的锁文件。</p>
 */
public final class AccountLocks {

    /** 状态锁：保护账号文件短暂的读 / 写 / 删除 / 迁移。 */
    private static final String STATE_LOCK_FILE = "account.lock";
    /** 刷新锁：跨网络续期期间持有，避免两个进程同时刷新同一份轮换凭据。 */
    private static final String REFRESH_LOCK_FILE = "account-refresh.lock";

    private AccountLocks() {
    }

    /** 获取状态锁；调用方应只在读盘 / 提交 / 删除等短操作期间持有。 */
    public static Lease acquireState() throws IOException {
        return acquire(STATE_LOCK_FILE);
    }

    /** 获取刷新锁；调用方在整个续期网络流程期间持有，结束后立即释放。 */
    public static Lease acquireRefresh() throws IOException {
        return acquire(REFRESH_LOCK_FILE);
    }

    private static Lease acquire(String fileName) throws IOException {
        // 锁文件定位只用不触发旧目录复制的方式保证目录存在；普通配置迁移由 AppPaths.configDir() 负责
        Path lockFile = AppPaths.stateDirForLocks().resolve(fileName);
        FileChannel channel = null;
        try {
            Path parent = lockFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            FileLock lock = channel.lock();
            return new Lease(channel, lock);
        } catch (IOException | RuntimeException e) {
            if (channel != null) {
                try {
                    channel.close();
                } catch (IOException ignored) {
                    // 关闭失败不掩盖获取锁失败的原始异常
                }
            }
            throw e;
        }
    }

    /** 已获取的文件锁；close() 释放锁并关闭通道，重复 close 不会抛异常。 */
    public static final class Lease implements AutoCloseable {

        private final FileChannel channel;
        private final FileLock lock;
        private boolean closed;

        private Lease(FileChannel channel, FileLock lock) {
            this.channel = channel;
            this.lock = lock;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            try {
                if (lock.isValid()) {
                    lock.release();
                }
            } catch (IOException ignored) {
                // 释放失败时关闭通道也会让系统回收锁
            }
            try {
                channel.close();
            } catch (IOException ignored) {
                // 关闭失败不影响调用方
            }
        }
    }
}
