package com.yjx.launcher.auth;

/**
 * 账号凭据保存 / 加载失败。
 *
 * <p>以前 {@code AccountStore.save} 是 void 且把异常整个吞掉，界面永远显示「已保存」；
 * 现在改成受检异常，调用方（登录流程 / 启动流程 / 披风接口）必须把原因显示给用户，
 * 禁止静默回退成明文存储。</p>
 */
public final class AccountStoreException extends Exception {

    private static final long serialVersionUID = 1L;

    /** 失败环节，调用方按需分支提示；message 本身已是可直接展示的中文原因。 */
    public enum Reason {
        /** 当前平台 / 运行环境没有可用的系统安全存储（非 Windows、DPAPI 不可用等）。 */
        SECURE_STORAGE_UNAVAILABLE,
        /** 加密失败（没有写入任何明文）。 */
        ENCRYPT_FAILED,
        /** 解密失败（换了 Windows 用户 / 电脑，文件被改动等）。 */
        DECRYPT_FAILED,
        /** 原子写账号文件失败。 */
        WRITE_FAILED,
        /** 读账号文件失败。 */
        READ_FAILED,
        /** 账号文件里的保护格式不是当前版本认识的。 */
        UNSUPPORTED_FORMAT,
        /** 要保存的账号数据不完整或不合法（例如缺少名称、UUID 或微软账号没有任何令牌）。 */
        INVALID_ACCOUNT,
        /** 登出时删除账号文件失败（文件被占用、只读等），已保存的凭据可能仍在。 */
        CLEAR_FAILED
    }

    private final Reason reason;

    public AccountStoreException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public AccountStoreException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
