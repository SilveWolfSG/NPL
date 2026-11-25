package com.yjx.launcher.skin;

import java.nio.file.Path;

/**
 * 皮肤操作（导入 / 生成资源包 / 写 CustomSkinLoader 配置）的统一结果。
 *
 * <p>UI 只负责把 {@link #message()} 原样显示出来，所以这里的文案是给用户看的中文短句，
 * 成功和失败都要能一眼说清「做了什么 / 卡在哪」。</p>
 *
 * @param ok       是否成功
 * @param message  中文提示（成功/失败都有话）
 * @param artifact 产物路径：资源包 zip、写进 CustomSkinLoader 的 png、导入后的皮肤文件；
 *                 纯校验失败时为 null
 */
public record SkinResult(boolean ok, String message, Path artifact) {

    public static SkinResult success(String message, Path artifact) {
        return new SkinResult(true, message, artifact);
    }

    public static SkinResult failure(String message) {
        return new SkinResult(false, message, null);
    }

    public static SkinResult failure(String message, Path artifact) {
        return new SkinResult(false, message, artifact);
    }
}
