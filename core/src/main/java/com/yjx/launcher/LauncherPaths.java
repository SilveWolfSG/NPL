package com.yjx.launcher;

import java.nio.file.Path;

/**
 * 启动器目录布局。MVP 阶段直接使用官方 .minecraft 结构，
 * 便于和 PCL 现有实例 / 官方启动器共存。
 */
public final class LauncherPaths {

    private final Path root;

    public LauncherPaths(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    public Path root() {
        return root;
    }

    public Path versions() {
        return root.resolve("versions");
    }

    public Path versionDir(String versionId) {
        return versions().resolve(versionId);
    }

    public Path versionJson(String versionId) {
        return versionDir(versionId).resolve(versionId + ".json");
    }

    public Path versionJar(String versionId) {
        return versionDir(versionId).resolve(versionId + ".jar");
    }

    public Path libraries() {
        return root.resolve("libraries");
    }

    public Path assets() {
        return root.resolve("assets");
    }

    public Path assetIndexes() {
        return assets().resolve("indexes");
    }

    public Path assetObjects() {
        return assets().resolve("objects");
    }

    public Path assetObject(String hash) {
        return assetObjects().resolve(hash.substring(0, 2)).resolve(hash);
    }

    public Path natives(String versionId) {
        return versionDir(versionId).resolve(versionId + "-natives");
    }

    /** 位于 libraries 下的相对路径，如 com/google/code/gson/... */
    public Path library(String relPath) {
        return libraries().resolve(relPath);
    }

    @Override
    public String toString() {
        return "LauncherPaths{" + root + '}';
    }
}
