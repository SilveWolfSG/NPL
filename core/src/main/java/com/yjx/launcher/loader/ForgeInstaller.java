package com.yjx.launcher.loader;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.yjx.launcher.AppPaths;
import com.yjx.launcher.LauncherPaths;
import com.yjx.launcher.env.JavaRuntimeResolver;
import com.yjx.launcher.env.JreDownloader;
import com.yjx.launcher.model.VersionJson;
import com.yjx.launcher.net.Downloader;
import com.yjx.launcher.net.Http;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 运行官方 Forge / NeoForge installer（{@code --installClient}），把 installer 生成的
 * 版本 profile 交给上层。
 *
 * <p>为什么这么做：Forge / NeoForge 没法像 Fabric 那样直接拿一份 profile JSON 合并——
 * 它们的安装要跑 install_profile.json 里的 processors（下载 maven 依赖、拆分/打补丁
 * 客户端 jar、生成 universal jar）。自己实现等于重写官方 installer，所以这里直接
 * 运行官方 jar（PCL 也是这条路）。</p>
 *
 * <p>流程：</p>
 * <ol>
 *   <li>下载 installer jar 到 {@code ~/.nullpointer/cache/installers/<loader>/}（有缓存就复用）；</li>
 *   <li>挑一个满足该 MC 版本要求的 Java（缺了会自动下载 Temurin，和启动游戏一致）；</li>
 *   <li>在游戏根目录运行 {@code java -jar <installer> --installClient <游戏目录>}，
 *       stdout/stderr 合并写入 {@code ~/.nullpointer/logs/<loader>-installer-<时间>.log}，
 *       10 分钟超时；失败时把日志尾部放进异常信息；</li>
 *   <li>扫描 {@code versions/} 找出这次 installer 新建的版本目录，读出它的 JSON；</li>
 *   <li>删掉这个临时版本目录（JSON 已读进内存，libraries 是全局共用的，不动）。</li>
 * </ol>
 *
 * <p>返回的 JSON 仍然带 {@code inheritsFrom}，后续由 {@code Installer.installLocal}
 * 与原版父版本合并落盘（和 Fabric 的收尾流程完全一致）。</p>
 */
public final class ForgeInstaller implements AutoCloseable {

    /** 安装阶段回调：stage 用 "loader"（下载/运行 installer）或 "java"（补 Java）。 */
    public interface StageListener {
        void onStage(String stage, String detail);
    }

    /** 一次 installer 运行的结果。 */
    public record Result(VersionJson profile, String generatedId, Path logFile) {
    }

    private static final Gson GSON = new Gson();

    private static final String FORGE_MAVEN = "https://maven.minecraftforge.net/";
    private static final String NEOFORGE_MAVEN = "https://maven.neoforged.net/releases/";
    /**
     * BMCLAPI 的 maven 镜像（按官方 maven 的路径规则代理 maven.minecraftforge.net /
     * maven.neoforged.net）。installer 自己下 libraries 时用 {@code --mirror} 指到这里，
     * installer jar 本身也优先从这里下。
     *
     * <p>实测（国内网络）：maven.minecraftforge.net 直连只有 4~18 KB/s，
     * BMCL 镜像 1~2 MB/s；官方 installer 默认要下几十 MB libraries，
     * 不换镜像等于装不完。installer 的 {@code --mirror} 是「先试镜像、失败再试原地址」，
     * 所以镜像挂了也不会更糟。可用 {@code -Dnpl.installerMirror=} 关掉/换掉。</p>
     */
    private static final String DEFAULT_MAVEN_MIRROR = "https://bmclapi2.bangbang93.com/maven/";

    /** installer 要联网下 libraries，机器慢时也给足时间（用户允许 5-10 分钟）。 */
    private static final long TIMEOUT_MINUTES = 10;
    /** 预下载依赖的时间上限；超时就交给 installer 自己继续。 */
    private static final long PRESEED_TIMEOUT_MINUTES = 5;
    /** 小于这个字节数的「installer」必然是错误页 / 半截文件，不是 jar。 */
    private static final long MIN_INSTALLER_BYTES = 100L * 1024L;

    private final LauncherPaths paths;
    private final Http http;

    /** 用户取消标志：下载阶段由 {@link Downloader#cancel()} 停，安装阶段直接 destroy 进程。 */
    private volatile boolean cancelled;
    private volatile Downloader activeDownloader;
    private volatile Process activeProcess;

    public ForgeInstaller(LauncherPaths paths, Http http) {
        this.paths = paths;
        this.http = http;
    }

    /** 取消正在进行的安装（下载中 / installer 进程运行中都能停）。 */
    public void cancel() {
        cancelled = true;
        Downloader dl = activeDownloader;
        if (dl != null) {
            dl.cancel();
        }
        Process p = activeProcess;
        if (p != null) {
            // 只杀 java 主进程不够：installer 的 processor 可能再拉起子 java 进程，
            // 子进程会继续占用/写入 versions 与 libraries，清理目录时删不干净
            killProcessTree(p, false);
        }
    }

    /**
     * 下载并运行官方 installer，返回它生成的 profile JSON。
     *
     * @param type          FORGE / NEOFORGE
     * @param mcVersion     目标 MC 版本（原版应已安装，installer 要用它的 json/jar）
     * @param loaderVersion 加载器版本（Forge 如 47.2.0，NeoForge 如 21.1.80）
     */
    public Result install(LoaderType type, String mcVersion, String loaderVersion, StageListener cb)
            throws IOException {
        if (type == LoaderType.FABRIC) {
            throw new IOException("Fabric 不需要运行 installer（走 meta 的 profile JSON）");
        }
        if (isBlank(mcVersion) || isBlank(loaderVersion)) {
            throw new IOException("缺少 MC 版本或 " + type.displayName() + " 版本号");
        }
        // 每次安装开始重置取消标志：LoaderService 复用一个 ForgeInstaller 实例，
        // 而 cancelInstall() 在空闲时也会调 loaderService.cancel()。不重置的话，
        // 用户取消过一次别的任务后，之后所有 Forge / NeoForge 安装都会立刻报「已取消」。
        cancelled = false;
        checkCancelled();

        Path gameDir = paths.root();
        Files.createDirectories(gameDir);
        // installer 只认「官方启动器目录」：缺 launcher_profiles.json 会直接报错退出
        ensureLauncherProfiles(gameDir);

        long startedAt = System.currentTimeMillis();
        Set<String> versionsBefore = listVersionIds();

        Path installerJar = downloadInstaller(type, mcVersion, loaderVersion, cb);
        preseedLibraries(type, installerJar, gameDir, cb);
        Path logFile;
        try {
            logFile = runInstaller(type, installerJar, gameDir, mcVersion, cb);
        } catch (IOException e) {
            // 失败时 installer 可能已经建了 versions/<forge-id>/（只写了半截 json），
            // 不清掉的话下次重试会把它当成「已安装」→ 用户看到幽灵版本
            cleanupNewVersionDirs(versionsBefore, type, startedAt);
            throw e;
        }
        Path generatedDir = locateGeneratedDir(type, mcVersion, versionsBefore, startedAt, logFile);
        String generatedId = generatedDir.getFileName().toString();

        VersionJson profile;
        try {
            profile = readProfile(generatedDir);
        } catch (RuntimeException e) {
            cleanupGeneratedDir(generatedDir, generatedId, versionsBefore);
            throw new IOException("installer 生成的版本 JSON 解析失败: " + paths.versionJson(generatedId)
                    + " (" + e.getMessage() + ")", e);
        }
        if (profile == null) {
            cleanupGeneratedDir(generatedDir, generatedId, versionsBefore);
            throw new IOException("installer 生成的版本 JSON 解析失败: " + paths.versionJson(generatedId));
        }
        // 这个目录只是 installer 的中间产物：JSON 已经在内存里，libraries 在全局
        // libraries/ 目录里不会删。装成我们自己的 <mc>-<loader>-<ver> 目录由上层负责。
        cleanupGeneratedDir(generatedDir, generatedId, versionsBefore);
        return new Result(profile, generatedId, logFile);
    }

    // ===== 1. 下载 installer =====

    private Path downloadInstaller(LoaderType type, String mcVersion, String loaderVersion,
                                   StageListener cb) throws IOException {
        String fileName;
        String relPath;
        String official;
        if (type == LoaderType.FORGE) {
            // maven 路径：net/minecraftforge/forge/<mc>-<ver>/forge-<mc>-<ver>-installer.jar
            relPath = "net/minecraftforge/forge/" + mcVersion + "-" + loaderVersion
                    + "/forge-" + mcVersion + "-" + loaderVersion + "-installer.jar";
            fileName = "forge-" + mcVersion + "-" + loaderVersion + "-installer.jar";
            official = FORGE_MAVEN + relPath;
        } else {
            // NeoForge 的版本号已经内含 MC 版本（21.1.80 ↔ 1.21.1），路径里不再拼 mcVersion
            relPath = "net/neoforged/neoforge/" + loaderVersion
                    + "/neoforge-" + loaderVersion + "-installer.jar";
            fileName = "neoforge-" + loaderVersion + "-installer.jar";
            official = NEOFORGE_MAVEN + relPath;
        }
        String mirror = mavenMirror();
        // 镜像优先、官方回退：官方 maven 在部分网络下被限速到几 KB/s（实测）
        String primary = mirror.isEmpty() ? official : mirror + relPath;
        String fallbackUrl = mirror.isEmpty() ? null : official;

        Path target = AppPaths.configDir()
                .resolve("cache").resolve("installers")
                .resolve(type.idPrefix()).resolve(fileName);

        if (!isUsableInstaller(target)) {
            Files.createDirectories(target.getParent());
            String label = type.displayName() + " installer";
            stage(cb, "loader", "下载 " + label + " " + loaderVersion + "（" + fileName + "）");
            List<String> candidates = new ArrayList<>();
            candidates.add(primary);
            if (fallbackUrl != null && !fallbackUrl.isBlank() && !fallbackUrl.equals(primary)) {
                candidates.add(fallbackUrl);
            }
            IOException lastError = null;
            boolean usable = false;
            for (String url : candidates) {
                // 上一次可能留下了 HTML 错误页 / 半截文件，删了重下（Downloader 见到文件就跳过）
                Files.deleteIfExists(target);
                Downloader dl = new Downloader(http, 1);
                activeDownloader = dl;
                if (cancelled) {
                    // 与 cancel() 并发的竞态兜底：cancel() 置位时可能还没看到这个下载器
                    dl.cancel();
                }
                try {
                    dl.downloadAll(List.of(new Downloader.Task(label, url, target, null, -1, null)), null);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("加载器安装已取消", e);
                } catch (IOException e) {
                    lastError = e;
                } catch (Exception e) {
                    lastError = new IOException("下载 " + label + " 失败: " + e.getMessage(), e);
                } finally {
                    activeDownloader = null;
                    dl.close();
                }
                if (isUsableInstaller(target)) {
                    usable = true;
                    break;
                }
                // HTTP 200 但内容不是完整 jar（镜像错误页 / 传输截断）：删掉换下一个源重下。
                // 以前这里直接抛错，镜像返回 200 错误页时永远不会回退官方源。
                Files.deleteIfExists(target);
            }
            if (!usable) {
                String reason = lastError == null ? "" : "：" + lastError.getMessage();
                throw new IOException(type.displayName() + " installer 下载失败" + reason
                        + "；下载结果不是有效 jar: " + target
                        + "（常见原因：网络被拦截返回了错误页，或镜像不完整）");
            }
        }
        if (!isUsableInstaller(target)) {
            throw new IOException(type.displayName() + " installer 下载结果不是有效 jar: " + target
                    + "（常见原因：网络被拦截返回了错误页，或镜像不完整；删除该文件后重试）");
        }
        return target;
    }

    /** installer 的 maven 镜像根（结尾保证带 /）；返回空串表示只用官方地址。 */
    private static String mavenMirror() {
        String v = System.getProperty("npl.installerMirror", DEFAULT_MAVEN_MIRROR);
        if (v == null) {
            return "";
        }
        v = v.strip();
        if (v.isEmpty()) {
            return "";
        }
        return v.endsWith("/") ? v : v + "/";
    }

    // ===== 2. 预下载 installer 要用的 libraries =====

    /**
     * 先把 install_profile.json 里列出的 libraries / processor 依赖下好，再让 installer 跑。
     *
     * <p>为什么要这样：installer 自己的下载只有「镜像一次 + 原地址一次」，而国内网络里
     * BMCL 的 302 后端偶尔超时、官方 maven.minecraftforge.net 又被限速到几 KB/s，
     * 一次失败就等于整个安装失败（实测 47.2.0 会挂在 3 个库上）。
     * 我们的 {@link Downloader} 有 3 次重试 + 官方回退，先下好之后 installer 看到
     * 文件存在且 sha1 正确就直接跳过（DownloadUtils.downloadLibrary 的行为），
     * 它只剩下跑 processors 的活，不再依赖薄弱网络。</p>
     *
     * <p>纯 best-effort：任何失败都只打日志，最终仍由 installer 自己再试一次。</p>
     */
    private void preseedLibraries(LoaderType type, Path installerJar, Path gameDir, StageListener cb)
            throws IOException {
        String mirror = mavenMirror();
        String officialBase = type == LoaderType.NEOFORGE ? NEOFORGE_MAVEN : FORGE_MAVEN;

        Map<String, String[]> seeds;   // 相对路径 -> [兜底官方 URL, sha1(可空)]
        try {
            seeds = collectSeeds(installerJar, officialBase);
        } catch (Exception e) {
            System.err.println("[forge-installer] 读取 install_profile.json 失败，跳过预下载: " + e);
            return;
        }
        if (seeds.isEmpty()) {
            return;
        }

        Path librariesDir = gameDir.resolve("libraries");
        List<Downloader.Task> tasks = new ArrayList<>();
        for (Map.Entry<String, String[]> e : seeds.entrySet()) {
            String relPath = e.getKey();
            String officialUrl = e.getValue()[0];
            String sha1 = e.getValue()[1];
            Path target = librariesDir.resolve(relPath);
            if (Files.isRegularFile(target) && (sha1 == null || sha1.equalsIgnoreCase(sha1OfQuietly(target)))) {
                continue;   // 已经是对的，installer 会跳过
            }
            String primary = mirror.isEmpty() ? officialUrl : mirror + relPath;
            String fallback = mirror.isEmpty() ? null : officialUrl;
            tasks.add(new Downloader.Task("library " + relPath, primary, target, sha1, -1, fallback));
        }
        if (tasks.isEmpty()) {
            return;
        }

        stage(cb, "loader", "预下载 " + tasks.size() + " 个 installer 依赖（镜像优先）…");
        checkCancelled();
        Downloader dl = new Downloader(http, 8);
        activeDownloader = dl;
        if (cancelled) {
            dl.cancel();
        }
        // Downloader 的 body 读取没有超时（网络卡住会永久挂起），
        // 所以这里用线程 + 超时兜底：预下载超时就放弃，让 installer 自己上，
        // 不能因为预下载把整个安装卡死。
        ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "npl-preseed");
            t.setDaemon(true);
            return t;
        });
        Future<?> future = null;
        try {
            future = worker.submit(() -> dl.downloadAll(tasks, (done, total, current) ->
                    stage(cb, "loader", "预下载 installer 依赖 " + done + "/" + total)));
            future.get(PRESEED_TIMEOUT_MINUTES, TimeUnit.MINUTES);
        } catch (TimeoutException e) {
            dl.cancel();
            if (future != null) {
                future.cancel(true);
            }
            System.err.println("[forge-installer] 预下载超过 " + PRESEED_TIMEOUT_MINUTES
                    + " 分钟，放弃剩余部分，交给 installer");
            deletePartFiles(tasks);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                throw new IOException("加载器安装已取消", cause);
            }
            // 少数库下不下来不算致命：installer 会自己再试一遍（它也认镜像）
            System.err.println("[forge-installer] 预下载部分依赖失败，交给 installer 重试: " + cause);
            deletePartFiles(tasks);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            dl.cancel();
            if (future != null) {
                future.cancel(true);
            }
            throw new IOException("加载器安装已取消", e);
        } finally {
            worker.shutdownNow();
            activeDownloader = null;
            dl.close();
        }
    }

    /** 失败的下载可能留下 .part，清掉免得 libraries 里全是垃圾。 */
    private static void deletePartFiles(List<Downloader.Task> tasks) {
        for (Downloader.Task t : tasks) {
            try {
                Files.deleteIfExists(t.target().resolveSibling(t.target().getFileName() + ".part"));
            } catch (IOException ignored) {
                // 清理失败无所谓
            }
        }
    }

    private static String sha1OfQuietly(Path file) {
        try {
            return Downloader.sha1Of(file);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * 从 installer jar 里的 install_profile.json 收集需要提前下的文件：
     * profile 的 libraries、processor 的 classpath 工具 jar、以及 data 里
     * {@code [group:artifact:version:classifier@ext]} 形式的 maven 引用
     * （排除 processors.outputs 里声明的产物，那是本地生成的，maven 上没有）。
     *
     * @return 相对 libraries/ 的路径 → {官方 URL 兜底, sha1 或 null}
     */
    private static Map<String, String[]> collectSeeds(Path installerJar, String officialBase)
            throws IOException {
        Map<String, String[]> seeds = new LinkedHashMap<>();
        JsonObject profile = readInstallProfile(installerJar);
        if (profile == null) {
            return seeds;
        }

        // processors 的产物（{MC_SLIM} 之类）：这些不该去 maven 下
        Set<String> outputs = new HashSet<>();
        JsonElement processorsEl = profile.get("processors");
        if (processorsEl != null && processorsEl.isJsonArray()) {
            for (JsonElement p : processorsEl.getAsJsonArray()) {
                if (!p.isJsonObject()) {
                    continue;
                }
                JsonElement outs = p.getAsJsonObject().get("outputs");
                if (outs == null || !outs.isJsonObject()) {
                    continue;
                }
                for (Map.Entry<String, JsonElement> o : outs.getAsJsonObject().entrySet()) {
                    outputs.add(stripBraces(o.getValue().isJsonPrimitive()
                            ? o.getValue().getAsString() : o.getKey()));
                }
            }
        }

        // 1) profile.libraries：有 artifact 的用它的 path/url/sha1
        JsonElement libsEl = profile.get("libraries");
        if (libsEl != null && libsEl.isJsonArray()) {
            for (JsonElement el : libsEl.getAsJsonArray()) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject lib = el.getAsJsonObject();
                JsonObject artifact = child(child(lib, "downloads"), "artifact");
                String path = str(artifact, "path");
                if (path == null || path.isBlank()) {
                    path = mavenPath(str(lib, "name"));
                }
                if (path == null) {
                    continue;
                }
                String url = str(artifact, "url");
                seeds.putIfAbsent(path, new String[]{url != null && !url.isBlank() ? url : officialBase + path,
                        str(artifact, "sha1")});
            }
        }

        // 2) processors[].classpath：processor 自己要用的工具 jar
        if (processorsEl != null && processorsEl.isJsonArray()) {
            for (JsonElement p : processorsEl.getAsJsonArray()) {
                if (!p.isJsonObject()) {
                    continue;
                }
                JsonElement cpEl = p.getAsJsonObject().get("classpath");
                if (cpEl == null || !cpEl.isJsonArray()) {
                    continue;
                }
                for (JsonElement cp : cpEl.getAsJsonArray()) {
                    String path = mavenPath(cp.isJsonPrimitive() ? cp.getAsString() : null);
                    if (path != null) {
                        seeds.putIfAbsent(path, new String[]{officialBase + path, null});
                    }
                }
            }
        }

        // 3) data 里的 maven 引用（mcp_config / 映射表等），跳过 outputs
        JsonObject data = child(profile, "data");
        if (data != null) {
            for (Map.Entry<String, JsonElement> e : data.entrySet()) {
                if (outputs.contains(e.getKey().replace("_SHA", ""))) {
                    continue;
                }
                String raw = dataValue(e.getValue(), "client");
                if (raw == null || !raw.startsWith("[")) {
                    continue;
                }
                String path = mavenPath(raw);
                if (path != null) {
                    seeds.putIfAbsent(path, new String[]{officialBase + path, null});
                }
            }
        }
        return seeds;
    }

    /** data 的值可能是字符串，也可能是 {client, server} 对象。 */
    private static String dataValue(JsonElement value, String side) {
        if (value == null) {
            return null;
        }
        if (value.isJsonPrimitive()) {
            return value.getAsString();
        }
        if (value.isJsonObject()) {
            JsonElement v = value.getAsJsonObject().get(side);
            return v != null && v.isJsonPrimitive() ? v.getAsString() : null;
        }
        return null;
    }

    /** 从 installer jar 里读 install_profile.json。 */
    private static JsonObject readInstallProfile(Path installerJar) throws IOException {
        try (ZipFile zip = new ZipFile(installerJar.toFile())) {
            ZipEntry entry = zip.getEntry("install_profile.json");
            if (entry == null) {
                return null;
            }
            try (InputStream in = zip.getInputStream(entry)) {
                JsonElement parsed = JsonParser.parseString(
                        new String(in.readAllBytes(), StandardCharsets.UTF_8));
                return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
            }
        }
    }

    /** group:artifact:version[:classifier][@ext] → maven 相对路径；解析不了返回 null。 */
    private static String mavenPath(String coords) {
        if (coords == null) {
            return null;
        }
        String s = coords.strip();
        if (s.startsWith("[")) {
            s = stripBrackets(s);
        }
        String ext = "jar";
        int at = s.indexOf('@');
        if (at >= 0) {
            ext = s.substring(at + 1).strip();
            s = s.substring(0, at);
        }
        String[] parts = s.split(":");
        if (parts.length < 3) {
            return null;
        }
        String group = parts[0].strip();
        String artifact = parts[1].strip();
        String version = parts[2].strip();
        String classifier = parts.length > 3 ? parts[3].strip() : null;
        if (group.isEmpty() || artifact.isEmpty() || version.isEmpty()) {
            return null;
        }
        String fileName = artifact + "-" + version
                + (classifier == null || classifier.isEmpty() ? "" : "-" + classifier) + "." + ext;
        return group.replace('.', '/') + "/" + artifact + "/" + version + "/" + fileName;
    }

    private static String stripBrackets(String s) {
        String out = s.strip();
        if (out.startsWith("[")) {
            out = out.substring(1);
        }
        if (out.endsWith("]")) {
            out = out.substring(0, out.length() - 1);
        }
        return out.strip();
    }

    private static String stripBraces(String s) {
        String out = s == null ? "" : s.strip();
        if (out.startsWith("{")) {
            out = out.substring(1);
        }
        if (out.endsWith("}")) {
            out = out.substring(0, out.length() - 1);
        }
        return out.strip();
    }

    private static JsonObject child(JsonObject parent, String key) {
        if (parent == null) {
            return null;
        }
        JsonElement el = parent.get(key);
        return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
    }

    private static String str(JsonObject obj, String key) {
        if (obj == null) {
            return null;
        }
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() ? el.getAsString() : null;
    }

    /** 存在、够大、是 zip/jar（前 4 字节 PK\x03\x04），且中央目录完整可打开。 */
    private static boolean isUsableInstaller(Path jar) {
        try {
            if (!Files.isRegularFile(jar) || Files.size(jar) < MIN_INSTALLER_BYTES) {
                return false;
            }
            byte[] head = new byte[4];
            try (var in = Files.newInputStream(jar)) {
                if (in.read(head) < 4) {
                    return false;
                }
            }
            if (!(head[0] == 'P' && head[1] == 'K' && head[2] == 3 && head[3] == 4)) {
                return false;
            }
            // 只检查文件头挡不住「传输截断但超过 100 KB」的半截 jar；ZipFile 会读末尾的
            // 中央目录，截断 / 损坏会在这里抛 ZipException。installer 必须带 install_profile.json。
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                return zip.getEntry("install_profile.json") != null
                        || zip.getEntry("version.json") != null;
            }
        } catch (IOException e) {
            return false;
        }
    }

    // ===== 2. 运行 installer =====

    private Path runInstaller(LoaderType type, Path installerJar, Path gameDir, String mcVersion,
                              StageListener cb) throws IOException {
        checkCancelled();
        JavaRuntimeResolver.JavaRuntime java = pickJava(mcVersion, cb);

        Path logsDir = AppPaths.configDir().resolve("logs");
        Files.createDirectories(logsDir);
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        Path logFile = logsDir.resolve(type.idPrefix() + "-installer-" + stamp + ".log");

        List<String> cmd = new ArrayList<>();
        cmd.add(java.javaExe().toString());
        cmd.add("-jar");
        cmd.add(installerJar.toAbsolutePath().toString());
        cmd.add("--installClient");
        cmd.add(gameDir.toAbsolutePath().toString());
        // installer 自己下 libraries 用的是 install_profile 里的官方 maven 地址，
        // 国内直连只有几 KB/s；--mirror 让它先试镜像（失败会自动回退原地址）
        String mirror = mavenMirror();
        if (!mirror.isEmpty()) {
            cmd.add("--mirror");
            cmd.add(mirror);
        }
        stage(cb, "loader", "运行 " + type.displayName() + " installer（Java " + java.majorVersion()
                + "，需要联网下载 libraries，最长 " + TIMEOUT_MINUTES + " 分钟）");

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(gameDir.toFile());
        pb.redirectErrorStream(true);
        pb.redirectOutput(logFile.toFile());

        Process process;
        try {
            process = pb.start();
        } catch (IOException e) {
            throw new IOException("启动 " + type.displayName() + " installer 失败（" + java.javaExe()
                    + "）: " + e.getMessage(), e);
        }
        activeProcess = process;
        if (cancelled) {
            // 覆盖 cancel() 落在 pb.start() 与 activeProcess 赋值之间的竞态
            killProcessTree(process, false);
        }
        try {
            boolean finished = process.waitFor(TIMEOUT_MINUTES, TimeUnit.MINUTES);
            if (!finished) {
                killProcessTree(process, true);
                process.waitFor(10, TimeUnit.SECONDS);
                throw new IOException(type.displayName() + " installer 超过 " + TIMEOUT_MINUTES
                        + " 分钟仍未结束，日志: " + logFile + "\n" + tail(logFile, 15));
            }
        } catch (InterruptedException e) {
            killProcessTree(process, true);
            Thread.currentThread().interrupt();
            throw new IOException("加载器安装已取消", e);
        } finally {
            activeProcess = null;
        }
        checkCancelled();

        int exit = process.exitValue();
        if (exit != 0) {
            throw new IOException(type.displayName() + " installer 退出码 " + exit + "，日志: " + logFile
                    + "\n日志尾部：\n" + tail(logFile, 25));
        }
        return logFile;
    }

    /**
     * 结束 installer 进程及其所有子进程（processor 拉起的子 java 等）。
     * 先杀子孙再杀主进程：主进程先死的话，Windows 上子进程会被重新挂到别的父进程，
     * 之后 descendants() 就找不到它们了。
     */
    private static void killProcessTree(Process process, boolean forcibly) {
        if (process == null) {
            return;
        }
        List<ProcessHandle> descendants = new ArrayList<>();
        try {
            process.descendants().forEach(descendants::add);
        } catch (RuntimeException ignored) {
            // 取不到子孙就至少把主进程结束掉
        }
        for (ProcessHandle h : descendants) {
            try {
                if (forcibly) {
                    h.destroyForcibly();
                } else {
                    h.destroy();
                }
            } catch (RuntimeException ignored) {
                // 子进程可能已经自己退出
            }
        }
        try {
            if (forcibly) {
                process.destroyForcibly();
            } else {
                process.destroy();
            }
        } catch (RuntimeException ignored) {
            // 进程已经结束
        }
    }

    /**
     * 挑 Java：优先用该 MC 版本声明的 javaVersion（原版 JSON 里就有，最准），
     * 没有就按版本号猜；本机缺少时自动下载 Temurin，实在不行退回当前 JVM。
     */
    private JavaRuntimeResolver.JavaRuntime pickJava(String mcVersion, StageListener cb) throws IOException {
        int required = requiredJava(mcVersion);
        JavaRuntimeResolver.JavaRuntime runtime = required > 0
                ? JavaRuntimeResolver.select(required) : null;
        if (runtime == null) {
            // 缺运行库：和启动游戏一样自动补一个（installer 跑不动 = 加载器装不上）
            try {
                stage(cb, "java", "本机缺少 Java " + required + "，正在自动下载…");
                Path exe = JreDownloader.download(required, (st, done, total) -> {
                    if (total > 0) {
                        stage(cb, "java", st + "  " + (done * 100 / total) + "%");
                    }
                });
                return new JavaRuntimeResolver.JavaRuntime(exe, required, "Temurin " + required);
            } catch (Exception e) {
                System.err.println("[forge-installer] 自动下载 Java " + required + " 失败: " + e);
                runtime = JavaRuntimeResolver.select(0);
            }
        }
        if (runtime == null) {
            throw new IOException("找不到可以运行 installer 的 Java（需要 Java " + required + "）");
        }
        return runtime;
    }

    private int requiredJava(String mcVersion) {
        // 原版 JSON 里的 javaVersion 最准（1.17+ 都有）
        Path vanillaJson = paths.versionJson(mcVersion);
        if (Files.isRegularFile(vanillaJson)) {
            try {
                VersionJson vanilla = GSON.fromJson(
                        Files.readString(vanillaJson, StandardCharsets.UTF_8), VersionJson.class);
                if (vanilla != null && vanilla.javaVersion != null
                        && vanilla.javaVersion.majorVersion > 0) {
                    return vanilla.javaVersion.majorVersion;
                }
            } catch (Exception ignored) {
                // 落到版本号推断
            }
        }
        return heuristicJava(mcVersion);
    }

    /** 1.20.5+ / 1.21+ → 21；1.17 ~ 1.20.4 → 17；更早 → 8。 */
    private static int heuristicJava(String mcVersion) {
        String[] parts = mcVersion.split("\\.");
        try {
            int major = Integer.parseInt(parts[0]);
            int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
            int patch = parts.length > 2 ? Integer.parseInt(parts[2]) : 0;
            if (major > 1) {
                return 21;                    // 26.x 之类新命名
            }
            if (minor >= 21) {
                return 21;
            }
            if (minor == 20) {
                return patch >= 5 ? 21 : 17;
            }
            if (minor >= 17) {
                return 17;
            }
            return 8;
        } catch (NumberFormatException e) {
            // 快照（23w45a）之类解析不了：按现代版本处理
            return 17;
        }
    }

    /**
     * Forge / NeoForge installer 只认官方启动器目录：没有 launcher_profiles.json
     * 就直接报 "There is no launcher_profiles.json in the target directory" 退出。
     * 我们自己的 .minecraft 通常没有这个文件，所以缺了就补一个最小可用的。
     * 已存在（PCL / 官方启动器留下的）绝不覆盖。
     */
    private static void ensureLauncherProfiles(Path gameDir) throws IOException {
        Path profiles = gameDir.resolve("launcher_profiles.json");
        if (Files.isRegularFile(profiles)) {
            return;
        }
        String minimal = """
                {
                  "profiles": {},
                  "settings": {
                    "enableSnapshots": false,
                    "enableAdvanced": false,
                    "keepLauncherOpen": false
                  },
                  "version": 3
                }
                """;
        com.yjx.launcher.util.AtomicFile.writeString(profiles, minimal);
        System.out.println("[forge-installer] 已补 launcher_profiles.json（installer 要求）: " + profiles);
    }

    // ===== 3. 定位 installer 生成的版本目录 =====

    private Path locateGeneratedDir(LoaderType type, String mcVersion, Set<String> before,
                                    long startedAt, Path logFile) throws IOException {
        Path versionsDir = paths.versions();
        if (!Files.isDirectory(versionsDir)) {
            throw new IOException("installer 运行后没有生成 versions 目录: " + versionsDir
                    + "（日志: " + logFile + "）\n" + tail(logFile, 15));
        }

        List<Path> fresh = new ArrayList<>();
        List<Path> freshInheriting = new ArrayList<>();
        try (Stream<Path> children = Files.list(versionsDir)) {
            for (Path dir : (Iterable<Path>) children::iterator) {
                if (!Files.isDirectory(dir)) {
                    continue;
                }
                String id = dir.getFileName().toString();
                if (!looksLikeLoaderId(id, type)) {
                    continue;
                }
                Path json = paths.versionJson(id);
                if (!Files.isRegularFile(json)) {
                    continue;
                }
                // 「这次新出现的」或「这次被 installer 重写的」才算候选
                boolean touched = !before.contains(id) || lastModified(json) >= startedAt;
                if (!touched) {
                    continue;
                }
                fresh.add(dir);
                VersionJson v = readProfileOrNull(dir);
                if (v != null && mcVersion.equals(v.inheritsFrom)) {
                    freshInheriting.add(dir);
                }
            }
        }
        List<Path> candidates = freshInheriting.isEmpty() ? fresh : freshInheriting;
        if (candidates.isEmpty()) {
            throw new IOException(type.displayName() + " installer 跑完了但没在 versions/ 里找到它生成的版本目录"
                    + "（日志: " + logFile + "）\n" + tail(logFile, 15));
        }
        candidates.sort(Comparator.comparingLong(
                (Path p) -> lastModified(paths.versionJson(p.getFileName().toString()))).reversed());
        Path picked = candidates.get(0);
        if (candidates.size() > 1) {
            System.out.println("[forge-installer] versions/ 下发现 " + candidates.size()
                    + " 个候选版本目录，取最新的: " + picked.getFileName());
        }
        return picked;
    }

    /** 名字里带 forge / neoforge 标识（installer 的命名规则，Forge 旧版是 forge<mc>-<ver>）。 */
    private static boolean looksLikeLoaderId(String id, LoaderType type) {
        String lower = id.toLowerCase();
        return switch (type) {
            case FORGE -> lower.contains("forge") && !lower.contains("neoforge");
            case NEOFORGE -> lower.contains("neoforge");
            case FABRIC -> lower.contains("fabric");
        };
    }

    private VersionJson readProfile(Path versionDir) throws IOException {
        String id = versionDir.getFileName().toString();
        Path json = paths.versionJson(id);
        return GSON.fromJson(Files.readString(json, StandardCharsets.UTF_8), VersionJson.class);
    }

    private VersionJson readProfileOrNull(Path versionDir) {
        try {
            return readProfile(versionDir);
        } catch (Exception e) {
            return null;
        }
    }

    private Set<String> listVersionIds() {
        Set<String> out = new HashSet<>();
        Path versionsDir = paths.versions();
        if (!Files.isDirectory(versionsDir)) {
            return out;
        }
        try (Stream<Path> children = Files.list(versionsDir)) {
            children.filter(Files::isDirectory).forEach(p -> out.add(p.getFileName().toString()));
        } catch (IOException e) {
            System.err.println("[forge-installer] 枚举 versions/ 失败: " + e.getMessage());
        }
        return out;
    }

    private static long lastModified(Path file) {
        try {
            return Files.getLastModifiedTime(file).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    /**
     * 删掉 installer 的临时版本目录。只删这次新建的（安装前不存在），
     * 已有同名目录可能带着用户的 mods/saves，一律不动。
     */
    private void cleanupGeneratedDir(Path dir, String id, Set<String> before) {
        if (before.contains(id)) {
            System.out.println("[forge-installer] 版本目录 " + id + " 安装前已存在，保留不删");
            return;
        }
        deleteVersionDirQuietly(dir);
    }

    /**
     * installer 失败时把它这次新建的版本目录删掉（都是没装完的半成品）。
     * 只清「安装前不存在 + 名字像本加载器 + 本次运行后创建/修改」的目录：
     * 以前无条件删除所有新目录，并发安装别的版本时会把别人刚装的目录一起删了。
     */
    private void cleanupNewVersionDirs(Set<String> before, LoaderType type, long startedAt) {
        Path versionsDir = paths.versions();
        if (!Files.isDirectory(versionsDir)) {
            return;
        }
        try (Stream<Path> children = Files.list(versionsDir)) {
            children.filter(Files::isDirectory)
                    .filter(p -> !before.contains(p.getFileName().toString()))
                    .filter(p -> looksLikeLoaderId(p.getFileName().toString(), type))
                    .filter(p -> lastModified(p) >= startedAt)
                    .forEach(this::deleteVersionDirQuietly);
        } catch (IOException e) {
            System.err.println("[forge-installer] 枚举 versions/ 失败: " + e.getMessage());
        }
    }

    private void deleteVersionDirQuietly(Path dir) {
        List<Path> entries = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.forEach(entries::add);
        } catch (IOException e) {
            System.err.println("[forge-installer] 枚举临时版本目录失败: " + dir + " (" + e.getMessage() + ")");
            return;
        }
        // 先文件后目录（深的先删）
        entries.sort(Comparator.reverseOrder());
        for (Path p : entries) {
            try {
                Files.deleteIfExists(p);
            } catch (IOException e) {
                System.err.println("[forge-installer] 删除临时文件失败: " + p + " (" + e.getMessage() + ")");
            }
        }
    }

    // ===== 小工具 =====

    /** 日志尾部若干行（installer 的报错都在最后），解码用宽容模式避免非 UTF-8 字符抛异常。 */
    private static String tail(Path logFile, int lines) {
        if (logFile == null || !Files.isRegularFile(logFile)) {
            return "（没有日志文件）";
        }
        try {
            byte[] all = Files.readAllBytes(logFile);
            int from = Math.max(0, all.length - 64 * 1024);
            String text = new String(all, from, all.length - from, StandardCharsets.UTF_8);
            String[] split = text.split("\\R");
            int start = Math.max(0, split.length - lines);
            StringBuilder sb = new StringBuilder();
            for (int i = start; i < split.length; i++) {
                sb.append(split[i]).append('\n');
            }
            return sb.toString().stripTrailing();
        } catch (IOException e) {
            return "（读取日志失败: " + e.getMessage() + "）";
        }
    }

    private static void stage(StageListener cb, String stage, String detail) {
        if (cb != null) {
            cb.onStage(stage, detail);
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private void checkCancelled() throws IOException {
        if (cancelled) {
            throw new IOException("加载器安装已取消");
        }
    }

    @Override
    public void close() {
        // 无长期资源；下载器 / 进程都在各自方法里关闭
    }
}
