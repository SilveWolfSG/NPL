package com.yjx.launcher;

import com.yjx.launcher.auth.AccountInfo;
import com.yjx.launcher.auth.AccountStore;
import com.yjx.launcher.auth.MicrosoftAuth;
import com.yjx.launcher.auth.MicrosoftToken;
import com.yjx.launcher.auth.MinecraftSession;
import com.yjx.launcher.dep.LibraryResolver;
import com.yjx.launcher.env.FeatureSet;
import com.yjx.launcher.env.SystemEnvironment;
import com.yjx.launcher.install.Installer;
import com.yjx.launcher.launch.LaunchBuilder;
import com.yjx.launcher.env.JavaRuntimeResolver;
import com.yjx.launcher.loader.LoaderService;
import com.yjx.launcher.loader.LoaderType;
import com.yjx.launcher.loader.LoaderVersion;
import com.yjx.launcher.loader.OptiFineSource;
import com.yjx.launcher.loader.VersionMerger;
import com.yjx.launcher.model.VersionJson;
import com.yjx.launcher.model.VersionManifest;
import com.yjx.launcher.net.Http;
import com.yjx.launcher.net.MojangSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 给 UI / CLI 共用的门面：列版本、判断已安装、安装、启动。
 * 所有方法都是阻塞调用，UI 侧请放到后台线程执行。
 */
public final class LauncherService implements AutoCloseable {

    /** 版本列表条目。 */
    public record VersionEntry(String id,
                               String type,
                               String releaseTime,
                               boolean latestRelease,
                               boolean latestSnapshot,
                               boolean installed) {
    }

    /** 进度回调。 */
    public interface Listener {        void onStage(String stage, String detail);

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

    private final LauncherPaths paths;
    private final Http http;
    private final MojangSource source;
    private final LoaderService loaderService;

    public LauncherService(Path root) {
        this.paths = new LauncherPaths(root);
        this.http = new Http();
        this.source = new MojangSource(http);
        this.loaderService = new LoaderService(http, paths);
    }

    public LauncherPaths paths() {
        return paths;
    }

    /** 拉取官方版本清单并附带本地是否已安装标记。 */
    public List<VersionEntry> listVersions() throws IOException {
        VersionManifest manifest = source.fetchManifest();
        // 空响应时 gson 返回 null：不判空的话下面 manifest.latest 直接 NPE
        if (manifest == null) {
            throw new IOException("版本清单解析失败（空响应）: " + MojangSource.MANIFEST_URL);
        }
        String latestRelease = manifest.latest == null ? null : manifest.latest.release;
        String latestSnapshot = manifest.latest == null ? null : manifest.latest.snapshot;

        List<VersionEntry> out = new ArrayList<>();
        if (manifest.versions == null) {
            return out;
        }
        for (VersionManifest.Entry e : manifest.versions) {
            out.add(new VersionEntry(e.id, e.type, e.releaseTime,
                    e.id.equals(latestRelease),
                    e.id.equals(latestSnapshot),
                    isInstalled(e.id)));
        }
        return out;
    }

    /** 只要本地已安装的版本 id。 */
    public List<String> installedVersions() throws IOException {
        if (!Files.isDirectory(paths.versions())) {
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        try (var stream = Files.list(paths.versions())) {
            stream.filter(Files::isDirectory).forEach(dir -> {
                String name = dir.getFileName().toString();
                if (Files.isRegularFile(paths.versionJson(name))) {
                    ids.add(name);
                }
            });
        }
        return ids;
    }

    public boolean isInstalled(String versionId) {
        return Files.isRegularFile(paths.versionJson(versionId));
    }

    /** 当前在跑的安装器（取消安装用）。 */
    private volatile Installer activeInstaller;
    /** 当前在跑的整合包安装器（取消安装用）。 */
    private volatile com.yjx.launcher.modpack.ModpackInstaller activeModpack;

    /** 取消当前安装/下载；没有在跑的任务时是空操作。 */
    public void cancelInstall() {
        Installer installer = activeInstaller;
        if (installer != null) {
            installer.cancel();
        }
        com.yjx.launcher.modpack.ModpackInstaller modpack = activeModpack;
        if (modpack != null) {
            modpack.cancel();
        }
        // Forge / NeoForge 是外部 installer 进程，不属于 Installer，要单独停
        loaderService.cancel();
    }

    /** 安装（下载）指定版本；本地已有该版本（含加载器版本）时直接走本地 JSON。 */
    public Installer.Installed install(String versionId, Listener listener) throws Exception {
        Listener cb = listener == null ? NOOP : listener;
        try (Installer installer = new Installer(paths)) {
            activeInstaller = installer;
            Installer.Listener adapter = new Installer.Listener() {
                @Override
                public void onStage(String stage, String detail) {
                    cb.onStage(stage, detail);
                }

                @Override
                public void onProgress(int done, int total, String current) {
                    cb.onProgress(done, total, current);
                }
            };
            if (isInstalled(versionId)) {
                return installer.installLocal(versionId, adapter);
            }
            return installer.install(versionId, adapter);
        } finally {
            activeInstaller = null;
        }
    }

    /** 安装整合包（.mrpack）；内部登记安装器，让 {@link #cancelInstall()} 能停它。 */
    public String installModpack(Path file, Listener listener) throws Exception {
        com.yjx.launcher.modpack.ModpackInstaller installer =
                new com.yjx.launcher.modpack.ModpackInstaller(this);
        activeModpack = installer;
        try {
            return installer.installMrpack(file, listener);
        } finally {
            if (activeModpack == installer) {
                activeModpack = null;
            }
        }
    }

    /** 已安装版本。loaderType 为 null 表示原版。 */
    public record InstalledVersion(String id,
                                   String mcVersion,
                                   LoaderType loaderType,
                                   String loaderVersion) {
        public boolean isVanilla() {
            return loaderType == null;
        }

        public String displayName() {
            return isVanilla() ? mcVersion : mcVersion + " · " + loaderType.displayName() + " " + loaderVersion;
        }
    }

    /** 某个 MC 版本下可选的加载器版本（已按推荐优先排序）。 */
    public List<LoaderVersion> listLoaderVersions(LoaderType type, String mcVersion) throws IOException {
        return loaderService.listVersions(type, mcVersion);
    }

    /**
     * 把已安装版本重命名为自定义名称（重名自动追加 (1)、(2)…），返回最终 id。
     *
     * <p>版本目录、版本 JSON（文件名 + id 字段）、版本 jar 一起改名；libraries / assets
     * 是全局共享的，不动。</p>
     */
    public String renameVersion(String fromId, String toId) throws IOException {
        String base = toId == null ? "" : toId.strip();
        // Windows 文件名清洗：去掉非法字符和结尾的「点 / 空格」。
        // 结尾点会被系统规范化吃掉，但写文件名时还是带点，导致 versions/<名>/<名>.json 找不到，
        // 版本在列表里直接消失（测试发现）。
        base = base.replaceAll("[<>:\"/\\\\|?*]", "_").replaceAll("[. ]+$", "").strip();
        if (base.isEmpty() || base.equals(fromId)) {
            return fromId;
        }
        Path versionsDir = paths.versions();
        Path fromDir = versionsDir.resolve(fromId);
        if (!Files.isDirectory(fromDir)) {
            throw new IOException("版本不存在：" + fromId);
        }
        // 目标重名 → 自动加 (1)…
        String target = base;
        int suffix = 1;
        while (Files.exists(versionsDir.resolve(target))) {
            target = base + " (" + suffix + ")";
            suffix++;
        }
        Path toDir = versionsDir.resolve(target);
        Files.move(fromDir, toDir);
        // 版本 JSON：改文件名 + id 字段（jar 字段指向旧 id 时一起改）
        Path oldJson = toDir.resolve(fromId + ".json");
        Path newJson = toDir.resolve(target + ".json");
        if (Files.isRegularFile(oldJson)) {
            String text = Files.readString(oldJson, StandardCharsets.UTF_8);
            com.google.gson.JsonObject obj = com.google.gson.JsonParser.parseString(text).getAsJsonObject();
            obj.addProperty("id", target);
            if (obj.has("jar") && obj.get("jar").isJsonPrimitive()
                    && fromId.equals(obj.get("jar").getAsString())) {
                obj.addProperty("jar", target);
            }
            String pretty = new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(obj);
            com.yjx.launcher.util.AtomicFile.writeString(newJson, pretty);
            Files.deleteIfExists(oldJson);
        }
        // 版本 jar 跟 id 同名
        Path oldJar = toDir.resolve(fromId + ".jar");
        if (Files.isRegularFile(oldJar)) {
            Files.move(oldJar, toDir.resolve(target + ".jar"));
        }
        return target;
    }

    /** 某个 MC 版本可用的 OptiFine 列表（BMCLAPI 镜像）。 */
    public List<OptiFineSource.Entry> listOptiFine(String mcVersion) throws IOException {
        return OptiFineSource.list(http, mcVersion);
    }

    /**
     * 下载 OptiFine 官方安装器到指定目录（目标已存在且完整时复用），返回本地 jar 路径。
     *
     * <p>新版 OptiFine（1.13+）的下载物就是 GUI 安装器，需要用户在弹出的安装器里点安装。</p>
     */
    public Path downloadOptiFineInstaller(OptiFineSource.Entry entry, Path targetDir) throws IOException {
        Files.createDirectories(targetDir);
        String name = entry.filename() != null && !entry.filename().isBlank()
                ? entry.filename()
                : "OptiFine_" + entry.mcVersion() + "_" + entry.type() + "_" + entry.patch() + ".jar";
        Path target = targetDir.resolve(name);
        if (Files.isRegularFile(target) && Files.size(target) > 1024 * 1024) {
            return target;
        }
        byte[] bytes = http.getBytes(OptiFineSource.downloadUrl(entry));
        if (bytes == null || bytes.length < 1024) {
            throw new IOException("OptiFine 安装器下载失败（响应为空）");
        }
        com.yjx.launcher.util.AtomicFile.write(target, bytes);
        return target;
    }

    /**
     * 安装加载器：先确保原版已装，再拉加载器 profile 与本版本合并安装。
     *
     * <p>Fabric 是纯下载合并；Forge / NeoForge 由 {@code ForgeInstaller} 运行官方
     * installer 得到 profile（installer 自己会下好 libraries），之后走同一套
     * 「合并 + 校验 + 落盘」流程。</p>
     *
     * @return 新的本地版本 id，例如 1.20.1-fabric-0.15.11 / 1.20.1-forge-47.2.0
     */
    public String installLoader(LoaderType type, String mcVersion, String loaderVersion, Listener listener)
            throws Exception {
        Listener cb = listener == null ? NOOP : listener;

        if (!isInstalled(mcVersion)) {
            cb.onStage("base", "先安装原版 " + mcVersion);
            install(mcVersion, cb);
        }

        cb.onStage("loader", "获取 " + type.displayName() + " " + loaderVersion + " 安装清单");
        VersionJson child = loaderService.fetchProfile(type, mcVersion, loaderVersion, cb::onStage);
        // 重名保护：目标 id 已存在（重复装同一个加载器版本）时自动加 (1)/(2)，
        // 但先复用：同 MC + 同加载器版本已经装过（例如重复导入同一个整合包）时
        // 直接返回已有版本，不再重复下载、也不再新建 "(1)" 版本。
        String baseId = child.id;
        if (isInstalled(baseId)) {
            cb.onStage("loader", "已存在 " + baseId + "，直接复用");
            return baseId;
        }
        String newId = baseId;
        int suffix = 1;
        while (isInstalled(newId)) {
            newId = baseId + " (" + suffix + ")";
            suffix++;
        }
        child.id = newId;

        Path jsonPath = paths.versionJson(newId);
        Files.createDirectories(jsonPath.getParent());
        // 加载器 profile 必须先落盘（installLocal 是从本地读 JSON 的），
        // 但下载失败/取消时要把这个刚写的 JSON 删掉：否则版本目录存在 → isInstalled 为 true，
        // 界面显示「已安装」，而加载器依赖/客户端 jar 其实没下完。
        com.yjx.launcher.util.AtomicFile.writeString(jsonPath, source.gson().toJson(child));

        try (Installer installer = new Installer(paths)) {
            // 登记当前安装器，否则加载器安装阶段的「取消」通知不到它
            // （installLoader 内部另建的 Installer 不经过 install()）
            activeInstaller = installer;
            installer.installLocal(newId, new Installer.Listener() {
                @Override
                public void onStage(String stage, String detail) {
                    cb.onStage(stage, detail);
                }

                @Override
                public void onProgress(int done, int total, String current) {
                    cb.onProgress(done, total, current);
                }
            });
        } catch (Exception | Error e) {
            // 只删自己刚写的 JSON，不动下载好的 libraries/assets（下次可续传）
            deleteVersionJsonQuietly(newId);
            throw e;
        } finally {
            activeInstaller = null;
        }
        return newId;
    }

    /** 安装失败后清掉版本 JSON，让 isInstalled 回到 false；已下载的 libraries/assets 保留供续传。 */
    private void deleteVersionJsonQuietly(String versionId) {
        try {
            Files.deleteIfExists(paths.versionJson(versionId));
        } catch (IOException e) {
            System.err.println("[install] 清理失败版本的 JSON 失败: "
                    + paths.versionJson(versionId) + " (" + e.getMessage() + ")");
        }
    }

    /** 已安装版本详情（含加载器归属），供 UI 折叠分组与打标签。 */
    public List<InstalledVersion> installedVersionDetails() throws IOException {
        List<InstalledVersion> out = new ArrayList<>();
        for (String id : installedVersions()) {
            out.add(parseInstalled(id));
        }
        out.sort((a, b) -> b.id().compareTo(a.id()));
        return out;
    }

    /**
     * PCL / HMCL 的版本目录命名：1.20.1-Fabric 0.15.11 / 26.3-Fabric 0.20.1 / 1.20.1-Forge 47.3.0
     */
    private static final java.util.regex.Pattern PCL_STYLE_ID =
            java.util.regex.Pattern.compile(
                    "^(.+?)-\\s*(Fabric|Forge|NeoForge|OptiFine|Quilt)\\s*[- ]?(.+)$",
                    java.util.regex.Pattern.CASE_INSENSITIVE);

    private static InstalledVersion parseInstalled(String id) {
        // 重复安装时启动器会加 " (1)" 之类的后缀，解析前先剥掉，避免污染版本号
        String base = id.replaceAll("\\s*\\(\\d+\\)$", "");
        // 本启动器自己的格式：1.20.1-fabric-0.15.11
        for (LoaderType t : LoaderType.values()) {
            String marker = "-" + t.idPrefix() + "-";
            int idx = base.indexOf(marker);
            if (idx > 0) {
                return new InstalledVersion(id, base.substring(0, idx), t,
                        base.substring(idx + marker.length()));
            }
        }
        // 其他启动器常见的格式：1.20.1-Fabric 0.15.11
        var m = PCL_STYLE_ID.matcher(base);
        if (m.matches()) {
            String loaderName = m.group(2);
            LoaderType type = null;
            for (LoaderType t : LoaderType.values()) {
                if (t.name().equalsIgnoreCase(loaderName)) {
                    type = t;
                    break;
                }
            }
            if (type != null) {
                return new InstalledVersion(id, m.group(1).trim(), type, m.group(3).trim());
            }
            // Quilt / OptiFine 之类暂不归入已知类型，按原版展示但不丢名字
        }
        return new InstalledVersion(id, id, null, null);
    }

    /**
     * 启动游戏（离线账号，兼容旧调用）。
     */
    public Process launch(Installer.Installed installed, String username, int maxMemoryMb) throws IOException {
        return launch(installed, AccountInfo.offline(username), maxMemoryMb);
    }

    public Process launch(Installer.Installed installed, AccountInfo account, int maxMemoryMb) throws IOException {
        return launch(installed, account, maxMemoryMb, null);
    }

    /** 设置面板的完整启动配置（JVM/GC/窗口/显卡/优先级）。 */
    public Process launch(Installer.Installed installed, AccountInfo account,
                          LaunchBuilder.LaunchOptions options) throws IOException {
        return launch(installed, account, options, null);
    }

    /**
     * 启动游戏：按版本 JSON 声明的 javaVersion.majorVersion 自动挑选合适的 JRE。
     * 本机没有满足要求的 JRE 时会**自动下载**一个 Temurin 到 ~/.nullpointer/jre/。
     */
    public Process launch(Installer.Installed installed, AccountInfo account, int maxMemoryMb,
                          Listener listener) throws IOException {
        return launch(installed, account, LaunchBuilder.LaunchOptions.forMemory(null, maxMemoryMb), listener);
    }

    /**
     * 启动游戏（完整配置版）：挑好 JRE 后回填 java.exe 路径与版本，
     * 再按 GC 档位 / 自定义参数组装命令行。
     *
     * <p>启动前会按配置写一次「高性能显卡」注册表；进程拉起后按配置设一次优先级，
     * 两者失败都只打日志、不影响启动。</p>
     */
    public Process launch(Installer.Installed installed, AccountInfo account,
                          LaunchBuilder.LaunchOptions options, Listener listener) throws IOException {
        Listener cb = listener == null ? NOOP : listener;
        LaunchBuilder.LaunchOptions resolved = resolveJavaOptions(installed, options, cb);

        LaunchBuilder builder = new LaunchBuilder(paths);

        // 启动前：把目标 java.exe 登记为「高性能」显卡（失败静默）
        if (resolved.highPerformanceGpu()) {
            LaunchBuilder.preferHighPerformanceGpu(resolved.javaPath());
        }

        Path gameDir = resolveGameDir(installed.versionId());
        List<String> command = builder.buildCommand(installed, account, resolved, gameDir);
        Process process = builder.launch(command, gameDir);

        // 启动后：按配置调整进程优先级（高 / 低才需要动手，中就是默认值）
        LaunchBuilder.applyProcessPriority(process.pid(), resolved.processPriority());
        return process;
    }

    /**
     * 挑好 JRE 并把 java.exe 路径 / 大版本回填到 options（真正启动与导出脚本共用）。
     *
     * <p>本机没有满足 {@code javaVersion.majorVersion} 的运行时，会与启动时一样
     * 自动下载一个 Temurin 到 {@code ~/.nullpointer/jre/}。</p>
     */
    private LaunchBuilder.LaunchOptions resolveJavaOptions(Installer.Installed installed,
                                                           LaunchBuilder.LaunchOptions options,
                                                           Listener cb) throws IOException {
        int required = installed.version().javaVersion == null
                ? -1
                : installed.version().javaVersion.majorVersion;

        JavaRuntimeResolver.JavaRuntime runtime = JavaRuntimeResolver.select(required);
        if (runtime == null) {
            if (required <= 0) {
                throw new IOException("无法确定该版本需要的 Java 版本，且本机没有可用的 Java");
            }
            cb.onStage("java", "本机缺少 Java " + required + "，正在自动下载…");
            try {
                Path javaExe = com.yjx.launcher.env.JreDownloader.download(required, (stage, done, total) -> {
                    cb.onStage("java", stage);
                    if (total > 0) {
                        cb.onProgress((int) Math.min(Integer.MAX_VALUE, done),
                                (int) Math.min(Integer.MAX_VALUE, total), "Java " + required + " 运行时");
                    }
                });
                runtime = new JavaRuntimeResolver.JavaRuntime(javaExe, required, "Temurin " + required + "（自动下载）");
            } catch (Exception e) {
                String available = availableRuntimes().stream()
                        .map(r -> "Java " + r.majorVersion())
                        .reduce((a, b) -> a + ", " + b)
                        .orElse("无");
                throw new IOException("该版本需要 Java " + required + "，本机只有 " + available
                        + "，自动下载也失败了：" + e.getMessage()
                        + "。可以手动装一个 Java " + required + " 后重试", e);
            }
        }

        LaunchBuilder.LaunchOptions resolved = options.withJava(
                runtime.javaExe().toString(), runtime.majorVersion());
        String gcWarning = LaunchBuilder.gcModeWarning(resolved.gcMode(), resolved.javaMajor());
        if (gcWarning != null) {
            System.out.println("[launch] GC 档位提示：" + gcWarning);
        }
        return resolved;
    }

    /**
     * 版本隔离（对齐 PCL 的行为）：
     * 加载器版本或有独立实例数据的版本，用 versions/&lt;id&gt;/ 作为游戏目录，
     * 从而使用该目录自己的 options.txt / saves / mods / config；
     * 纯原版沿用 .minecraft 根目录。
     *
     * <p>不这么做的话，启动 modded 版本会读到根目录的 options.txt（常见是英文），
     * 而且看不到玩家原有的存档与模组。</p>
     */
    private Path resolveGameDir(String versionId) {
        Path dir = paths.versionDir(versionId);
        boolean hasInstanceData = Files.isRegularFile(dir.resolve("options.txt"))
                || Files.isDirectory(dir.resolve("saves"))
                || Files.isDirectory(dir.resolve("mods"))
                || Files.isDirectory(dir.resolve("config"));
        boolean modded = parseInstalled(versionId).loaderType() != null;
        if (hasInstanceData || modded) {
            try {
                Files.createDirectories(dir);
            } catch (IOException ignored) {
                // 建不出来就退回根目录
                return paths.root();
            }
            return dir;
        }
        return paths.root();
    }

    /**
     * 启动一个<b>已安装</b>的版本：只做本地解析，不下载、不校验 SHA1。
     *
     * <p>「已安装版本直接启动」走这条快路径。之前的做法是每次都跑完整 install，
     * 会遍历数千个 assets 与依赖逐个算 SHA1，表现为「每次点启动都在下一堆东西」。</p>
     */
    public Process launchInstalled(String versionId, String username, int maxMemoryMb) throws Exception {
        return launchInstalled(versionId, AccountInfo.offline(username), maxMemoryMb);
    }

    /**
     * 启动一个<b>已安装</b>的版本：只做本地解析，不下载、不校验 SHA1。
     *
     * <p>「已安装版本直接启动」走这条快路径。之前的做法是每次都跑完整 install，
     * 会遍历数千个 assets 与依赖逐个算 SHA1，表现为「每次点启动都在下一堆东西」。</p>
     */
    public Process launchInstalled(String versionId, AccountInfo account, int maxMemoryMb) throws Exception {
        return launchInstalled(versionId, account, LaunchBuilder.LaunchOptions.forMemory(null, maxMemoryMb));
    }

    /**
     * 启动一个<b>已安装</b>的版本（设置面板完整配置版）。
     */
    public Process launchInstalled(String versionId, AccountInfo account,
                                   LaunchBuilder.LaunchOptions options) throws Exception {
        Installer.Installed installed = resolveInstalled(versionId);
        return launch(installed, account, options);
    }

    /**
     * 只组装「已安装版本」的完整启动命令，<b>不启动进程</b>（「导出启动脚本」用）。
     *
     * <p>解析路径与 {@link #launchInstalled} 完全一致：读版本 JSON、处理 inheritsFrom、
     * resolve 依赖、定位 client jar；再按 {@link #launch} 的方式挑 JRE、回填 java 路径与
     * 大版本，最后交给 {@link LaunchBuilder#buildCommand} 生成命令 —— 与真实启动逐字节一致。</p>
     *
     * @return 完整命令：java.exe + JVM 参数 + 主类 + 游戏参数
     */
    public List<String> buildInstalledCommand(String versionId, AccountInfo account,
                                              LaunchBuilder.LaunchOptions options) throws IOException {
        return buildInstalledCommand(versionId, account, options, NOOP);
    }

    /** 同 {@link #buildInstalledCommand(String, AccountInfo, LaunchBuilder.LaunchOptions)}，
     * 额外把「正在自动下载 Java」的进度交给 listener。 */
    public List<String> buildInstalledCommand(String versionId, AccountInfo account,
                                              LaunchBuilder.LaunchOptions options,
                                              Listener listener) throws IOException {
        Listener cb = listener == null ? NOOP : listener;
        Installer.Installed installed = resolveInstalled(versionId);
        LaunchBuilder.LaunchOptions resolved = resolveJavaOptions(installed, options, cb);
        return new LaunchBuilder(paths).buildCommand(installed, account, resolved,
                resolveGameDir(versionId));
    }

    /**
     * 把本地版本 JSON 解析成可启动的 {@link Installer.Installed}（不下载、不校验 SHA1）。
     * launchInstalled 与 buildInstalledCommand 共用，保证导出脚本和真实启动的
     * 依赖解析 / 合并 / natives 路径完全一致。
     */
    private Installer.Installed resolveInstalled(String versionId) throws IOException {
        Path jsonPath = paths.versionJson(versionId);
        if (!Files.isRegularFile(jsonPath)) {
            throw new IOException("未安装该版本: " + versionId);
        }
        VersionJson json = source.gson().fromJson(Files.readString(jsonPath), VersionJson.class);
        if (json == null) {
            throw new IOException("版本 JSON 解析失败: " + jsonPath);
        }

        // 未合并的加载器版本（例如从 PCL 目录导入的）先就地合并，不产生下载
        if (json.inheritsFrom != null) {
            Path parentPath = paths.versionJson(json.inheritsFrom);
            if (!Files.isRegularFile(parentPath)) {
                throw new IOException("父版本 " + json.inheritsFrom + " 未安装，无法启动");
            }
            VersionJson parent = source.gson().fromJson(Files.readString(parentPath), VersionJson.class);
            json = VersionMerger.merge(json, parent);
        }

        SystemEnvironment env = SystemEnvironment.detect();
        FeatureSet features = FeatureSet.defaults().set("has_custom_resolution", true);
        LibraryResolver.Resolved resolved = LibraryResolver.resolve(json, paths, env, features);

        List<Path> classpath = new ArrayList<>(resolved.classpath());
        Path clientJar = locateClientJar(versionId, json);
        classpath.add(clientJar);

        List<Path> missing = new ArrayList<>();
        for (Path p : classpath) {
            if (!Files.isRegularFile(p)) {
                missing.add(p);
            }
        }
        if (!missing.isEmpty()) {
            throw new IOException("缺少 " + missing.size() + " 个文件（如 " + missing.get(0).getFileName()
                    + "），请重新安装该版本");
        }

        return new Installer.Installed(versionId, json, clientJar, classpath,
                paths.natives(versionId), 0, 0);
    }

    /** 定位客户端 jar：优先本版本目录；加载器版本沿用父版本的 jar。 */
    private Path locateClientJar(String versionId, VersionJson json) {
        Path own = paths.versionJar(versionId);
        if (Files.isRegularFile(own)) {
            return own;
        }
        String owner = json.clientVersion;
        if (owner != null && !owner.isBlank() && !owner.equals(versionId)) {
            Path parentJar = paths.versionJar(owner);
            if (Files.isRegularFile(parentJar)) {
                return parentJar;
            }
        }
        return own;
    }

    /** 本机可用的 Java 运行时（供 UI 展示 / 诊断）。 */
    public List<JavaRuntimeResolver.JavaRuntime> availableRuntimes() {
        return JavaRuntimeResolver.scan();
    }

    /** 该版本要求的最低 Java 大版本；-1 表示未知。 */
    public static int requiredJavaOf(Installer.Installed installed) {
        return installed.version().javaVersion == null ? -1 : installed.version().javaVersion.majorVersion;
    }

    /** 该版本 JSON 声明的 Java 大版本（决定用哪个 JRE；当前环境未必满足）。 */
    public int requiredJavaMajor(String versionId) throws IOException {
        Path jsonPath = paths.versionJson(versionId);
        if (!Files.isRegularFile(jsonPath)) {
            return -1;
        }
        VersionJson json = source.gson().fromJson(Files.readString(jsonPath), VersionJson.class);
        // 照抄 launchInstalled 的判空：gson 遇到空/坏文件返回 null，不判空下一行就 NPE
        if (json == null) {
            throw new IOException("版本 JSON 解析失败: " + jsonPath);
        }
        return json.javaVersion == null ? -1 : json.javaVersion.majorVersion;
    }

    /** Modrinth 模组仓库（公开 API，无需账号）。 */
    public com.yjx.launcher.mod.ModrinthClient modrinth() {
        return new com.yjx.launcher.mod.ModrinthClient(http);
    }

    /** 某个版本的 mods 目录（版本隔离下就是 versions/&lt;id&gt;/mods）。 */
    public Path modsDir(String versionId) {
        return resolveGameDir(versionId).resolve("mods");
    }

    /**
     * 该版本实际作为游戏目录（{@code --gameDir}）的路径：版本隔离时是
     * {@code versions/<id>/}，纯原版是 .minecraft 根目录。
     *
     * <p>导出 launch.bat 时用它生成 {@code cd /d "<游戏目录>"}，保证相对路径
     * （存档 / mods / options.txt）与真实启动落在同一个目录。</p>
     */
    public Path gameDirOf(String versionId) {
        return resolveGameDir(versionId);
    }

    /**
     * 新下载版本的「默认简体中文」：给该版本实际游戏目录的 {@code options.txt}
     * 补上 {@code lang} 键（已有 lang 设置就不动，避免覆盖用户自己的选择）。
     *
     * <p>写进去之后第一次启动游戏就是中文，不会先弹语言选择界面。
     * 版本隔离下写 {@code versions/<id>/options.txt}，纯原版写 .minecraft 根目录。</p>
     *
     * @return true 表示已设置或本来就有；false 表示 IO 失败（不阻断安装流程）
     */
    public boolean ensureChineseLanguage(String versionId) {
        try {
            Path gameDir = gameDirOf(versionId);
            Files.createDirectories(gameDir);
            Path options = gameDir.resolve("options.txt");
            String langCode = chineseLangCode(versionId);
            String line = "lang:" + langCode;
            // 1.12 及以前的游戏按平台默认编码（中文 Windows 是 GBK）写 options.txt，
            // 用 UTF-8 硬读遇到中文（资源包名/服务器名）会 MalformedInputException；
            // 老版本用默认编码读写，新版本用 UTF-8
            java.nio.charset.Charset charset =
                    "zh_CN".equals(langCode) ? java.nio.charset.Charset.defaultCharset()
                            : StandardCharsets.UTF_8;
            if (Files.isRegularFile(options)) {
                List<String> lines = Files.readAllLines(options, charset);
                for (String existing : lines) {
                    if (existing.startsWith("lang:")) {
                        return true; // 用户已经设置过语言，不覆盖
                    }
                }
                lines.add(line);
                Files.write(options, lines, charset);
            } else {
                Files.write(options, List.of(line), charset);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** 1.13 起语言码是 {@code zh_cn}，更早是 {@code zh_CN}。 */
    private static String chineseLangCode(String versionId) {
        String id = versionId == null ? "" : versionId.strip();
        // 从版本名里找 "1.x"：1.12.2 / 1.20.1-Fabric 0.15.11 / 2b2t-1.12.2 都能判对；
        // 26.x 新版本号、快照、自定义名都按新版本处理（zh_cn）
        java.util.regex.Matcher matcher =
                java.util.regex.Pattern.compile("(?<!\\d)1\\.(\\d+)").matcher(id);
        if (matcher.find()) {
            try {
                int minor = Integer.parseInt(matcher.group(1));
                return minor < 13 ? "zh_CN" : "zh_cn";
            } catch (NumberFormatException ignored) {
                // 解析不出来就走默认
            }
        }
        return "zh_cn";
    }

    // ===== 微软正版账号 =====

    /** 微软登录器。client_id 来自用户自己注册的 Azure 公共客户端应用。 */
    public MicrosoftAuth microsoftAuth(String clientId) {
        return new MicrosoftAuth(http, clientId);
    }

    /** 本地保存的账号（没有则 null）。 */
    public AccountInfo savedAccount() {
        return AccountStore.toAccountInfo(AccountStore.load());
    }

    /** 本地保存的账号名字，界面直接显示用。 */
    public String savedAccountName() {
        AccountStore.StoredAccount a = AccountStore.load();
        return a == null ? null : a.name();
    }

    /**
     * 确保拿到可用的正版账号：必要时用 refresh_token 静默续期（不打扰用户）。
     *
     * @return 可用账号；null 表示从没登录过
     */
    public AccountInfo ensureMicrosoftAccount(String clientId) throws Exception {
        AccountStore.StoredAccount stored = AccountStore.load();
        if (stored == null) {
            return null;
        }
        if (stored.refreshToken() == null || stored.refreshToken().isBlank()) {
            return AccountStore.toAccountInfo(stored);
        }
        // Minecraft 令牌 24 小时有效，超过 12 小时就保守续期一次
        long age = System.currentTimeMillis() - stored.acquiredAtMillis();
        if (age < 12 * 3600_000L) {
            return AccountStore.toAccountInfo(stored);
        }
        MicrosoftAuth auth = new MicrosoftAuth(http, clientId);
        MicrosoftToken refreshed = auth.refresh(stored.refreshToken());
        MinecraftSession session = auth.loginToMinecraft(refreshed);
        AccountStore.save(AccountStore.fromSession(session));
        return AccountInfo.microsoft(session);
    }

    /** 设备码授权完成后收尾：换 MC 令牌、取档案、落盘。 */
    public AccountInfo completeMicrosoftLogin(String clientId, MicrosoftToken msToken) throws Exception {
        MicrosoftAuth auth = new MicrosoftAuth(http, clientId);
        MinecraftSession session = auth.loginToMinecraft(msToken);
        AccountStore.save(AccountStore.fromSession(session));
        return AccountInfo.microsoft(session);
    }

    /** 登出，清除本地账号。 */
    public void logout() {
        AccountStore.clear();
    }

    @Override
    public void close() {
        // HttpClient 无需显式关闭
    }
}
