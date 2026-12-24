package com.yjx.launcher.auth;

/**
 * 单元测试用的可逆假加密：固定魔数 + 单字节异或，只用于验证存取流程，不具备任何安全性。
 * 同时记录收到的缓冲引用，方便断言调用结束后明文缓冲已被清零。
 */
final class FakeCipher implements AccountCipher {

    private static final byte KEY = 0x5A;
    private static final byte[] MAGIC = {'F', 'A', 'K', 'E'};

    int protectCalls;
    int unprotectCalls;

    AccountStoreException protectFailure;
    AccountStoreException unprotectFailure;

    /** 最近一次传给 protect 的字节数组引用（加密结束后应被清零）。 */
    byte[] lastProtectInputRef;
    /** 最近一次 protect 返回的密文。 */
    byte[] lastProtectOutput;
    /** 最近一次传给 unprotect 的密文引用（读取结束后应被清零）。 */
    byte[] lastUnprotectInputRef;
    /** 最近一次 unprotect 返回的明文引用（读取结束后应被清零）。 */
    byte[] lastUnprotectOutputRef;

    @Override
    public byte[] protect(byte[] plain) throws AccountStoreException {
        protectCalls++;
        lastProtectInputRef = plain;
        if (protectFailure != null) {
            throw protectFailure;
        }
        byte[] out = new byte[MAGIC.length + plain.length];
        System.arraycopy(MAGIC, 0, out, 0, MAGIC.length);
        for (int i = 0; i < plain.length; i++) {
            out[MAGIC.length + i] = (byte) (plain[i] ^ KEY);
        }
        lastProtectOutput = out;
        return out;
    }

    @Override
    public byte[] unprotect(byte[] blob) throws AccountStoreException {
        unprotectCalls++;
        lastUnprotectInputRef = blob;
        if (unprotectFailure != null) {
            throw unprotectFailure;
        }
        if (blob == null || blob.length < MAGIC.length) {
            throw new AccountStoreException(AccountStoreException.Reason.DECRYPT_FAILED, "假加密：密文损坏");
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (blob[i] != MAGIC[i]) {
                throw new AccountStoreException(AccountStoreException.Reason.DECRYPT_FAILED, "假加密：密文损坏");
            }
        }
        byte[] out = new byte[blob.length - MAGIC.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) (blob[MAGIC.length + i] ^ KEY);
        }
        lastUnprotectOutputRef = out;
        return out;
    }
}
