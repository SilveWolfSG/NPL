package com.yjx.launcher.auth;

import com.sun.jna.platform.win32.Crypt32Util;
import com.sun.jna.platform.win32.WinCrypt;

import java.util.Locale;

/**
 * 系统安全存储封装：Windows DPAPI（{@code CryptProtectData} / {@code CryptUnprotectData}）。
 *
 * <p>DPAPI 由系统按「当前 Windows 用户」派生密钥并托管，源码 / 可执行文件里不保存任何密钥，
 * 也不使用 entropy（无需自己造密钥）。加密时带 {@link WinCrypt#CRYPTPROTECT_UI_FORBIDDEN}，
 * 不会弹任何系统窗口；不使用 {@code CRYPTPROTECT_LOCAL_MACHINE}，密文只对当前用户可解。</p>
 *
 * <p>只在 Windows 上可用；其它系统或 DPAPI 调用失败时抛 {@link AccountStoreException}，
 * 由调用方明确提示用户，<b>不会</b>退回到明文。</p>
 */
final class SecureStorage implements AccountCipher {

    /** 正式使用的系统安全存储（Windows DPAPI）。 */
    static final SecureStorage DPAPI = new SecureStorage();

    private SecureStorage() {
    }

    /** 当前系统是否为 Windows（DPAPI 只存在于 Windows）。 */
    static boolean isWindows() {
        String os = System.getProperty("os.name", "");
        return os.toLowerCase(Locale.ROOT).contains("win");
    }

    /** 用 DPAPI 加密（按当前用户）。失败抛受检异常，绝不返回明文。 */
    @Override
    public byte[] protect(byte[] plain) throws AccountStoreException {
        if (plain == null || plain.length == 0) {
            throw new AccountStoreException(AccountStoreException.Reason.ENCRYPT_FAILED,
                    "账号凭据加密失败：没有可加密的内容（不会以明文保存）");
        }
        if (!isWindows()) {
            throw new AccountStoreException(AccountStoreException.Reason.SECURE_STORAGE_UNAVAILABLE,
                    "安全存储不可用：仅 Windows 支持 DPAPI 加密，账号凭据未保存（不会以明文保存）");
        }
        try {
            // 第二个参数是 flags：UI_FORBIDDEN，宁可失败也不弹系统对话框
            byte[] out = Crypt32Util.cryptProtectData(plain, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN);
            if (out == null || out.length == 0) {
                throw new AccountStoreException(AccountStoreException.Reason.ENCRYPT_FAILED,
                        "账号凭据加密失败：Windows DPAPI 返回空结果（不会以明文保存）");
            }
            return out;
        } catch (AccountStoreException e) {
            throw e;
        } catch (RuntimeException | LinkageError e) {
            // Win32Exception / JNA 加载失败：都不回退明文，只报告失败
            throw new AccountStoreException(AccountStoreException.Reason.ENCRYPT_FAILED,
                    "账号凭据加密失败：Windows DPAPI 不可用或调用失败（不会以明文保存）", e);
        }
    }

    /** 用 DPAPI 解密。失败抛受检异常并带可读原因。 */
    @Override
    public byte[] unprotect(byte[] blob) throws AccountStoreException {
        if (blob == null || blob.length == 0) {
            throw new AccountStoreException(AccountStoreException.Reason.DECRYPT_FAILED,
                    "解密账号凭据失败：密文为空，请重新登录");
        }
        if (!isWindows()) {
            throw new AccountStoreException(AccountStoreException.Reason.SECURE_STORAGE_UNAVAILABLE,
                    "安全存储不可用：当前系统不是 Windows，无法解密已保存的账号凭据，请重新登录");
        }
        try {
            byte[] out = Crypt32Util.cryptUnprotectData(blob, WinCrypt.CRYPTPROTECT_UI_FORBIDDEN);
            if (out == null) {
                throw new AccountStoreException(AccountStoreException.Reason.DECRYPT_FAILED,
                        "解密账号凭据失败：Windows DPAPI 返回空结果，请重新登录");
            }
            return out;
        } catch (AccountStoreException e) {
            throw e;
        } catch (RuntimeException | LinkageError e) {
            // 换用户 / 换电脑 / 文件被改动时 DPAPI 会直接失败，这里给出明确原因
            throw new AccountStoreException(AccountStoreException.Reason.DECRYPT_FAILED,
                    "无法解密已保存的账号凭据（Windows DPAPI）：可能换了 Windows 用户或电脑，或账号文件被改动，请重新登录", e);
        }
    }
}
