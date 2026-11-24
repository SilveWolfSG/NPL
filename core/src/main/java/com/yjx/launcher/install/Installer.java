package com.yjx.launcher.install;

import com.yjx.launcher.LauncherPaths;
import com.yjx.launcher.dep.LibraryResolver;
import com.yjx.launcher.env.FeatureSet;
import com.yjx.launcher.env.SystemEnvironment;
import com.yjx.launcher.loader.VersionMerger;
import com.yjx.launcher.model.AssetIndex;
import com.yjx.launcher.model.VersionJson;
import com.yjx.launcher.model.VersionManifest;
import com.yjx.launcher.net.Downloader;
import com.yjx.launcher.net.Http;
import com.yjx.launcher.net.MojangSource;
import com.yjx.launcher.util.ZipExtractor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 安装一个版本：版本 JSON、client jar、libraries、assets、log4j 配置。
 * 支持 inheritsFrom：加载器版本会自动与本地父版本合并，client jar 复用父版本的。
 */
public final class Installer implements AutoCloseable {

    public interface Listener {
        void onStage(String stage, String detail);

        void onProgress(int done, int total, String current);
    }

    private static final Listener NOOP = new Listener() {
        @Override
        public void onStage(String stage, String detail) {
        }

        @Override
        public void onProgress(int done, int total, String current) {
        }
    };

    public record Installed(String versionId,
                            VersionJson version,
                            Path clientJar,
                            List<Path> classpath,
                            Path nativesDir,
                            int assetCount,
                            int downloadedFiles) {
    }

    private final LauncherPaths paths;
    private final Http http;
    private final MojangSource source;
    private final SystemEnvironment env;
    private final boolean downloadAssets;

    public Installer(LauncherPaths paths) {
        this(paths, SystemEnvironment.detect(), true);
    }

    public Installer(LauncherPaths paths, SystemEnvironment env, boolean downloadAssets) {
        this.paths = paths;
        this.env = env;
        this.downloadAssets = downloadAssets;
        this.http = new Http();
        this.source = new MojangSource(http);
    }

    /** 从官方清单安装原版版本。 */
    public Installed install(String versionId, Listener listener) throws Exception {
        Listener cb = listener == null ? NOOP : listener;

        cb.onStage("manifest", "拉取版本清单");
        VersionManifest manifest = source.fetchManifest();
        VersionManifest.Entry entry = manifest.find(versionId);
        if (entry == null) {
            throw new IOException("版本清单里找不到: " + versionId);
        }

        cb.onStage("version", "获取版本 JSON: " + entry.id);
        VersionJson json = source.fetchVersion(entry);

        Path versionJsonPath = paths.versionJson(versionId);
        Files.createDirectories(versionJsonPath.getParent());
        Files.writeString(versionJsonPath, source.gson().toJson(json), StandardCharsets.UTF_8);

        return doInstall(versionId, json, cb);
    }

    /** 从本地已有的版本 JSON 安装（加载器版本走这条路）。 */
    public Installed installLocal(String versionId, Listener listener) throws Exception {
        Listener cb = listener == null ? NOOP : listener;
        Path jsonPath = paths.versionJson(versionId);
        if (!Files.isRegularFile(jsonPath)) {
            throw new IOException("本地没有该版本的 JSON: " + jsonPath);
        }
        VersionJson json = source.gson().fromJson(Files.readString(jsonPath), VersionJson.class);
        if (json == null) {
            throw new IOException("版本 JSON 解析失败: " + jsonPath);
        }
        return doInstall(versionId, json, cb);
    }

    private Installed doInstall(String versionId, VersionJson original, Listener cb) throws Exception {
        VersionJson json = original;
        String jarOwnerId = versionId;

        // inheritsFrom：与本地父版本合并，client jar 复用父版本的
        if (json.inheritsFrom != null) {
            String parentId = json.inheritsFrom;
            Path parentJsonPath = paths.versionJson(parentId);
            if (!Files.isRegularFile(parentJsonPath)) {
                throw new IOException("父版本 " + parentId + " 尚未安装，请先安装原版 " + parentId);
            }
            VersionJson parent = source.gson().fromJson(Files.readString(parentJsonPath), VersionJson.class);
            if (parent == null) {
                throw new IOException("父版本 JSON 解析失败: " + parentJsonPath);
            }
            cb.onStage("merge", "合并 " + parentId + " 的依赖");
            json = VersionMerger.merge(json, parent);
            jarOwnerId = parentId;

            // 保存合并后的完整 JSON，后续安装/启动无需再合并
            Path mergedPath = paths.versionJson(versionId);
            Files.writeString(mergedPath, source.gson().toJson(json), StandardCharsets.UTF_8);
        }

        FeatureSet features = FeatureSet.defaults();
        LibraryResolver.Resolved resolved = LibraryResolver.resolve(json, paths, env, features);
        int downloaded = 0;

        cb.onStage("libraries", "依赖 " + resolved.downloads().size() + " 个文件");
        try (Downloader dl = new Downloader(http)) {
            downloaded += dl.downloadAll(resolved.downloads(), cb::onProgress);
        }

        // client jar：加载器版本复用父版本的 jar
        Path clientJar = paths.versionJar(jarOwnerId);
        if (json.downloads != null && json.downloads.client != null) {
            cb.onStage("client", "下载客户端 jar");
            try (Downloader dl = new Downloader(http)) {
                downloaded += dl.downloadAll(
                        List.of(new Downloader.Task("client.jar", json.downloads.client.url, clientJar,
                                json.downloads.client.sha1, json.downloads.client.size)),
                        cb::onProgress);
            }
        }

        Path nativesDir = paths.natives(versionId);
        if (!resolved.natives().isEmpty()) {
            cb.onStage("natives", "解压 natives");
            Files.createDirectories(nativesDir);
            for (LibraryResolver.NativeExtract ne : resolved.natives()) {
                if (Files.isRegularFile(ne.task().target())) {
                    ZipExtractor.extract(ne.task().target(), nativesDir, ne.excludePrefixes());
                }
            }
        }

        int assetCount = 0;
        if (downloadAssets && json.assetIndex != null) {
            cb.onStage("assets", "获取资源索引 " + json.assetIndex.id);
            Path indexFile = paths.assetIndexes().resolve(json.assetIndex.id + ".json");
            Files.createDirectories(indexFile.getParent());
            try (Downloader dl = new Downloader(http)) {
                dl.downloadAll(List.of(new Downloader.Task("assetIndex", json.assetIndex.url, indexFile,
                        json.assetIndex.sha1, json.assetIndex.size)), cb::onProgress);
            }
            AssetIndex index = source.fetchAssetIndex(json.assetIndex.url);
            if (index.objects != null) {
                List<Downloader.Task> assetTasks = new ArrayList<>(index.objects.size());
                for (Map.Entry<String, AssetIndex.AssetObject> e : index.objects.entrySet()) {
                    AssetIndex.AssetObject obj = e.getValue();
                    if (obj.hash == null || obj.hash.length() < 2) {
                        continue;
                    }
                    Path target = paths.assetObject(obj.hash);
                    String url = MojangSource.ASSETS_BASE + obj.hash.substring(0, 2) + "/" + obj.hash;
                    assetTasks.add(new Downloader.Task("asset " + e.getKey(), url, target, obj.hash, obj.size));
                }
                cb.onStage("assets", "资源文件 " + assetTasks.size() + " 个");
                try (Downloader dl = new Downloader(http, 16)) {
                    downloaded += dl.downloadAll(assetTasks, cb::onProgress);
                }
                assetCount = assetTasks.size();
            }
        }

        if (json.logging != null && json.logging.client != null && json.logging.client.file != null) {
            var file = json.logging.client.file;
            Path logConfig = paths.assets().resolve("log_configs").resolve(file.id);
            Files.createDirectories(logConfig.getParent());
            try (Downloader dl = new Downloader(http)) {
                dl.downloadAll(List.of(new Downloader.Task("log4j", file.url, logConfig, file.sha1, file.size)),
                        cb::onProgress);
            }
        }

        List<Path> classpath = new ArrayList<>(resolved.classpath());
        classpath.add(clientJar);

        cb.onStage("done", "安装完成");
        return new Installed(versionId, json, clientJar, classpath, nativesDir, assetCount, downloaded);
    }

    @Override
    public void close() {
    }
}
