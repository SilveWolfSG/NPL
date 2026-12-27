package com.yjx.launcher;

import com.yjx.launcher.auth.AccountInfo;
import com.yjx.launcher.auth.AccountLocks;
import com.yjx.launcher.auth.AccountStore;
import com.yjx.launcher.auth.AccountStoreException;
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
import com.yjx.launcher.model.Library;
import com.yjx.launcher.model.VersionJson;
import com.yjx.launcher.model.VersionManifest;
import com.yjx.launcher.net.Downloader;
import com.yjx.launcher.net.Http;
import com.yjx.launcher.net.MojangSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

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

    /**
     * 同一个游戏目录（root）跨 LauncherService 实例共享的安装 / 启动互斥与状态。
     * 切换游戏目录会重建 LauncherService，但同一个 root 上仍只能有一个安装 / 一个游戏进程。
     */
    private static final class RootLocks {
        final ReentrantLock installLock = new ReentrantLock();
        final ReentrantLock launchLock = new ReentrantLock();
        final AtomicReference<Process> activeGame = new AtomicReference<>();
        final java.util.Set<Installer> activeInstallers = ConcurrentHashMap.newKeySet();
        final java.util.Set<com.yjx.launcher.modpack.ModpackInstaller> activeModpacks =
                ConcurrentHashMap.newKeySet();
        /** 正在取加载器 profile / 跑官方 installer 的 LoaderService 取消钩子（跨实例共享）。 */
        final java.util.Set<Runnable> loaderCancels = ConcurrentHashMap.newKeySet();
        /** 顶层安装是否被用户取消：覆盖安装器还没创建出来的阶段（拉清单 / 取加载器 profile）。 */
        volatile boolean cancelRequested;
        /** 快路径 SHA1 轮转校验的起始下标（每次启动往后挪，保证大实例最终都能被校验到）。 */
        final AtomicInteger verifyCursor = new AtomicInteger();
    }

    private static final ConcurrentHashMap<Path, RootLocks> ROOT_LOCKS = new ConcurrentHashMap<>();

    /** 快路径 SHA1 校验预算：client jar 每次必验；其余文件按轮转游标每次最多验这么多。 */
    private static final int FAST_SHA1_MAX_FILES = 128;
    private static final long FAST_SHA1_MAX_BYTES = 160L * 1024 * 1024;

    private final RootLocks locks;
    /** close() 之后不再接受新的安装 / 启动请求；在跑的安装会被取消。 */
    private volatile boolean closed;

    public LauncherService(Path root) {
        this.paths = new LauncherPaths(root);
        this.locks = ROOT_LOCKS.computeIfAbsent(this.paths.root(), p -> new RootLocks());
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

    /**
     * 取消当前安装/下载；没有在跑的任务时是空操作。
     *
     * <p>不拿 installLock：cancelInstall() 会在 JavaFX 线程上被调用，不能等后台正在跑的
     * 安装释放锁（那会把界面卡死）。只读线程安全的 active 集合 + volatile 标志。</p>
     */
    public void cancelInstall() {
        RootLocks lock = locks;
        lock.cancelRequested = true;
        for (Installer installer : lock.activeInstallers) {
            try {
                installer.cancel();
            } catch (RuntimeException ignored) {
                // 取消失败不阻断其它安装器的取消
            }
        }
        for (com.yjx.launcher.modpack.ModpackInstaller modpack : lock.activeModpacks) {
            try {
                modpack.cancel();
            } catch (RuntimeException ignored) {
                // 同上
            }
        }
        for (Runnable cancel : lock.loaderCancels) {
            try {
                cancel.run();
            } catch (RuntimeException ignored) {
                // 同上
            }
        }
        // Forge / NeoForge 是外部 installer 进程，不属于 Installer，要单独停
        loaderService.cancel();
    }

    private void ensureOpen() throws IOException {
        if (closed) {
            throw new IOException("启动器服务已关闭");
        }
    }

    /**
     * 取得当前游戏目录的安装互斥锁。顶层调用会重置取消标志；同一线程的嵌套调用
     * （installLoader → install、整合包 → installLoader）重入且不重置标志。
     * 用 tryLock 不阻塞等待：已有安装在跑时立刻给出明确错误，避免后台线程排队后
     * 用户点了取消却还继续执行下一个安装。
     */
    private void acquireInstallLock() throws IOException {
        ensureOpen();
        RootLocks lock = locks;
        boolean topLevel = !lock.installLock.isHeldByCurrentThread();
        if (!lock.installLock.tryLock()) {
            throw new IOException("已有安装任务正在进行，请等待完成或先取消");
        }
        if (topLevel) {
            lock.cancelRequested = false;
        }
    }

    private void checkInstallCancelled() throws InterruptedException {
        if (closed) {
            throw new InterruptedException("启动器已关闭，安装已取消");
        }
        if (locks.cancelRequested) {
            throw new InterruptedException("安装已取消");
        }
    }

    private static Installer.Listener adapt(Listener listener) {
        Listener cb = listener == null ? NOOP : listener;
        return new Installer.Listener() {
            @Override
            public void onStage(String stage, String detail) {
                cb.onStage(stage, detail);
            }

            @Override
            public void onProgress(int done, int total, String current) {
                cb.onProgress(done, total, current);
            }
        };
    }

    /** 安装（下载）指定版本；本地已有该版本（含加载器版本）时直接走本地 JSON。 */
    public Installer.Installed install(String versionId, Listener listener) throws Exception {
        acquireInstallLock();
        try {
            Listener cb = listener == null ? NOOP : listener;
            Installer installer = new Installer(paths);
            locks.activeInstallers.add(installer);
            try {
                // cancelInstall() 可能刚好落在「登记之前」：登记后补检查一次，别漏取消
                if (locks.cancelRequested) {
                    installer.cancel();
                }
                checkInstallCancelled();
                if (isInstalled(versionId)) {
                    return installer.installLocal(versionId, adapt(cb));
                }
                return installer.install(versionId, adapt(cb));
            } finally {
                locks.activeInstallers.remove(installer);
                installer.close();
            }
        } finally {
            locks.installLock.unlock();
        }
    }

    /** 安装整合包（.mrpack）；内部登记安装器，让 {@link #cancelInstall()} 能停它。 */
    public String installModpack(Path file, Listener listener) throws Exception {
        acquireInstallLock();
        try {
            com.yjx.launcher.modpack.ModpackInstaller installer =
                    new com.yjx.launcher.modpack.ModpackInstaller(this);
            locks.activeModpacks.add(installer);
            try {
                if (locks.cancelRequested) {
                    installer.cancel();
                }
                return installer.installMrpack(file, listener);
            } finally {
                locks.activeModpacks.remove(installer);
            }
        } finally {
            locks.installLock.unlock();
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
        // 同一目录的加载器安装串行化：id 检查（已存在 → 复用 / 追加 (1)）与写 JSON 是
        // check-then-act，并发两个同版本安装会都通过检查并互相覆盖。嵌套调用 install() 重入。
        acquireInstallLock();
        try {
            Listener cb = listener == null ? NOOP : listener;
            checkInstallCancelled();

            if (!isInstalled(mcVersion)) {
                cb.onStage("base", "先安装原版 " + mcVersion);
                install(mcVersion, cb);
                checkInstallCancelled();
            }

            cb.onStage("loader", "获取 " + type.displayName() + " " + loaderVersion + " 安装清单");
            VersionJson child;
            Runnable loaderCancel = loaderService::cancel;
            locks.loaderCancels.add(loaderCancel);
            try {
                // 登记取消钩子后再查一次：cancelInstall() 发生在钩子登记之前时也能在这里停下
                checkInstallCancelled();
                child = loaderService.fetchProfile(type, mcVersion, loaderVersion, cb::onStage);
            } finally {
                locks.loaderCancels.remove(loaderCancel);
            }
            // 拉取清单（Fabric 纯下载 / Forge 跑 installer）阶段用户可能已经点了取消：
            // 此时安装器还没创建，靠 root 级 cancelRequested 在返回后立刻停下
            checkInstallCancelled();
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

            Installer installer = null;
            try {
                checkInstallCancelled();
                installer = new Installer(paths);
                locks.activeInstallers.add(installer);
                // 登记之后补检查：cancelInstall() 可能落在「检查通过」与「登记」之间
                if (locks.cancelRequested) {
                    installer.cancel();
                }
                installer.installLocal(newId, adapt(cb));
            } catch (Exception | Error e) {
                // 只删自己刚写的 JSON，不动下载好的 libraries/assets（下次可续传）
                deleteVersionJsonQuietly(newId);
                throw e;
            } finally {
                if (installer != null) {
                    locks.activeInstallers.remove(installer);
                    installer.close();
                }
            }
            return newId;
        } finally {
            locks.installLock.unlock();
        }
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
        acquireLaunchLock();
        try {
            return launchInternal(installed, account, options, listener);
        } finally {
            locks.launchLock.unlock();
        }
    }

    /**
     * 启动互斥 + 单飞：同一游戏目录同时只允许一个启动流程，且已有游戏进程活着时
     * 拒绝再开第二个实例。不阻塞等待（tryLock），避免后台线程排队后重复拉起。
     * launch() 与 launchInstalled() 共用；acquire 成功后由调用方在 finally 解锁。
     */
    private void acquireLaunchLock() throws IOException {
        ensureOpen();
        RootLocks lock = locks;
        if (!lock.launchLock.tryLock()) {
            throw new IOException("上一次启动还在进行中，请稍候再试");
        }
        Process running = lock.activeGame.get();
        if (running != null) {
            if (running.isAlive()) {
                lock.launchLock.unlock();
                throw new IOException("游戏正在运行中（pid=" + running.pid() + "），请先退出游戏再启动新实例");
            }
            // 上一局已经退出但 onExit 回调还没跑到：顺手清掉旧引用
            lock.activeGame.compareAndSet(running, null);
        }
    }

    /** 组装命令行并拉起进程（调用方必须已持有 launchLock）。 */
    private Process launchInternal(Installer.Installed installed, AccountInfo account,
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
        // 登记当前游戏进程：进程活着期间拒绝重复启动；退出后由 onExit 自动释放
        // （compareAndSet 保证旧进程晚到的回调不会清掉下一局刚登记的新进程）。
        locks.activeGame.set(process);
        try {
            process.onExit().whenComplete((exited, error) ->
                    locks.activeGame.compareAndSet(process, null));
        } catch (RuntimeException ignored) {
            // 注册失败也不影响启动；下次启动时发现进程已退出会自行清理旧引用
        }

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
        // 整个「解析 → 必要时自动补全 → 拉起进程」都在 launchLock 内：并发/双击
        // 只会有一个启动流程成功，第二个立刻收到明确错误，不会拉起第二个游戏进程
        acquireLaunchLock();
        try {
            Installer.Installed installed = resolveInstalledWithRepair(versionId, NOOP);
            return launchInternal(installed, account, options, NOOP);
        } finally {
            locks.launchLock.unlock();
        }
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
        ensureOpen();
        Listener cb = listener == null ? NOOP : listener;
        Installer.Installed installed = resolveInstalledWithRepair(versionId, cb);
        LaunchBuilder.LaunchOptions resolved = resolveJavaOptions(installed, options, cb);
        return new LaunchBuilder(paths).buildCommand(installed, account, resolved,
                resolveGameDir(versionId));
    }

    /** 快路径校验期望的文件大小 / SHA1（来自版本 JSON 的 downloads.client 或下载任务）。 */
    private record ExpectedFile(Path path, String sha1, long size) {
    }

    /**
     * 快路径发现文件缺失 / 损坏：由启动 / 导出脚本入口捕获并回退到 Installer
     * 的完整校验补全（按 SHA1 检查所有库、client、assets 并重下不合规文件）。
     */
    private static final class IntegrityException extends IOException {
        IntegrityException(String message) {
            super(message);
        }
    }

    /**
     * 把本地版本 JSON 解析成可启动的 {@link Installer.Installed}。
     *
     * <p>快路径不做完整的 assets 全量 SHA1（几千个文件太慢），但也不只是「文件存在」：
     * 1）所有 classpath 库、natives 分类器 jar、client jar 必须存在、非空，有期望大小的
     *    还必须大小一致（截断文件直接识别）；2）client jar 每次启动都校验 SHA1；
     * 3）其余有 SHA1 的库按轮转游标做有上限的校验（每次最多 128 个文件 / 160MB），
     *    大实例分多次启动轮转覆盖。任何不合规抛 {@link IntegrityException}，由调用方
     *    回退 Installer 完整校验补全。</p>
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
        // 旧版落盘的已合并 JSON 没有 clientVersion：按 downloads.client.sha1 找回
        // 真正的原版版本 id，回填内存并原子写回磁盘（写回失败不影响本次启动）
        VersionMerger.backfillClientVersion(paths, versionId, json);

        SystemEnvironment env = SystemEnvironment.detect();
        FeatureSet features = FeatureSet.defaults().set("has_custom_resolution", true);
        LibraryResolver.Resolved resolved = LibraryResolver.resolve(json, paths, env, features);

        List<Path> classpath = new ArrayList<>(resolved.classpath());
        Path clientJar = VersionMerger.locateClientJar(paths, versionId, json);
        classpath.add(clientJar);

        Map<Path, ExpectedFile> expected = new LinkedHashMap<>();
        Library.Artifact clientArt = json.downloads == null ? null : json.downloads.client;
        if (clientArt != null) {
            expected.put(normalize(clientJar), new ExpectedFile(clientJar, clientArt.sha1, clientArt.size));
        }
        for (Downloader.Task task : resolved.downloads()) {
            expected.putIfAbsent(normalize(task.target()),
                    new ExpectedFile(task.target(), task.sha1(), task.size()));
        }

        // 要检查的文件：classpath 全部条目 + natives 分类器 jar（不在 classpath 里但也必须已下载）
        LinkedHashSet<Path> toCheck = new LinkedHashSet<>(classpath);
        for (Downloader.Task task : resolved.downloads()) {
            toCheck.add(task.target());
        }

        List<String> missing = new ArrayList<>();
        List<String> damaged = new ArrayList<>();
        for (Path p : toCheck) {
            ExpectedFile exp = expected.get(normalize(p));
            String name = p.getFileName() == null ? p.toString() : p.getFileName().toString();
            if (!Files.isRegularFile(p)) {
                missing.add(name);
                continue;
            }
            long actual;
            try {
                actual = Files.size(p);
            } catch (IOException e) {
                missing.add(name);
                continue;
            }
            if (actual <= 0) {
                damaged.add(name + "（空文件）");
                continue;
            }
            if (exp != null && exp.size() > 0 && actual != exp.size()) {
                damaged.add(name + "（大小不符：期望 " + exp.size() + " 字节，实际 " + actual + " 字节）");
            }
        }
        if (!missing.isEmpty()) {
            throw new IntegrityException("缺少 " + missing.size() + " 个文件（如 " + missing.get(0)
                    + "），请重新安装该版本");
        }
        if (!damaged.isEmpty()) {
            throw new IntegrityException("检测到 " + damaged.size() + " 个损坏的文件（如 "
                    + damaged.get(0) + "），请重新安装或补全该版本");
        }
        if (!resolved.natives().isEmpty() && !Files.isDirectory(paths.natives(versionId))) {
            throw new IntegrityException("缺少 natives 解压目录（" + paths.natives(versionId).getFileName()
                    + "），请重新安装或补全该版本");
        }

        // 有 SHA1 期望的文件：client jar 每次必验；其余按轮转游标做有预算校验
        List<ExpectedFile> hashable = new ArrayList<>();
        for (Path p : toCheck) {
            ExpectedFile exp = expected.get(normalize(p));
            if (exp != null && exp.sha1() != null && !exp.sha1().isBlank()) {
                hashable.add(new ExpectedFile(p, exp.sha1().trim(), exp.size()));
            }
        }
        String badHash = verifySha1Bounded(hashable, normalize(clientJar));
        if (badHash != null) {
            throw new IntegrityException("检测到文件 SHA1 不符（如 " + badHash
                    + "），请重新安装或补全该版本");
        }

        return new Installer.Installed(versionId, json, clientJar, classpath,
                paths.natives(versionId), 0, 0);
    }

    private static Path normalize(Path path) {
        return path.toAbsolutePath().normalize();
    }

    /** 有 SHA1 期望的文件的轮转校验：client jar 每次必验，其余受文件数 / 字节预算限制。 */
    private String verifySha1Bounded(List<ExpectedFile> hashable, Path clientKey) {
        if (hashable.isEmpty()) {
            return null;
        }
        ExpectedFile client = null;
        List<ExpectedFile> rest = new ArrayList<>();
        for (ExpectedFile f : hashable) {
            if (client == null && normalize(f.path()).equals(clientKey)) {
                client = f;
            } else {
                rest.add(f);
            }
        }
        if (client != null) {
            String bad = sha1Mismatch(client);
            if (bad != null) {
                return bad;
            }
        }
        if (rest.isEmpty()) {
            return null;
        }
        int n = rest.size();
        int start = Math.floorMod(locks.verifyCursor.get(), n);
        int i = 0;
        int files = 0;
        long bytes = 0;
        for (; i < n; i++) {
            ExpectedFile f = rest.get((start + i) % n);
            long size;
            try {
                size = Files.size(f.path());
            } catch (IOException e) {
                return f.path().getFileName().toString() + "，读取失败";
            }
            if (files >= FAST_SHA1_MAX_FILES) {
                break;
            }
            // 至少校验一个（哪怕单个超大文件超过预算），避免大 jar 永远轮不到
            if (files > 0 && bytes + size > FAST_SHA1_MAX_BYTES) {
                break;
            }
            String bad = sha1Mismatch(f);
            if (bad != null) {
                return bad;
            }
            files++;
            bytes += size;
        }
        // 下一次从这次没验到的第一个文件开始，保证大实例分多次启动也能轮完
        locks.verifyCursor.set((start + i) % n);
        return null;
    }

    private static String sha1Mismatch(ExpectedFile f) {
        try {
            String actual = Downloader.sha1Of(f.path());
            if (f.sha1().equalsIgnoreCase(actual)) {
                return null;
            }
            return f.path().getFileName().toString() + "，SHA1 不符";
        } catch (IOException e) {
            return f.path().getFileName().toString() + "，读取失败";
        }
    }

    /**
     * 快路径通过就直接返回；发现文件缺失/损坏则回退 Installer.installLocal 做完整
     * SHA1 校验与补全（缺什么/坏什么重下什么），再重新解析一次。
     */
    private Installer.Installed resolveInstalledWithRepair(String versionId, Listener cb) throws IOException {
        try {
            return resolveInstalled(versionId);
        } catch (IntegrityException e) {
            Listener out = cb == null ? NOOP : cb;
            out.onStage("repair", "检测到文件缺失或损坏，正在校验并补全：" + e.getMessage());
            repairInstalled(versionId, out);
            return resolveInstalled(versionId);
        }
    }

    /** 用 Installer 的完整本地安装流程补全：SHA1 校验所有依赖、client、assets，并重解压 natives。 */
    private void repairInstalled(String versionId, Listener cb) throws IOException {
        acquireInstallLock();
        try {
            Installer installer = new Installer(paths);
            locks.activeInstallers.add(installer);
            try {
                if (locks.cancelRequested) {
                    installer.cancel();
                }
                installer.installLocal(versionId, adapt(cb));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("补全文件已取消", e);
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("自动补全文件失败: " + e.getMessage(), e);
            } finally {
                locks.activeInstallers.remove(installer);
                installer.close();
            }
        } finally {
            locks.installLock.unlock();
        }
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

    /**
     * 账号续期的全局互斥锁（包住 ensureMicrosoftAccount 的「读 → 判断 → 刷新 → 写回」）。
     *
     * <p>account.json 全 JVM 只有一份（~/.nullpointer），而续期可能同时被启动游戏（worker 线程）
     * 和披风对话框（自己的后台线程）触发。没有互斥时两边会拿同一个 refresh_token 并发去换新令牌
     * （refresh_token 轮换后旧的可能失效），旧续期晚到一步还可能把新登录的账号覆盖掉。这里用
     * 类级锁把续期串行化：后到的线程直接读到前一次刚写回的新令牌，不会重复刷新；多个
     * LauncherService 实例（切换游戏目录会重建）也共用这一把锁。</p>
     *
     * <p>登录完成与登出不拿这把锁：它们可能要等网络，而登录对话框的收尾不应被旧账号的慢续期
     * 堵住，界面线程上的退出登录也不能等网络。它们与续期通过下面的代次校验在落盘阶段串行。</p>
     */
    private static final Object ACCOUNT_LOCK = new Object();

    /**
     * 账号代次锁：保护 {@link #accountEpoch} / {@link #accountLoginGeneration}，并串行化所有
     * 账号文件写入（续期写回、登录落盘、登出删除）。
     *
     * <p><b>logout() 不拿 {@link #ACCOUNT_LOCK}</b>：退出登录在 JavaFX 线程上调用，不能让它等后台
     * 正在进行的网络续期（慢网络下会卡住界面）。登出递增 {@link #accountEpoch} 并清文件；新登录
     * 落盘后递增 {@link #accountLoginGeneration}。续期 / 登录只在各自开始时记下的代次都没变时
     * 才写回（检查和写入在同一把锁里，与登出 / 新登录落盘互斥），所以「续期期间点了退出登录」
     * 或「旧续期还在跑时登录了新账号」时，旧结果都会被丢弃，不会覆盖新账号或把已登出的账号写回。</p>
     */
    private static final Object EPOCH_LOCK = new Object();
    /** 每次登出递增；续期 / 登录开始时记下，写回前比对。 */
    private static long accountEpoch;
    /** 每次新登录落盘成功递增；开始得更早的续期 / 登录不能再用旧结果覆盖新账号。 */
    private static long accountLoginGeneration;

    /** 一次续期 / 登录开始时记下的账号代次。 */
    private record AccountVersion(long epoch, long loginGeneration) {
    }

    /** 微软登录器。client_id 来自用户自己注册的 Azure 公共客户端应用。 */
    public MicrosoftAuth microsoftAuth(String clientId) {
        return new MicrosoftAuth(http, clientId);
    }

    /** 本地保存的账号及加载 / 迁移失败原因（MISSING 表示还没登录过，不是错误）。 */
    public AccountStore.LoadResult loadSavedAccount() {
        return AccountStore.load();
    }

    /**
     * 旧版账号目录里是否还留有明文账号副本的提醒；没有残留返回 null。
     * 只检查旧文件是否存在，不读取其内容，也不改动文件。
     */
    public String legacyAccountWarning() {
        return AccountStore.legacyPlaintextWarning();
    }

    /** 本地保存的账号（没有或读取失败则 null；需要失败原因时用 {@link #loadSavedAccount()}）。 */
    public AccountInfo savedAccount() {
        return AccountStore.toAccountInfo(AccountStore.load().account());
    }

    /** 本地保存的账号名字，界面直接显示用。 */
    public String savedAccountName() {
        AccountStore.StoredAccount a = AccountStore.load().account();
        return a == null ? null : a.name();
    }

    /**
     * 测试钩子：替换本实例账号流程底层使用的 HttpClient（包内可见，正式运行不会调用）。
     * 账号流程里的 MicrosoftAuth 都通过本实例的 {@link #http} 发请求，替换后全部走给定实现，
     * 测试不会访问真实网络。
     */
    void useHttpClientForTests(java.net.http.HttpClient client) {
        try {
            java.lang.reflect.Field field = Http.class.getDeclaredField("client");
            field.setAccessible(true);
            field.set(http, java.util.Objects.requireNonNull(client, "client"));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("无法安装测试用 HttpClient", e);
        }
    }

    /**
     * 确保拿到可用的正版账号：必要时用 refresh_token 静默续期（不打扰用户）。
     *
     * <p>单飞：整段流程在 {@link #ACCOUNT_LOCK} 内，并发调用只会刷新一次；后到的线程重新读盘，
     * 看到刚写回的新令牌（acquiredAt 是刚才）就直接返回。登录完成 / 登出不拿这把锁，
     * 而是通过 {@link #EPOCH_LOCK} 下的代次校验在落盘阶段与续期串行，不会出现旧续期覆盖新登录、
     * 或续期把已登出的账号又写回去。</p>
     *
     * <p>跨进程：真正需要刷新时才拿独立的刷新锁（{@code account-refresh.lock}），网络请求期间
     * 一直持有它，避免两个进程同时拿同一份会轮换的 refresh_token 去续期；拿到后先重新读盘，
     * 其它进程可能已经续期完、退出登录或换了账号。读盘 / 比较修订 / 写回都在短暂的状态锁
     * （{@code account.lock}）内完成，网络请求不持状态锁，所以别的进程仍能正常退出或登录。
     * 写回时还会核对账号修订没有变化，退出或换号后旧刷新既不会写盘也不会把旧账号交给调用方。</p>
     *
     * @return 可用账号；null 表示从没登录过、期间已登出，或没有可用凭据
     * @throws AccountStoreException 账号文件读取 / 解密失败，或刷新成功后凭据保存失败
     * @throws MicrosoftAuth.AuthException 续期被微软拒绝（授权失效 / client_id 配置 / 网络等）
     */
    public AccountInfo ensureMicrosoftAccount(String clientId) throws Exception {
        synchronized (ACCOUNT_LOCK) {
            AccountRead read = readAccountState();
            AccountVersion version = read.version();
            AccountStore.AccountSnapshot snapshot = read.snapshot();
            AccountStore.StoredAccount stored = snapshot.account();
            if (stored == null) {
                if (snapshot.status() == AccountStore.LoadStatus.MISSING) {
                    return null;
                }
                throw new AccountStoreException(AccountStoreException.Reason.READ_FAILED,
                        snapshot.result().message() == null ? "读取已保存的正版账号失败，请重新登录"
                                : snapshot.result().message());
            }
            if (!needsRefresh(stored)) {
                // 读盘期间用户刚好退出登录 / 换了账号：不能再把旧账号交出去
                return accountFromRead(read, stored);
            }

            // 需要刷新：拿跨进程刷新锁，网络请求期间一直持有；拿到后重新读盘再判断
            try (AccountLocks.Lease ignored = acquireRefreshLease()) {
                read = readAccountState();
                version = read.version();
                snapshot = read.snapshot();
                stored = snapshot.account();
                if (stored == null) {
                    if (snapshot.status() == AccountStore.LoadStatus.MISSING) {
                        return null;
                    }
                    throw new AccountStoreException(AccountStoreException.Reason.READ_FAILED,
                            snapshot.result().message() == null ? "读取已保存的正版账号失败，请重新登录"
                                    : snapshot.result().message());
                }
                if (!needsRefresh(stored)) {
                    // 别的进程可能刚刚续期完，或者已换成了新鲜账号 / 不能续期的账号
                    return accountFromRead(read, stored);
                }

                final AccountVersion baseVersion = version;
                final String expectedRevision = snapshot.revision();
                final String expectedLogoutRevision = snapshot.logoutRevision();
                final AccountStore.StoredAccount base = stored;
                MicrosoftAuth auth = new MicrosoftAuth(http, clientId);
                MicrosoftToken refreshed;
                try {
                    refreshed = auth.refresh(base.refreshToken());
                } catch (Exception e) {
                    // 续期失败前账号已经被登出 / 换了新账号：旧账号的错误不该再报给调用方
                    if (accountChangedSince(baseVersion, expectedRevision, expectedLogoutRevision)) {
                        return accountAfterChange();
                    }
                    throw e;
                }
                MinecraftSession session;
                try {
                    session = auth.loginToMinecraft(refreshed);
                } catch (Exception e) {
                    // refresh_token 已被微软轮换：后续换取 MC 令牌失败时，先把新的 refresh_token 落盘，
                    // 否则旧 refresh_token 可能失效，下次启动就只能重新登录了。保存失败不掩盖原始异常。
                    String rotated = refreshed.refreshToken();
                    boolean supplemented = false;
                    if (rotated != null && !rotated.isBlank() && !rotated.equals(base.refreshToken())) {
                        try {
                            supplemented = saveRefreshUnlessStale(baseVersion, expectedRevision, expectedLogoutRevision,
                                    new AccountStore.StoredAccount(base.type(), base.name(),
                                            base.uuid(), base.accessToken(), rotated, base.xuid(),
                                            base.acquiredAtMillis()));
                        } catch (Exception saveError) {
                            e.addSuppressed(saveError);
                        }
                    }
                    if (!supplemented && accountChangedSince(baseVersion, expectedRevision, expectedLogoutRevision)) {
                        // 续期期间别的线程 / 进程退出或换了账号，补保存已丢弃：返回当前磁盘上的权威账号。
                        // 补保存成功时磁盘修订变化来自我们自己这一次写入，不算外部变更，仍抛出原来的失败。
                        return accountAfterChange();
                    }
                    throw e;
                }
                try {
                    if (!saveRefreshUnlessStale(baseVersion, expectedRevision, expectedLogoutRevision,
                            AccountStore.fromSession(session))) {
                        // 续期期间账号被退出 / 换号（进程内或跨进程）：返回当前磁盘上的权威账号
                        return accountAfterChange();
                    }
                } catch (AccountStoreException e) {
                    // refresh_token 已经被微软轮换，这次没保存成功的话旧值可能已失效，必须明确告知
                    throw new AccountStoreException(e.reason(),
                            "刷新后的凭据未能保存，可能需要重新登录：" + e.getMessage(), e);
                }
                return AccountInfo.microsoft(session);
            }
        }
    }

    /** 是否需要用 refresh_token 向微软续期。Minecraft 令牌 24 小时有效，超过 12 小时就保守续期一次。 */
    private static boolean needsRefresh(AccountStore.StoredAccount stored) {
        boolean hasAccess = stored.accessToken() != null && !stored.accessToken().isBlank();
        boolean hasRefresh = stored.refreshToken() != null && !stored.refreshToken().isBlank();
        if (!hasRefresh) {
            // 没有 refresh_token 也没法续期：有 access_token 就先用着，否则交给上层当未登录处理
            return false;
        }
        long age = System.currentTimeMillis() - stored.acquiredAtMillis();
        return !(hasAccess && age < 12 * 3600_000L);
    }

    /** 读取后不需要刷新时的返回：有可用 access_token 就返回当前账号，否则 null；期间账号变了就按磁盘为准。 */
    private static AccountInfo accountFromRead(AccountRead read, AccountStore.StoredAccount stored) {
        boolean hasAccess = stored.accessToken() != null && !stored.accessToken().isBlank();
        if (!hasAccess) {
            return null;
        }
        return sameVersion(read.version()) ? AccountStore.toAccountInfo(stored) : accountAfterChange();
    }

    /** 拿跨进程刷新锁；拿不到时给出可读原因，不泄漏任何凭据。 */
    private static AccountLocks.Lease acquireRefreshLease() throws AccountStoreException {
        try {
            return AccountLocks.acquireRefresh();
        } catch (IOException | RuntimeException e) {
            throw new AccountStoreException(AccountStoreException.Reason.WRITE_FAILED,
                    "无法获取账号刷新锁，本次未执行令牌续期（请检查配置目录权限，或稍后重试）", e);
        }
    }

    /** 一次账号读取：进程内代次与磁盘快照在同一把 {@link #EPOCH_LOCK} 下取得，两者对应同一时刻。 */
    private record AccountRead(AccountVersion version, AccountStore.AccountSnapshot snapshot) {
    }

    private static AccountRead readAccountState() {
        synchronized (EPOCH_LOCK) {
            return new AccountRead(new AccountVersion(accountEpoch, accountLoginGeneration),
                    AccountStore.loadSnapshot());
        }
    }

    private static boolean sameVersion(AccountVersion version) {
        synchronized (EPOCH_LOCK) {
            return accountEpoch == version.epoch && accountLoginGeneration == version.loginGeneration;
        }
    }

    /**
     * 从开始操作到现在，账号是否已经变了：进程内登出 / 新登录落盘会递增代次；别的进程登出、换号、
     * 续期写回或迁移都会让磁盘上的账号修订值或跨进程退出标识变化（原本没有账号时退出标识也会变）。
     * 两个检查都在 {@link #EPOCH_LOCK} 内完成。
     */
    private static boolean accountChangedSince(AccountVersion version, String expectedRevision,
                                               String expectedLogoutRevision) {
        synchronized (EPOCH_LOCK) {
            if (accountEpoch != version.epoch || accountLoginGeneration != version.loginGeneration) {
                return true;
            }
            AccountStore.AccountStamp current = AccountStore.currentStamp();
            return !java.util.Objects.equals(current.revision(), expectedRevision)
                    || !java.util.Objects.equals(current.logoutRevision(), expectedLogoutRevision);
        }
    }

    /**
     * 续期期间账号状态变了：以当前磁盘为准重读并返回仍保存的账号，不让调用方拿着旧账号继续启动。
     */
    private static AccountInfo accountAfterChange() {
        synchronized (EPOCH_LOCK) {
            // 以当前磁盘为准，涵盖登出后又登录新账号的情形；登出已删掉文件时读不到账号，自然返回 null
            AccountStore.StoredAccount current = AccountStore.load().account();
            return current == null ? null : AccountStore.toAccountInfo(current);
        }
    }

    /**
     * 只有从续期开始到现在既没登出、也没新登录落盘，并且磁盘上的账号修订与跨进程退出标识都仍是
     * 续期开始时那一份，才把续期结果写回（进程内检查与跨进程比较都在锁内完成，和 logout / 新登录落盘互斥）。
     *
     * @return false 表示期间账号状态已变（进程内或跨进程），本次结果已丢弃、没有写盘
     */
    private static boolean saveRefreshUnlessStale(AccountVersion version, String expectedRevision,
                                                  String expectedLogoutRevision,
                                                  AccountStore.StoredAccount account)
            throws AccountStoreException {
        synchronized (EPOCH_LOCK) {
            if (accountEpoch != version.epoch || accountLoginGeneration != version.loginGeneration) {
                return false;
            }
            return AccountStore.saveIfRevision(expectedRevision, expectedLogoutRevision, account)
                    == AccountStore.SaveOutcome.SAVED;
        }
    }

    /** 设备码授权完成后收尾：换 MC 令牌、取档案、落盘。 */
    public AccountInfo completeMicrosoftLogin(String clientId, MicrosoftToken msToken) throws Exception {
        return completeMicrosoftLogin(clientId, msToken, null);
    }

    /**
     * 同 {@link #completeMicrosoftLogin(String, MicrosoftToken)}，额外接受一个取消检查。
     *
     * <p>换取 MC 令牌的网络请求不持 {@link #ACCOUNT_LOCK}：旧账号的慢续期不会堵住这次登录，
     * 只有最后落盘时在 {@link #EPOCH_LOCK} 内与续期写回 / 登出 / 其它登录串行。开始换令牌前
     * 记下进程内代次、当前账号修订与跨进程退出标识，落盘前检查取消状态、代次以及两者是否仍是
     * 开始时的值：对话框关闭 / 取消、期间退出登录、已有更新的登录落盘，或者其它进程退出 / 换号 /
     * 写回 / 迁移，这次结果都不会写回，改抛清晰的登录错误（{@code login_cancelled} /
     * {@code logged_out_during_login} / {@code login_superseded}）。即使开始时原本没有账号
     * （修订值为 null），成功退出也会改变退出标识，因此旧登录同样提交失败并按磁盘上的当前状态报错。</p>
     *
     * <p><b>取消与提交的先后</b>：在 {@link #EPOCH_LOCK} 内、{@link AccountStore#saveIfRevision} 之前
     * 检查取消，检查与写入是同一个互斥区里的一个状态转换。</p>
     * <ul>
     *   <li>检查时已取消：抛 {@code login_cancelled}，不写盘、不清账号，之前保存的账号原样保留；</li>
     *   <li>检查通过：随后的 save 就是提交。保存成功后返回新账号并递增登录代次，之后再到达的
     *       取消（关窗、点取消）不会撤销已提交的结果，磁盘和返回值都是新账号；</li>
     *   <li>save 失败：异常原样抛出，不递增登录代次。</li>
     * </ul>
     *
     * @param cancelled 返回 true 表示本次登录已被取消；null 视为未取消
     */
    public AccountInfo completeMicrosoftLogin(String clientId, MicrosoftToken msToken,
                                              BooleanSupplier cancelled) throws Exception {
        if (isCancelled(cancelled)) {
            throw loginCancelled();
        }
        // 开始换令牌前记下进程内代次与当前账号修订：提交时两者都没变才允许落盘
        AccountRead start = readAccountState();
        final AccountVersion version = start.version();
        final String expectedRevision = start.snapshot().revision();
        final String expectedLogoutRevision = start.snapshot().logoutRevision();
        MicrosoftAuth auth = new MicrosoftAuth(http, clientId);
        MinecraftSession session = auth.loginToMinecraft(msToken);
        synchronized (EPOCH_LOCK) {
            // 取消与提交的分界点就在这里：持锁先查取消，已取消则直接放弃，不调用 save、不删除任何账号，
            // 之前保存的账号 A 原样保留；检查通过后 saveIfRevision 即为提交，之后到达的取消不再撤销已提交结果。
            if (isCancelled(cancelled)) {
                throw loginCancelled();
            }
            if (accountEpoch != version.epoch) {
                // 换取令牌期间用户点了退出登录：不保存这次登录结果
                throw new MicrosoftAuth.AuthException(MicrosoftAuth.AuthErrorKind.OTHER,
                        "logged_out_during_login", "登录期间已退出登录，本次账号未保存，请重新登录");
            }
            if (accountLoginGeneration != version.loginGeneration) {
                // 期间已有另一次登录落盘：较早开始的这次不能把新账号覆盖掉
                throw new MicrosoftAuth.AuthException(MicrosoftAuth.AuthErrorKind.OTHER,
                        "login_superseded", "已有新的登录完成，本次登录结果未保存");
            }
            AccountStore.SaveOutcome outcome = AccountStore.saveIfRevision(expectedRevision, expectedLogoutRevision,
                    AccountStore.fromSession(session));
            if (outcome != AccountStore.SaveOutcome.SAVED) {
                // 其它进程在换取令牌期间退出 / 换号 / 续期写回 / 迁移：不覆盖当前记录，也不返回旧身份
                AccountStore.LoadResult current = AccountStore.load();
                if (current.status() == AccountStore.LoadStatus.MISSING) {
                    throw new MicrosoftAuth.AuthException(MicrosoftAuth.AuthErrorKind.OTHER,
                            "logged_out_during_login", "登录期间已在其它进程中退出登录，本次账号未保存，请重新登录");
                }
                if (current.account() == null) {
                    throw new MicrosoftAuth.AuthException(MicrosoftAuth.AuthErrorKind.OTHER,
                            "login_superseded", "账号状态已在其它进程中发生变化，本次登录结果未保存，请重新登录");
                }
                throw new MicrosoftAuth.AuthException(MicrosoftAuth.AuthErrorKind.OTHER,
                        "login_superseded", "账号已在其它进程中发生变更（退出或切换），本次登录结果未保存，请重新登录");
            }
            // 提交成功：让所有开始得更早、还在网络请求中的续期 / 登录在写回前发现自己已经过期
            accountLoginGeneration++;
            return AccountInfo.microsoft(session);
        }
    }

    private static boolean isCancelled(BooleanSupplier cancelled) {
        return cancelled != null && cancelled.getAsBoolean();
    }

    private static MicrosoftAuth.AuthException loginCancelled() {
        return new MicrosoftAuth.AuthException(MicrosoftAuth.AuthErrorKind.OTHER,
                "login_cancelled", "登录已取消，本次获取的账号未保存");
    }

    /**
     * 登出，清除本地账号。清文件在跨进程状态锁内先写入新的退出标识、再删除主文件；其它进程里
     * 正在进行的旧刷新 / 旧登录因标识或修订不再匹配而无法写回，即使原本没有账号文件也一样。
     *
     * @throws AccountStoreException 退出标识写入失败或删除账号文件失败；此时本地凭据可能还在，
     *                               调用方不能当成已退出
     */
    public void logout() throws AccountStoreException {
        // 不拿 ACCOUNT_LOCK：后台正在网络续期时，界面线程上的退出登录也不能卡住。
        // 先递增代次再清文件，二者在同一把锁里，与续期 / 登录的写回互斥；
        // 跨进程则由 AccountStore.clear() 在状态锁内删除文件，磁盘修订随之变成“无账号”：
        // 先登出 → 之后的写回被丢弃；先写回 → 随后的 clear 把它删掉。
        // clear 失败抛异常时代次也已经递增，锁由 synchronized 正常释放，旧续期仍不会写回。
        synchronized (EPOCH_LOCK) {
            accountEpoch++;
            AccountStore.clear();
        }
    }

    @Override
    public void close() {
        // 关闭时取消本游戏目录下所有在跑的安装/补全/加载器 installer，避免后台线程
        // 继续下载写盘；不杀已经启动的游戏进程（关启动器不该连带结束游戏）。
        closed = true;
        try {
            cancelInstall();
        } catch (RuntimeException ignored) {
            // 关闭阶段尽力取消，不抛异常
        }
        // Java 17 的 HttpClient 无需显式 close；LoaderService 的进程取消已在 cancelInstall 里
    }
}
