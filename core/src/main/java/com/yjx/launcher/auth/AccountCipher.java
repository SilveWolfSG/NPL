package com.yjx.launcher.auth;

/**
 * 账号令牌加解密接口（包内使用）。
 *
 * <p>正式实现只有 {@link SecureStorage}（Windows DPAPI，按当前用户保护）。
 * 测试可以通过 {@link AccountStore#useCipherForTests(AccountCipher)} 换入可逆的假实现，
 * 以便在不依赖 Windows 的情况下验证存取、校验与迁移逻辑。</p>
 */
interface AccountCipher {

    /** 加密明文令牌字节。失败时抛 {@link AccountStoreException}，不得返回明文。 */
    byte[] protect(byte[] plain) throws AccountStoreException;

    /** 解密令牌密文。失败时抛 {@link AccountStoreException}。 */
    byte[] unprotect(byte[] blob) throws AccountStoreException;
}
