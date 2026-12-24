package com.yjx.launcher.modpack;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.yjx.launcher.LauncherService;
import com.yjx.launcher.loader.LoaderType;
import com.yjx.launcher.net.DownloadSource;
import com.yjx.launcher.net.Downloader;
import com.yjx.launcher.net.Http;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 整合包安装：目前支持 Modrinth 的 <b>.mrpack</b>（zip 内 {@code modrinth.index.json} + {@code overrides/}）。
 *
 * <p>流程：</p>
 * <ol>
 *   <li>解析依赖（minecraft + fabric-loader / forge / neoforge）；</li>
 *   <li>用现有安装器装原版 / 加载器（加载器版本 id 作为父版本）；</li>
 *   <li>建整合包版本目录 {@code versions/<包名>/}，版本 JSON 用 {@code inheritsFrom} 指向父版本；</li>
 *   <li>按 {@code index.files} 下载（走 Mod 镜像 + 自动回退官方）；</li>
 *   <li>把 {@code overrides/} 解压进版本目录。</li>
 * </ol>
 */
public final class ModpackInstaller {

    private final LauncherService service;
    private final Gson gson = new Gson();

    /** 取消标志：UI 取消安装时置位，各阶段检查后抛 InterruptedException。 */
    private volatile boolean cancelled;
    /** 当前文件下载器（取消时通知它停）。 */
    private volatile Downloader activeDownloader;

    public ModpackInstaller(LauncherService service) {
        this.service = service;
    }

    /** 取消安装：停止当前下载，后续阶段检查到取消后抛 InterruptedException。 */
    public void cancel() {
        cancelled = true;
        Downloader downloader = activeDownloader;
        if (downloader != null) {
            downloader.cancel();
        }
    }

    private void checkCancelled() throws InterruptedException {
        if (cancelled) {
            throw new InterruptedException("整合包安装已取消");
        }
    }

    /** 安装 .mrpack，返回新版本 id。 */
    public String installMrpack(Path file, LauncherService.Listener listener) throws Exception {
        LauncherService.Listener cb = listener == null ? noop() : listener;
        try (ZipFile zip = new ZipFile(file.toFile())) {
            ZipEntry indexEntry = zip.getEntry("modrinth.index.json");
            if (indexEntry == null) {
                throw new IOException("不是有效的 .mrpack：缺少 modrinth.index.json");
            }
            JsonObject index;
            try (InputStream in = zip.getInputStream(indexEntry)) {
                index = JsonParser.parseString(
                        new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            }

            JsonObject dependencies = index.has("dependencies")
                    ? index.getAsJsonObject("dependencies") : new JsonObject();
            String mcVersion = str(dependencies, "minecraft");
            if (mcVersion == null || mcVersion.isBlank()) {
                throw new IOException("整合包没有声明 Minecraft 版本");
            }

            LoaderType loaderType = null;
            String loaderVersion = null;
            if (dependencies.has("fabric-loader")) {
                loaderType = LoaderType.FABRIC;
                loaderVersion = dependencies.get("fabric-loader").getAsString();
            } else if (dependencies.has("forge")) {
                loaderType = LoaderType.FORGE;
                loaderVersion = dependencies.get("forge").getAsString();
            } else if (dependencies.has("neoforge")) {
                loaderType = LoaderType.NEOFORGE;
                loaderVersion = dependencies.get("neoforge").getAsString();
            }

            String baseId;
            checkCancelled();
            if (loaderType == null) {
                if (!service.isInstalled(mcVersion)) {
                    service.install(mcVersion, cb);
                }
                baseId = mcVersion;
            } else {
                cb.onStage("loader", "安装 " + loaderType.displayName() + " " + loaderVersion);
                baseId = service.installLoader(loaderType, mcVersion, loaderVersion, cb);
            }
            checkCancelled();

            String packName = str(index, "name");
            if (packName == null || packName.isBlank()) {
                packName = stripExtension(file.getFileName().toString());
            }
            String packId = uniquePackId(sanitizeId(packName), baseId);
            Path packDir = service.paths().versionDir(packId);
            Files.createDirectories(packDir);

            // 下载整合包里的文件（mods/ 等），走 Mod 镜像 + 回退官方
            List<Downloader.Task> tasks = new ArrayList<>();
            if (index.has("files") && index.get("files").isJsonArray()) {
                for (JsonElement element : index.getAsJsonArray("files")) {
                    if (!element.isJsonObject()) {
                        continue;
                    }
                    JsonObject item = element.getAsJsonObject();
                    String path = str(item, "path");
                    if (path == null || path.isBlank() || !hasDownloads(item)) {
                        continue;
                    }
                    // env.client = unsupported 表示「服务器专用」，客户端安装时不该落地
                    if (clientUnsupported(item)) {
                        continue;
                    }
                    String url = item.getAsJsonArray("downloads").get(0).getAsString();
                    String sha1 = null;
                    if (item.has("hashes") && item.getAsJsonObject("hashes").has("sha1")) {
                        sha1 = item.getAsJsonObject("hashes").get("sha1").getAsString();
                    }
                    long size = item.has("fileSize") ? item.get("fileSize").getAsLong() : -1;
                    Path target = packDir.resolve(path).normalize();
                    // 防目录穿越：target 必须还在 packDir 里
                    if (!target.startsWith(packDir)) {
                        continue;
                    }
                    // 回退地址：镜像替换过就用官方地址，否则用 index 里声明的备用下载地址
                    String fallback = DownloadSource.fallbackForMod(url);
                    if (fallback == null || fallback.isBlank()) {
                        var downloads = item.getAsJsonArray("downloads");
                        if (downloads.size() > 1) {
                            fallback = downloads.get(1).getAsString();
                        }
                    }
                    tasks.add(new Downloader.Task(path,
                            DownloadSource.rewriteForMod(url),
                            target, sha1, size,
                            fallback));
                }
            }
            if (!tasks.isEmpty()) {
                cb.onStage("files", "下载 " + tasks.size() + " 个整合包文件");
                checkCancelled();
                // 整合包的 files 通常几十到几百个，16 线程让大包更快
                try (Downloader downloader = new Downloader(new Http(), 16)) {
                    activeDownloader = downloader;
                    if (cancelled) {
                        // 覆盖 cancel() 恰好落在 checkCancelled() 之后、下载器登记之前的竞态
                        downloader.cancel();
                    }
                    try {
                        downloader.downloadAll(tasks, cb::onProgress);
                    } finally {
                        activeDownloader = null;
                    }
                }
                checkCancelled();
            }

            // 解压 overrides/ 与 client-overrides/
            cb.onStage("overrides", "解压 overrides");
            checkCancelled();
            extractOverrides(zip, packDir);
            // 版本 JSON 必须最后落盘：先写的话，下载/解压失败会留下「已安装」的幽灵版本
            // （isInstalled 只看 JSON 在不在）
            writeVersionJson(packId, baseId);
            cb.onStage("done", "整合包安装完成：" + packId);
            return packId;
        }
    }

    /** 版本 JSON：只写 id / inheritsFrom / 类型，启动时由 launchInstalled 就地合并父版本。 */
    private void writeVersionJson(String packId, String baseId) throws IOException {
        JsonObject json = new JsonObject();
        json.addProperty("id", packId);
        json.addProperty("inheritsFrom", baseId);
        json.addProperty("type", "release");
        json.addProperty("time", Instant.now().toString());
        Path target = service.paths().versionJson(packId);
        com.yjx.launcher.util.AtomicFile.writeString(target, gson.toJson(json));
    }

    /**
     * 解压 zip 里 {@code overrides/} 与 {@code client-overrides/} 的内容到版本目录。
     *
     * <p>规格里 {@code overrides/} 客户端服务端都算，{@code client-overrides/} 只在客户端生效，
     * {@code server-overrides/} 客户端该忽略。以前只认 {@code overrides/}，只会写
     * {@code client-overrides/} 的整合包会静默丢掉全部配置。</p>
     */
    private void extractOverrides(ZipFile zip, Path packDir) throws IOException {
        copyTree(zip, packDir, "overrides/");
        // 后解压，同名文件以客户端专属覆盖为准
        copyTree(zip, packDir, "client-overrides/");
    }

    /** 把 zip 里以 {@code prefix} 开头的条目按目录结构展开到 {@code packDir}。 */
    private void copyTree(ZipFile zip, Path packDir, String prefix) throws IOException {
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            String name = entry.getName();
            if (!name.startsWith(prefix) || entry.isDirectory()) {
                continue;
            }
            String relative = name.substring(prefix.length());
            if (relative.isBlank()) {
                continue;
            }
            Path target = packDir.resolve(relative).normalize();
            if (!target.startsWith(packDir)) {
                continue;
            }
            Files.createDirectories(target.getParent());
            try (InputStream in = zip.getInputStream(entry);
                 OutputStream out = Files.newOutputStream(target)) {
                in.transferTo(out);
            }
        }
    }

    private static boolean hasDownloads(JsonObject item) {
        return item.has("downloads")
                && item.get("downloads").isJsonArray()
                && !item.getAsJsonArray("downloads").isEmpty();
    }

    /** {@code env.client == "unsupported"} 的条目是服务器专用的，客户端不装。 */
    private static boolean clientUnsupported(JsonObject item) {
        if (!item.has("env") || !item.get("env").isJsonObject()) {
            return false;
        }
        String client = str(item.getAsJsonObject("env"), "client");
        return client != null && "unsupported".equalsIgnoreCase(client.strip());
    }

    private static String str(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) {
            return null;
        }
        return object.get(key).getAsString();
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /** Windows 保留设备名：叫这些名字的目录创建会失败或用不了。 */
    private static final java.util.Set<String> RESERVED_NAMES = java.util.Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    /**
     * 把整合包名字清洗成可直接当目录名的版本 id。
     *
     * <p>名字来自整合包作者（不可信）：除了 Windows 非法字符，还要处理结尾的点和空格
     * （如 "1.20.1."，Windows 会静默去掉，导致目录名与版本 id 对不上）、控制字符，
     * 以及 CON / PRN / COM1 这些保留设备名。</p>
     */
    private static String sanitizeId(String name) {
        String cleaned = name.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1F]", "_").strip();
        cleaned = stripTrailingDotsAndSpaces(cleaned);
        if (cleaned.isEmpty()) {
            cleaned = "整合包";
        }
        // 保留名不区分大小写，带扩展名同样保留（CON.abc 也不行）
        String base = cleaned.split("\\.", 2)[0].strip().toUpperCase(java.util.Locale.ROOT);
        if (RESERVED_NAMES.contains(base)) {
            cleaned = "_" + cleaned;
        }
        if (cleaned.length() > 64) {
            cleaned = stripTrailingDotsAndSpaces(cleaned.substring(0, 64));
        }
        return cleaned;
    }

    private static String stripTrailingDotsAndSpaces(String value) {
        String out = value;
        while (!out.isEmpty() && (out.endsWith(".") || out.endsWith(" "))) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }

    /**
     * 避免和父版本撞名：整合包如果改名叫 "1.20.1"，直接写
     * {@code versions/1.20.1/1.20.1.json} 会把原版 JSON 覆盖成 inheritsFrom 自己，
     * 父版本就废了。
     */
    private static String uniquePackId(String packId, String baseId) {
        if (packId.equalsIgnoreCase(baseId)) {
            return packId + " (整合包)";
        }
        return packId;
    }

    private static LauncherService.Listener noop() {
        return new LauncherService.Listener() {
            @Override
            public void onStage(String stage, String detail) {
            }

            @Override
            public void onProgress(int done, int total, String current) {
            }
        };
    }
}
