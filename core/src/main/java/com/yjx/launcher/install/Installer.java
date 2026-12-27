package com.yjx.launcher.install;

import com.google.gson.JsonParseException;
import com.yjx.launcher.LauncherPaths;
import com.yjx.launcher.dep.LibraryResolver;
import com.yjx.launcher.env.FeatureSet;
import com.yjx.launcher.env.SystemEnvironment;
import com.yjx.launcher.loader.VersionMerger;
import com.yjx.launcher.model.AssetIndex;
import com.yjx.launcher.model.VersionJson;
import com.yjx.launcher.model.VersionManifest;
import com.yjx.launcher.net.Downloader;
import com.yjx.launcher.net.DownloadSource;
import com.yjx.launcher.net.Http;
import com.yjx.launcher.net.MojangSource;
import com.yjx.launcher.net.UrlRedactor;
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

    /** 用户取消标志：阶段之间检查，下载阶段由 {@link Downloader#cancel()} 尽快停下。 */
    private volatile boolean cancelled;
    /** 当前在用的下载器（cancel() 时通知它）。 */
    private volatile Downloader activeDownloader;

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

    /** 取消安装：关闭在途下载器，后续阶段会抛 {@link InterruptedException}。 */
    public void cancel() {
        cancelled = true;
        Downloader dl = activeDownloader;
        if (dl != null) {
            dl.cancel();
        }
    }

    private void checkCancelled() throws InterruptedException {
        if (cancelled) {
            throw new InterruptedException("安装已取消");
        }
    }

    /** 创建下载器并登记，保证 {@link #cancel()} 能通知到它。 */
    private Downloader newDownloader() {
        // 注意：这里必须是 new Downloader(http, 16)，不能写成 newDownloader()（会无限递归）
        Downloader dl = new Downloader(http, 16);
        activeDownloader = dl;
        if (cancelled) {
            // 覆盖 cancel() 与「创建下载器」并发时的竞态：cancel() 可能先置位，
            // 但当时 activeDownloader 还是 null，没通知到这个刚创建的下载器
            dl.cancel();
        }
        return dl;
    }

    private Downloader newDownloader(int threads) {
        Downloader dl = new Downloader(http, threads);
        activeDownloader = dl;
        if (cancelled) {
            dl.cancel();
        }
        return dl;
    }

    /**
     * 原版文件下载任务：URL 按 {@link DownloadSource} 重写（自动模式 = 镜像优先），
     * 镜像三次重试都失败后由 {@link Downloader} 换官方 URL 再下。
     * sha1 / size 用版本 JSON 里的原值，镜像内容一致，校验逻辑不变。
     */
    private static Downloader.Task mojangTask(String label, String officialUrl, Path target,
                                             String sha1, long size) {
        return new Downloader.Task(label,
                DownloadSource.rewriteForMojang(officialUrl),
                target, sha1, size,
                DownloadSource.fallbackForMojang(officialUrl));
    }

    /** 从官方清单安装原版版本。 */
    public Installed install(String versionId, Listener listener) throws Exception {
        Listener cb = listener == null ? NOOP : listener;
        checkCancelled();

        cb.onStage("manifest", "拉取版本清单");
        VersionManifest manifest = source.fetchManifest();
        // 网络请求期间没法中断，但返回后要立刻检查：取消后不要再往下走
        checkCancelled();
        // 空响应时 gson 返回 null：不判空的话下一行 manifest.find 直接 NPE
        if (manifest == null) {
            throw new IOException("版本清单解析失败（空响应）: " + MojangSource.MANIFEST_URL);
        }
        VersionManifest.Entry entry = manifest.find(versionId);
        if (entry == null) {
            throw new IOException("版本清单里找不到: " + versionId);
        }

        cb.onStage("version", "获取版本 JSON: " + entry.id);
        VersionJson json = source.fetchVersion(entry);
        checkCancelled();
        // 必须判空：否则 gson().toJson(null) 会把字符串 "null" 写进版本 JSON 落盘，
        // 后续 json.downloads / json.libraries 访问才会 NPE，排查时看到的是一个内容为 null 的文件
        if (json == null) {
            throw new IOException("版本 JSON 解析失败（空响应）: " + entry.id + " @ " + UrlRedactor.redact(entry.url));
        }

        // 版本 JSON 的落盘推迟到 doInstall 全部下载成功之后（见 doInstall 尾部）：
        // 先写 JSON 再下载的话，下载失败/取消会留下「目录里有 JSON 但文件不全」的版本，
        // isInstalled 仍为 true，界面显示「已安装」。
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
        // 旧版落盘的已合并加载器/整合包 JSON 没有 clientVersion：按 client jar 的 SHA1
        // 找回真正的原版归属并原子回填（找不到/写回失败不阻断安装）
        VersionMerger.backfillClientVersion(paths, versionId, json);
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
            // 合并后的完整 JSON 在 doInstall 尾部（下载全部成功之后）才落盘，
            // 这样失败时本地留下的仍是未合并的原始 profile，启动时可再就地合并
            // client jar 跟着「真正的原版版本」走：合并后的 clientVersion 是存放 client jar
            // 的版本 id（VersionMerger 在父版本没有 clientVersion 时会回退成父版本 id）。
            // 整合包的父版本若是加载器版本，以前这里直接用 parentId 会把 client jar
            // 再往加载器目录里下一份；现在统一复用原版目录里的那份，也与
            // LauncherService 的 client jar 定位（按 clientVersion 找 jar）保持一致。
            String clientOwner = json.clientVersion;
            jarOwnerId = (clientOwner != null && !clientOwner.isBlank()) ? clientOwner : parentId;
        } else if (json.clientVersion != null && !json.clientVersion.isBlank()) {
            // 已经合并好的旧 JSON（installLocal 里 backfill 过）或外部导入的完整版本：
            // client jar 同样按 clientVersion 定位，不往本版本目录重复下一份
            jarOwnerId = json.clientVersion;
        }

        FeatureSet features = FeatureSet.defaults();
        LibraryResolver.Resolved resolved = LibraryResolver.resolve(json, paths, env, features);
        int downloaded = 0;

        cb.onStage("libraries", "依赖 " + resolved.downloads().size() + " 个文件");
        try (Downloader dl = newDownloader()) {
            downloaded += dl.downloadAll(resolved.downloads(), cb::onProgress);
        }

        // client jar：加载器版本复用父版本的 jar
        checkCancelled();
        Path clientJar = paths.versionJar(jarOwnerId);
        if (json.downloads != null && json.downloads.client != null) {
            cb.onStage("client", "下载客户端 jar");
            try (Downloader dl = newDownloader()) {
                downloaded += dl.downloadAll(
                        List.of(mojangTask("client.jar", json.downloads.client.url, clientJar,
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
            checkCancelled();
            cb.onStage("assets", "获取资源索引 " + json.assetIndex.id);
            Path indexFile = paths.assetIndexes().resolve(json.assetIndex.id + ".json");
            Files.createDirectories(indexFile.getParent());
            try (Downloader dl = newDownloader()) {
                dl.downloadAll(List.of(mojangTask("assetIndex", json.assetIndex.url, indexFile,
                        json.assetIndex.sha1, json.assetIndex.size)), cb::onProgress);
            }
            // 直接解析下载器刚写入并通过大小/SHA1 校验的本地索引文件，不再按 URL 二次联网：
            // 第二次请求既可能拿到坏响应，也可能返回和已校验文件不同的内容。
            AssetIndex index = parseLocalAssetIndex(indexFile, json.assetIndex);
            if (index.objects != null) {
                List<Downloader.Task> assetTasks = new ArrayList<>(index.objects.size());
                for (Map.Entry<String, AssetIndex.AssetObject> e : index.objects.entrySet()) {
                    AssetIndex.AssetObject obj = e.getValue();
                    if (obj.hash == null || obj.hash.length() < 2) {
                        continue;
                    }
                    Path target = paths.assetObject(obj.hash);
                    String officialUrl = MojangSource.ASSETS_BASE + obj.hash.substring(0, 2) + "/" + obj.hash;
                    assetTasks.add(mojangTask("asset " + e.getKey(), officialUrl, target, obj.hash, obj.size));
                }
                cb.onStage("assets", "资源文件 " + assetTasks.size() + " 个");
                // assets 是 3000+ 个小文件（每个几十 KB），并发数直接决定总耗时：
                // 16 线程时每轮 ~100ms，32 线程能把总时间再砍一半（PCL 级别）
                try (Downloader dl = newDownloader(32)) {
                    downloaded += dl.downloadAll(assetTasks, cb::onProgress);
                }
                assetCount = assetTasks.size();
            }
        }

        if (json.logging != null && json.logging.client != null && json.logging.client.file != null) {
            var file = json.logging.client.file;
            Path logConfig = paths.assets().resolve("log_configs").resolve(file.id);
            Files.createDirectories(logConfig.getParent());
            try (Downloader dl = newDownloader()) {
                dl.downloadAll(List.of(mojangTask("log4j", file.url, logConfig, file.sha1, file.size)),
                        cb::onProgress);
            }
        }

        List<Path> classpath = new ArrayList<>(resolved.classpath());
        classpath.add(clientJar);

        // 所有下载（libraries / client jar / natives / assets / log4j）都成功之后才落盘版本 JSON。
        // 先写 JSON 再下载的话，下载失败或被用户取消时版本目录里已经躺着完整 JSON，
        // isInstalled 判为 true，用户看到「装不完整但显示已安装」。
        // 这里顺带覆盖了加载器版本：写的是合并后的完整 JSON，后续安装/启动无需再合并。
        checkCancelled();
        Path versionJsonPath = paths.versionJson(versionId);
        Files.createDirectories(versionJsonPath.getParent());
        com.yjx.launcher.util.AtomicFile.writeString(versionJsonPath, source.gson().toJson(json));

        cb.onStage("done", "安装完成");
        return new Installed(versionId, json, clientJar, classpath, nativesDir, assetCount, downloaded);
    }

    /**
     * 解析已经落盘并通过校验的资源索引文件（UTF-8）。只读本地文件，不发网络请求。
     * 空文件、坏 JSON 都转成带索引 id 和脱敏地址的 IOException，不把 Gson 的运行时异常直接抛给调用方。
     */
    private AssetIndex parseLocalAssetIndex(Path indexFile, VersionJson.AssetIndexInfo info) throws IOException {
        String label = (info.id == null ? indexFile.getFileName().toString() : info.id)
                + " @ " + UrlRedactor.redact(info.url);
        String text;
        try {
            text = Files.readString(indexFile, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IOException("读取资源索引失败: " + label, e);
        }
        AssetIndex index;
        try {
            index = source.gson().fromJson(text, AssetIndex.class);
        } catch (JsonParseException e) {
            throw new IOException("资源索引解析失败（JSON 无效）: " + label, e);
        }
        if (index == null) {
            throw new IOException("资源索引解析失败（空响应）: " + label);
        }
        return index;
    }

    @Override
    public void close() {
    }
}
