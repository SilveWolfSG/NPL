package com.yjx.launcher.loader;

/**
 * 某个 MC 版本下可选的加载器版本。
 *
 * @param version     加载器版本号，如 0.15.11 / 47.3.0
 * @param mcVersion   对应的 MC 版本
 * @param stable      是否为稳定版
 * @param recommended 是否为该 MC 版本推荐的默认选项
 */
public record LoaderVersion(String version,
                            String mcVersion,
                            boolean stable,
                            boolean recommended) {

    /** 本地版本目录名，如 1.20.1-fabric-0.15.11 */
    public String installId(LoaderType type) {
        return mcVersion + "-" + type.idPrefix() + "-" + version;
    }
}
