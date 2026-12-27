package com.yjx.launcher.ui;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.auth.AccountInfo;
import com.yjx.launcher.auth.AccountStore;
import com.yjx.launcher.auth.AccountStoreException;
import com.yjx.launcher.auth.MicrosoftAuth;
import com.yjx.launcher.auth.MicrosoftToken;
import com.yjx.launcher.install.Installer;
import com.yjx.launcher.launch.LaunchBuilder;
import com.yjx.launcher.launch.LaunchScript;
import com.yjx.launcher.loader.LoaderType;
import com.yjx.launcher.loader.LoaderVersion;
import com.yjx.launcher.mod.ResourceProject;
import com.yjx.launcher.mod.ResourceSearcher;
import com.yjx.launcher.mod.ResourceType;
import com.yjx.launcher.mod.SearchQuery;
import com.yjx.launcher.net.Http;
import com.yjx.launcher.skin.SkinCapeApi;
import javafx.application.Platform;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * UI 与 core 的唯一接线点。
 *
 * <p>线程模型：内部持有一条 daemon 单线程 worker，所有阻塞的 core 调用
 * （列版本、查加载器、安装、启动）都在这里串行执行；任何界面更新一律通过
 * {@link Platform#runLater} 回到 JavaFX Application Thread。
 * daemon 线程不会阻止 JVM 退出。</p>
 *
 * <p>节流：{@link LauncherService.Listener#onProgress} 由下载器线程池并发调用
 * （assets 阶段 3600 次），这里用 {@link AtomicLong} + 100ms 时间窗只放行
 * 窗口内的第一次更新；每个阶段切换时清空时间戳，保证首帧立刻可见。</p>
 *
 * <p>游戏目录可以热切换（{@link #switchGameDir(Path)}）：service 被整体重建，
 * 并用 generation 计数丢弃切换前发出的异步回调，避免旧目录的数据糊到新界面上。
 * 安装/启动进行中不允许切换，{@link #isBusy()} 供界面禁用入口。</p>
 */
public final class LaunchController implements AutoCloseable {

    /** 默认最大堆内存（MB）。 */
    public static final int DEFAULT_MEMORY_MB = 4096;

    /** 进度更新的最小间隔。 */
    private static final long PROGRESS_INTERVAL_NANOS = 100_000_000L;

    /**
     * ui 为 null 时的兜底实现：只吞掉界面回调，不影响后台流程。
     * 与 onGameStarted / onGameExited / onNotice 的归一处理保持一致。
     */
    private static final LaunchUi NOOP_UI = new LaunchUi() {
        @Override
        public void showIndeterminate(String text) {
        }

        @Override
        public void showProgress(double fraction, String text) {
        }

        @Override
        public void showRunning(String text) {
        }

        @Override
        public void showFinished(String text, boolean success) {
        }
    };

    /** 界面回调：实现者（LaunchBar）保证在 JavaFX Application Thread 上被调用。 */
    public interface LaunchUi {

        /** 不确定进度：显示 Indeterminate 进度条 + 状态文字。 */
        void showIndeterminate(String text);

        /** 确定进度：0..1 + 状态文字。 */
        void showProgress(double fraction, String text);

        /**
         * 游戏进程已拉起：保持 busy（禁止重复启动、禁止切目录），
         * 直到进程退出才复位。避免「游戏已启动」被瞬间刷回「点击启动」。
         */
        void showRunning(String text);

        /** 流程结束：复位/填满进度条、恢复按钮，显示最终状态。 */
        void showFinished(String text, boolean success);
    }

    /**
     * 离线用户名：默认 {@code user.name}，用户可改（持久化在 launcher.properties 的 offlineUsername）。
     * 每次启动游戏都会现读，所以改名后下一次启动立即用新名字，不需要重启启动器。
     */
    private volatile String username;
    /** 微软 client_id 的来源（设置面板随时可改，登录/启动时现读）。 */
    private volatile Supplier<String> clientIdSupplier = () -> null;
    /** 最大堆内存（MB）：设置面板可改，启动游戏时读取当前值。 */
    private volatile int memoryMb;
    /**
     * 启动参数来源（版本 id → 完整启动配置）。
     * 设置面板把「JVM 参数 / GC 档位 / 窗口 / 显卡 / 优先级」都存进配置，
     * 这里每次启动现读一次，所以改完设置下一次启动就生效；没接线时退回只带内存。
     */
    private volatile Function<String, LaunchBuilder.LaunchOptions> launchOptionsFactory;
    /** 游戏进程拉起 / 退出回调（启动器最小化、隐藏用）。 */
    private volatile Consumer<Process> onGameStarted = process -> {
    };
    private volatile IntConsumer onGameExited = code -> {
    };
    private final ExecutorService worker;
    private final AtomicLong generation = new AtomicLong();
    private final AtomicLong lastProgressAt = new AtomicLong();
    private final AtomicBoolean busy = new AtomicBoolean();

    /** 当前运行中的游戏进程，供「终止游戏」使用。 */
    private volatile Process gameProcess;
    /** 用户在启动阶段点了取消：进程一出来立刻杀掉（见 {@link #terminate()}）。 */
    private volatile boolean terminateRequested;

    /**
     * 用户主动点了「结束游戏」/启动阶段取消：进程被杀导致的非 0 退出码不算崩溃，
     * 不能弹崩溃分析（否则点一下取消就误报）。
     */
    private volatile boolean userStoppedGame;

    private volatile Path gameDir;
    private volatile LauncherService service;

    public LaunchController(Path gameDir) {
        this(gameDir, System.getProperty("user.name", "Player"), DEFAULT_MEMORY_MB);
    }

    public LaunchController(Path gameDir, String username, int memoryMb) {
        this.gameDir = gameDir.toAbsolutePath().normalize();
        this.username = (username == null || username.isBlank()) ? "Player" : username;
        this.memoryMb = memoryMb;
        this.service = new LauncherService(this.gameDir);
        this.worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "ylauncher-ui-worker");
            t.setDaemon(true);
            return t;
        });
    }

    public Path gameDir() {
        return gameDir;
    }

    public String username() {
        return username;
    }

    /** 改离线用户名（离线 UUID = {@code AccountInfo.offline(name)}，改名等于换身份）。 */
    public void setOfflineUsername(String name) {
        this.username = (name == null || name.isBlank()) ? "Player" : name.strip();
    }

    /** 离线用户名（语义化别名）。 */
    public String offlineUsername() {
        return username;
    }

    /** 用户是否主动选择了离线身份（正版令牌保留，可随时切回）。 */
    private volatile boolean preferOffline;

    public void setPreferOffline(boolean preferOffline) {
        this.preferOffline = preferOffline;
    }

    public boolean preferOffline() {
        return preferOffline;
    }

    /** 读本地保存的正版账号（不刷新令牌，热切换用）；没有登录过返回 null。 */
    public AccountInfo savedMicrosoftAccount() {
        LauncherService current = service;
        if (current == null) {
            return null;
        }
        try {
            return current.savedAccount();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 新版本默认简体中文：给该版本实际游戏目录的 options.txt 补 lang 键（设置里可关）。 */
    public void applyChineseLanguage(String versionId) {
        LauncherService current = service;
        if (current != null) {
            current.ensureChineseLanguage(versionId);
        }
    }

    // ===== 披风（官方 Minecraft 披风，正版账号）=====

    /** 某个版本实际作为游戏目录的路径（版本隔离时是 versions/&lt;id&gt;，否则根目录）。 */
    public Path gameDirOf(String versionId) {
        LauncherService current = service;
        return current == null ? gameDir : current.gameDirOf(versionId);
    }

    /**
     * 取一个可用的 Minecraft access token：先走 {@code ensureMicrosoftAccount} 续期
     * （refresh_token 换新 access token 并写回 AccountStore），过期令牌不会直接拿去用。
     *
     * <p>披风接口和启动游戏走同一套续期，隔天打开启动器直接点披风也不会 401。</p>
     *
     * <p>直接用 {@code ensureMicrosoftAccount} 返回的账号（单飞锁内读盘 / 刷新 / 写回是原子的），
     * 不再自己二次读盘，避免读到别人刚轮换后的另一份令牌。令牌还新鲜时 ensure 不会用到
     * client_id，所以没配 client_id 也不该拦住披风；真需要续期时缺少 client_id 会由
     * MicrosoftAuth 抛出带原因的可读异常。</p>
     */
    private String freshMinecraftToken() throws Exception {
        LauncherService current = service;
        if (current == null) {
            throw new IllegalStateException("启动器还没准备好");
        }
        AccountInfo fresh = current.ensureMicrosoftAccount(clientId());
        if (fresh == null || !fresh.isMicrosoft()) {
            throw new IllegalStateException("还没有登录正版账号");
        }
        if (fresh.accessToken() == null || fresh.accessToken().isBlank()) {
            throw new IllegalStateException("正版令牌不可用，请重新登录");
        }
        return fresh.accessToken();
    }

    /** 列出正版账号拥有的披风（同步阻塞，调用方放后台线程）。 */
    public List<SkinCapeApi.Cape> fetchCapes() throws Exception {
        return SkinCapeApi.list(freshMinecraftToken());
    }

    /** 穿上指定披风（同步阻塞，调用方放后台线程）。 */
    public void showCape(String capeId) throws Exception {
        SkinCapeApi.show(freshMinecraftToken(), capeId);
    }

    /** 脱下当前披风（同步阻塞，调用方放后台线程）。 */
    public void hideCape() throws Exception {
        SkinCapeApi.hide(freshMinecraftToken());
    }

    /**
     * 下一次启动会用的账号身份（不联网，只按本地账号文件判断）。
     *
     * <p>正版登录 / 退出登录之后这里立刻变化：{@link #resolveAccount} 每次启动都重新
     * {@code svc.savedAccount()} 读 account.json（AccountStore 没有内存缓存），
     * 所以热切换不需要额外的失效逻辑。</p>
     */
    public String pendingIdentity() {
        LauncherService current = service;
        AccountInfo saved = null;
        if (current != null) {
            try {
                saved = current.savedAccount();
            } catch (Throwable ignored) {
                saved = null;
            }
        }
        if (saved != null && saved.isMicrosoft()) {
            return "正版 · " + saved.username();
        }
        return "离线 · " + username;
    }

    public int memoryMb() {
        return memoryMb;
    }

    /** 设置面板改内存（-Xmx）：只影响之后新启动的游戏。 */
    public void setMemoryMb(int memoryMb) {
        if (memoryMb > 0) {
            this.memoryMb = memoryMb;
        }
    }

    /** 接上设置面板的启动参数来源；传 null 表示退回「只带内存」的默认配置。 */
    public void setLaunchOptionsFactory(Function<String, LaunchBuilder.LaunchOptions> factory) {
        this.launchOptionsFactory = factory;
    }

    /** 游戏进程已拉起（JavaFX 线程回调）：启动器据此最小化 / 隐藏。 */
    public void setOnGameStarted(Consumer<Process> action) {
        this.onGameStarted = action == null ? process -> {
        } : action;
    }

    /** 游戏进程已退出（JavaFX 线程回调，参数是退出码）：启动器据此重新显示。 */
    public void setOnGameExited(IntConsumer action) {
        this.onGameExited = action == null ? code -> {
        } : action;
    }

    /** 游戏异常退出（退出码非 0）时的崩溃分析结果回调（JavaFX 线程）。 */
    private Consumer<com.yjx.launcher.crash.CrashAnalyzer.Analysis> onCrashReport = analysis -> {
    };

    public void setOnCrashReport(Consumer<com.yjx.launcher.crash.CrashAnalyzer.Analysis> action) {
        this.onCrashReport = action == null ? analysis -> {
        } : action;
    }

    /** 当前版本对应的完整启动配置。 */
    private LaunchBuilder.LaunchOptions launchOptions(String versionId) {
        Function<String, LaunchBuilder.LaunchOptions> factory = launchOptionsFactory;
        if (factory != null) {
            try {
                LaunchBuilder.LaunchOptions options = factory.apply(versionId);
                if (options != null) {
                    return options;
                }
            } catch (RuntimeException ignored) {
                // 设置读不出来就用默认配置，别挡着启动
            }
        }
        return LaunchBuilder.LaunchOptions.forMemory(null, memoryMb);
    }

    /** 是否有安装/启动任务正在跑；界面据此禁用切换目录、重复点击等入口。 */
    public boolean isBusy() {
        return busy.get();
    }

    // ===== 导出启动脚本（只生成入口脚本，不启动进程、不写任何凭据） =====

    /** 该版本实际作为游戏目录的路径（版本隔离下是 {@code versions/<id>}）。 */
    public Path versionGameDir(String versionId) {
        LauncherService svc = service;
        try {
            return svc == null ? gameDir : svc.gameDirOf(versionId);
        } catch (RuntimeException e) {
            return gameDir;
        }
    }

    /**
     * 导出启动脚本时使用的身份模式：导出那一刻决定，并写进脚本的 {@code --mode} 参数。
     *
     * <ul>
     *   <li>当前选了离线身份（{@code preferOffline=true}）→ 离线模式，即使保存着正版账号；</li>
     *   <li>保存了可读的正版账号且没选离线 → 正版模式；</li>
     *   <li>没有保存正版账号 → 离线模式。</li>
     * </ul>
     *
     * <p>只看本地账号文件是否存在（不刷新、不联网）；运行期是否续期成功由启动器入口处理，
     * 正版模式下续期失败会直接报错，不会退回离线。</p>
     */
    public LaunchScript.Mode launchScriptMode() {
        boolean offlinePreferred = preferOffline;
        boolean hasSavedPremium = false;
        if (!offlinePreferred) {
            try {
                AccountInfo saved = savedMicrosoftAccount();
                hasSavedPremium = saved != null && saved.isMicrosoft();
            } catch (RuntimeException ignored) {
                hasSavedPremium = false;
            }
        }
        return LaunchScript.modeFor(offlinePreferred, hasSavedPremium);
    }

    /** 导出结果：脚本路径、写入时的身份模式，以及脚本全文（不含任何凭据）。 */
    public record ExportedLaunchScript(Path script, LaunchScript.Mode mode, String content) {
    }

    /**
     * 在当前版本目录下写出 {@code launch.bat}（只覆盖同路径的导出目标，不扫描或改动其他脚本）。
     *
     * <p>脚本只包含启动器可执行入口、版本 id、游戏根目录、工作目录与导出时确定的模式；
     * 不展开 JVM / 游戏参数，不写用户名字、UUID 或任何令牌。运行脚本时由启动器入口
     * （{@link Launcher#main(String[])}）按当前账号与启动设置重新组装真实命令。</p>
     *
     * <p>导出只要求版本 JSON 存在且能定位启动器入口，不扫 JRE、不联网、不触发补全或下载；
     * 仍会读写磁盘，UI 请放到后台线程调用。</p>
     *
     * @throws IOException 启动器未就绪、版本未安装、无法定位启动器入口或写入失败
     */
    public ExportedLaunchScript writeLaunchScript(String versionId) throws IOException {
        if (service == null) {
            throw new IOException("启动器还没准备好，稍后再试");
        }
        final String id;
        try {
            id = LaunchScript.validateVersionId(versionId);
        } catch (IllegalArgumentException e) {
            throw new IOException(e.getMessage(), e);
        }
        Path root = gameDir.toAbsolutePath().normalize();
        Path versionDir = root.resolve("versions").resolve(id);
        if (!Files.isRegularFile(versionDir.resolve(id + ".json"))) {
            throw new IOException("该版本还没安装（找不到 " + id + ".json），先安装/启动一次再导出");
        }
        Path launcherEntry = ScriptLaunchEntry.resolve();
        LaunchScript.Mode mode = launchScriptMode();
        Path workingDir = versionGameDir(id);
        LaunchScript.Spec spec = new LaunchScript.Spec(launcherEntry, workingDir, root, id, mode);
        String content = LaunchScript.renderBatch(spec);
        Path script = versionDir.resolve("launch.bat");
        Files.writeString(script, content, java.nio.charset.StandardCharsets.UTF_8);
        return new ExportedLaunchScript(script, mode, content);
    }

    /**
     * 查某个 Mod 在 Modrinth 上的最新可用版本号（按本版本的 MC 版本 + 加载器过滤）。
     *
     * <p>同步阻塞（一次 HTTP），UI 放到自己的后台线程并发调用；任何失败
     * （Modrinth 未收录 / 网络不通 / 没有匹配版本）都返回 null，界面显示「无法检测」。</p>
     */
    public String latestModVersion(String modId, String mcVersion, Set<LoaderType> loaders) {
        if (modId == null || modId.isBlank()) {
            return null;
        }
        LauncherService svc = service;
        if (svc == null) {
            return null;
        }
        try {
            List<com.yjx.launcher.mod.ModrinthClient.ModVersion> versions =
                    svc.modrinth().versions(modId, mcVersion, loaders);
            if (versions == null || versions.isEmpty()) {
                return null;
            }
            // Modrinth 的 /project/{id}/version 按发布时间倒序，第一条就是最新
            String number = versions.get(0).versionNumber();
            return number == null || number.isBlank() ? null : number.strip();
        } catch (Throwable t) {
            // 查不到只影响「可更新」筛选的显示，不影响 Mod 管理本身
            return null;
        }
    }

    /**
     * 更新单个 Mod：查 Modrinth 最新版本并下载到 mods 目录，返回新文件路径。
     * 下载进度通过 {@code ui} 反馈（传 null 则不显示）；失败抛异常（外层显示原因）。
     */
    public Path updateMod(String modId, String mcVersion, Set<LoaderType> loaders, Path modsDir,
                          LaunchUi ui) throws Exception {
        final LaunchUi finalUi = ui == null ? NOOP_UI : ui;
        LauncherService svc = service;
        if (svc == null) {
            throw new IOException("服务未就绪");
        }
        finalUi.showIndeterminate("正在查询 Modrinth 最新版本…");
        List<com.yjx.launcher.mod.ModrinthClient.ModVersion> versions =
                svc.modrinth().versions(modId, mcVersion, loaders);
        if (versions == null || versions.isEmpty()) {
            throw new IOException("Modrinth 上没有找到可用的新版本");
        }
        com.yjx.launcher.mod.ModrinthClient.ModFile file = versions.get(0).primaryFile();
        if (file == null) {
            throw new IOException("最新版本没有可下载文件");
        }
        finalUi.showIndeterminate("正在下载 " + file.filename() + "…");
        return svc.modrinth().download(file, modsDir, (done, total, label) ->
                finalUi.showProgress(total > 0 ? done / (double) total : -1,
                        "更新 " + label + " " + done + "/" + total));
    }

    /**
     * 切换游戏目录：重建 {@link LauncherService}（所有 root 相关的行为随之改变），
     * 并递增 generation 让切换前发出的异步加载回调失效。必须在 JavaFX 线程调用。
     */
    public void switchGameDir(Path dir) {
        if (dir == null) {
            return;
        }
        Path normalized = dir.toAbsolutePath().normalize();
        if (normalized.equals(gameDir)) {
            return;
        }
        LauncherService old = service;
        service = new LauncherService(normalized);
        gameDir = normalized;
        generation.incrementAndGet();
        if (old != null) {
            old.close();
        }
    }

    // ===== 异步加载（都是 worker 线程跑，结果回到 JavaFX 线程） =====

    /** 后台拉取官方版本清单。成功/失败回调都在 JavaFX 线程执行。 */
    public void loadVersions(Consumer<List<LauncherService.VersionEntry>> onLoaded,
                             Consumer<String> onError) {
        long gen = generation.get();
        LauncherService svc = service;
        Path dir = gameDir;
        worker.execute(() -> {
            try {
                Files.createDirectories(dir);
                List<LauncherService.VersionEntry> versions = svc.listVersions();
                fxIf(gen, () -> onLoaded.accept(versions));
            } catch (Throwable t) {
                String message = describe(t);
                fxIf(gen, () -> onError.accept(message));
            }
        });
    }

    /** 后台读取本地已安装版本详情（含加载器归属）。versions 目录不存在时返回空列表。 */
    public void loadInstalled(Consumer<List<LauncherService.InstalledVersion>> onLoaded,
                              Consumer<String> onError) {
        long gen = generation.get();
        LauncherService svc = service;
        Path dir = gameDir;
        worker.execute(() -> {
            try {
                Files.createDirectories(dir);
                List<LauncherService.InstalledVersion> list = svc.installedVersionDetails();
                fxIf(gen, () -> onLoaded.accept(list));
            } catch (Throwable t) {
                String message = describe(t);
                fxIf(gen, () -> onError.accept(message));
            }
        });
    }

    /** 后台查询 Modrinth 项目对某 MC 版本 + 加载器可用的版本列表（Fabric API 等内置安装用）。 */
    public void loadProjectVersions(String projectId, String mcVersion, LoaderType loader,
                                    Consumer<List<com.yjx.launcher.mod.ModrinthClient.ModVersion>> onLoaded,
                                    Consumer<String> onError) {
        long gen = generation.get();
        LauncherService svc = service;
        worker.execute(() -> {
            try {
                List<com.yjx.launcher.mod.ModrinthClient.ModVersion> versions =
                        svc.modrinth().versions(projectId, mcVersion, loader);
                fxIf(gen, () -> onLoaded.accept(versions == null ? List.of() : versions));
            } catch (Throwable t) {
                String message = describe(t);
                fxIf(gen, () -> onError.accept(message));
            }
        });
    }

    /**
     * 安装一个 Modrinth 项目的最新兼容版本到指定版本的 mods 目录（Fabric API 用）。
     *
     * <p>在「装 Fabric」完成之后调用（busy 已释放）；查询 + 下载都在 worker 里做，
     * 进度走底部状态条，失败统一转成中文。</p>
     *
     * @return false 表示当前有其它安装/启动任务在跑，没开始下载
     */
    public boolean installModrinthMod(String projectId, String mcVersion, LoaderType loader,
                                      String versionId, LaunchUi rawUi,
                                      Consumer<Path> onDone, Consumer<String> onError) {
        final LaunchUi ui = rawUi == null ? NOOP_UI : rawUi;
        if (!busy.compareAndSet(false, true)) {
            return false;
        }
        long gen = generation.get();
        LauncherService svc = service;
        lastProgressAt.set(0L);
        worker.execute(() -> {
            try {
                fxIf(gen, () -> ui.showIndeterminate("正在查询 Fabric API 版本…"));
                List<com.yjx.launcher.mod.ModrinthClient.ModVersion> versions =
                        svc.modrinth().versions(projectId, mcVersion, loader);
                if (versions == null || versions.isEmpty()) {
                    throw new IOException("Modrinth 上没有可用的 Fabric API 版本");
                }
                com.yjx.launcher.mod.ModrinthClient.ModFile file = versions.get(0).primaryFile();
                if (file == null) {
                    throw new IOException("Fabric API 没有可下载文件");
                }
                Path modsDir = svc.modsDir(versionId);
                Files.createDirectories(modsDir);
                fxIf(gen, () -> ui.showIndeterminate("正在下载 " + file.filename() + "…"));
                Path saved = svc.modrinth().download(file, modsDir, (done, total, label) ->
                        pushProgress(ui, gen, "下载 Fabric API", done, total, label));
                fxIf(gen, () -> {
                    ui.showFinished("Fabric API 已安装到 " + versionId + "/mods", true);
                    if (onDone != null) {
                        onDone.accept(saved);
                    }
                });
            } catch (Throwable t) {
                if (isCancelled(t)) {
                    fxIf(gen, () -> ui.showFinished("已取消下载", false));
                } else {
                    fail(ui, gen, "Fabric API 安装失败：" + describe(t));
                }
                if (onError != null) {
                    fxIf(gen, () -> onError.accept("Fabric API 安装失败"));
                }
            } finally {
                busy.set(false);
            }
        });
        return true;
    }

    /** 后台查询某 MC 版本可用的 OptiFine 版本（BMCLAPI 镜像）。 */
    public void loadOptiFineVersions(String mcVersion,
                                     Consumer<List<com.yjx.launcher.loader.OptiFineSource.Entry>> onLoaded,
                                     Consumer<String> onError) {
        long gen = generation.get();
        LauncherService svc = service;
        worker.execute(() -> {
            try {
                List<com.yjx.launcher.loader.OptiFineSource.Entry> versions = svc.listOptiFine(mcVersion);
                fxIf(gen, () -> onLoaded.accept(versions == null ? List.of() : versions));
            } catch (Throwable t) {
                String message = describe(t);
                fxIf(gen, () -> onError.accept(message));
            }
        });
    }

    /**
     * 下载 OptiFine 官方安装器并拉起它（GUI）。
     *
     * <p>新版 OptiFine 是 patch 式安装器，安装动作由用户在安装器里完成；启动器负责下载和
     * 用 Java 启动安装器，避免用户自己找 Java。</p>
     *
     * @return false 表示当前有其它安装/启动任务在跑
     */
    public boolean startOptiFineInstaller(com.yjx.launcher.loader.OptiFineSource.Entry entry,
                                          LaunchUi rawUi, Consumer<Path> onDone, Consumer<String> onError) {
        final LaunchUi ui = rawUi == null ? NOOP_UI : rawUi;
        if (!busy.compareAndSet(false, true)) {
            return false;
        }
        long gen = generation.get();
        LauncherService svc = service;
        Path dir = gameDir;
        lastProgressAt.set(0L);
        worker.execute(() -> {
            try {
                fxIf(gen, () -> ui.showIndeterminate("正在下载 OptiFine 安装器 " + entry.displayVersion() + "…"));
                Path jar = svc.downloadOptiFineInstaller(entry, dir.resolve("optifine").resolve(entry.mcVersion()));
                fxIf(gen, () -> {
                    try {
                        Path java = Path.of(System.getProperty("java.home"), "bin", "java.exe");
                        ProcessBuilder pb = new ProcessBuilder(java.toString(), "-jar", jar.toString());
                        pb.directory(dir.toFile());
                        pb.start();
                        ui.showFinished("已启动 OptiFine 安装器：在弹窗里选游戏目录 " + dir
                                + " 并点 Install，装完后回来看版本列表", true);
                        if (onDone != null) {
                            onDone.accept(jar);
                        }
                    } catch (IOException e) {
                        fail(ui, gen, "启动 OptiFine 安装器失败：" + describe(e));
                    }
                });
            } catch (Throwable t) {
                fail(ui, gen, "OptiFine 安装器下载失败：" + describe(t));
                if (onError != null) {
                    fxIf(gen, () -> onError.accept("OptiFine 安装器下载失败"));
                }
            } finally {
                busy.set(false);
            }
        });
        return true;
    }

    /** 后台把已安装版本重命名为自定义名（重名自动加 (1)），返回最终 id。 */
    public void renameVersion(String fromId, String toId, Consumer<String> onDone, Consumer<String> onError) {
        long gen = generation.get();
        LauncherService svc = service;
        worker.execute(() -> {
            try {
                String renamed = svc.renameVersion(fromId, toId);
                fxIf(gen, () -> {
                    if (onDone != null) {
                        onDone.accept(renamed);
                    }
                });
            } catch (Throwable t) {
                String message = describe(t);
                fxIf(gen, () -> {
                    if (onError != null) {
                        onError.accept(message);
                    }
                });
            }
        });
    }

    /** 后台查询某 MC 版本可用的加载器版本；失败（含不支持）通过 onError 返回中文原因。 */
    public void loadLoaderVersions(LoaderType type, String mcVersion,
                                   Consumer<List<LoaderVersion>> onLoaded,
                                   Consumer<String> onError) {
        long gen = generation.get();
        LauncherService svc = service;
        worker.execute(() -> {
            try {
                List<LoaderVersion> versions = svc.listLoaderVersions(type, mcVersion);
                fxIf(gen, () -> onLoaded.accept(versions));
            } catch (Throwable t) {
                String message = describe(t);
                fxIf(gen, () -> onError.accept(message));
            }
        });
    }

    /** 后台读取某版本 JSON 声明的 Java 大版本；-1 表示未知。 */
    public void loadRequiredJava(String versionId,
                                 Consumer<Integer> onLoaded,
                                 Consumer<String> onError) {
        long gen = generation.get();
        LauncherService svc = service;
        worker.execute(() -> {
            try {
                int required = svc.requiredJavaMajor(versionId);
                fxIf(gen, () -> onLoaded.accept(required));
            } catch (Throwable t) {
                String message = describe(t);
                fxIf(gen, () -> onError.accept(message));
            }
        });
    }

    // ===== 安装 / 启动 =====

    /** 只安装不启动（下载中心用）。成功后回调新版本 id。 */
    public void install(String versionId, LaunchUi rawUi, Consumer<String> onInstalled) {
        // ui 兜底：以前这里直接 ui.showFinished，ui 为 null 时后台流程走完才 NPE
        final LaunchUi ui = rawUi == null ? NOOP_UI : rawUi;
        if (!busy.compareAndSet(false, true)) {
            return;
        }
        long gen = generation.get();
        LauncherService svc = service;
        Path dir = gameDir;
        lastProgressAt.set(0L);
        worker.execute(() -> {
            AtomicReference<String> stageText = new AtomicReference<>("准备中…");
            try {
                Files.createDirectories(dir);
                Installer.Installed installed = svc.install(versionId, listener(ui, gen, stageText));
                fxIf(gen, () -> ui.showFinished("安装完成：" + installed.versionId(), true));
                if (onInstalled != null) {
                    fxIf(gen, () -> onInstalled.accept(installed.versionId()));
                }
            } catch (Throwable t) {
                if (t instanceof StackOverflowError) {
                    // 递归爆栈的 message 是空的，必须打堆栈才定位得到位置（调试用）
                    t.printStackTrace();
                }
                if (isCancelled(t)) {
                    // 用户点了取消：显示「已取消」而不是一长串异常，避免误以为是故障
                    fxIf(gen, () -> ui.showFinished("已取消安装", false));
                } else {
                    fail(ui, gen, "安装失败：" + describe(t));
                }
            } finally {
                busy.set(false);
            }
        });
    }

    /**
     * 安装整合包（.mrpack）：后台解析依赖、装原版/加载器、下载文件、解压 overrides。
     */
    public void installModpack(Path file, LaunchUi rawUi, Consumer<String> onInstalled) {
        final LaunchUi ui = rawUi == null ? NOOP_UI : rawUi;
        if (!busy.compareAndSet(false, true)) {
            fxIf(generation.get(), () -> ui.showIndeterminate("上一次任务还没结束，请稍候…"));
            return;
        }
        // 已持锁，交给公共段落起 worker（结束时由它复位 busy）
        submitModpackInstall(file, ui, onInstalled);
    }

    /** 已持忙锁的安装入口：记下当前 generation/service 后把任务丢给 worker。 */
    private void submitModpackInstall(Path file, LaunchUi ui, Consumer<String> onInstalled) {
        long gen = generation.get();
        LauncherService svc = service;
        lastProgressAt.set(0L);
        worker.execute(() -> executeModpackInstall(svc, file, ui, gen, onInstalled));
    }

    /**
     * 真正安装一个 .mrpack（跑在 worker 线程）。
     *
     * <p>「导入文件」和「在线下载后安装」共用这一段：成功/取消/失败的表现完全一致。
     * 调用前必须已持忙锁，结束时（无论成败）复位 busy。</p>
     *
     * @return 安装成功返回新版本 id，失败/取消返回 null
     */
    private String executeModpackInstall(LauncherService svc, Path file, LaunchUi ui, long gen,
                                         Consumer<String> onInstalled) {
        AtomicReference<String> stageText = new AtomicReference<>("准备安装整合包…");
        try {
            String packId = svc.installModpack(file, listener(ui, gen, stageText));
            fxIf(gen, () -> ui.showFinished("整合包安装完成：" + packId, true));
            if (onInstalled != null) {
                fxIf(gen, () -> onInstalled.accept(packId));
            }
            return packId;
        } catch (Throwable t) {
            if (isCancelled(t)) {
                fxIf(gen, () -> ui.showFinished("已取消安装", false));
            } else {
                fail(ui, gen, "整合包安装失败：" + describe(t));
            }
            return null;
        } finally {
            busy.set(false);
        }
    }

    /**
     * 在线安装 Modrinth 整合包：查该项目在当前「MC 版本 + 加载器」下的版本列表，
     * 取最新一条的 {@code primaryFile()}（.mrpack）下到临时目录，再走
     * {@link #executeModpackInstall} 与文件导入完全相同的安装链。
     *
     * <p>全程在 worker 线程：查版本、下载、安装都不占 JavaFX 线程，进度经
     * {@link LaunchUi} 桥接到右侧下载抽屉。</p>
     *
     * <p>之所以不直接调用 {@link #installModpack(Path, LaunchUi, Consumer)}：那个入口
     * 自己会抢忙锁，而这里在下载阶段已经持锁，再调一次会被「上一次任务还没结束」挡回来。</p>
     *
     * @return false 表示当前有任务在跑，没能开始
     */
    public boolean installModpackFromModrinth(String projectId, String projectTitle,
                                              String mcVersion, Set<LoaderType> loaders,
                                              LaunchUi rawUi, Consumer<String> onInstalled,
                                              Consumer<String> onError) {
        final LaunchUi ui = rawUi == null ? NOOP_UI : rawUi;
        if (projectId == null || projectId.isBlank()) {
            if (onError != null) {
                fxIf(generation.get(), () -> onError.accept("缺少 Modrinth 项目 id"));
            }
            return false;
        }
        if (!busy.compareAndSet(false, true)) {
            fxIf(generation.get(), () -> ui.showIndeterminate("上一次任务还没结束，请稍候…"));
            return false;
        }
        long gen = generation.get();
        LauncherService svc = service;
        lastProgressAt.set(0L);
        String title = projectTitle == null || projectTitle.isBlank() ? "整合包" : projectTitle.strip();

        worker.execute(() -> {
            Path tempDir = null;
            Path mrpack = null;
            try {
                fxIf(gen, () -> ui.showIndeterminate("正在查询「" + title + "」的整合包版本…"));
                List<com.yjx.launcher.mod.ModrinthClient.ModVersion> versions =
                        svc.modrinth().versions(projectId, mcVersion, loaders);
                com.yjx.launcher.mod.ModrinthClient.ModFile file = pickModpackFile(versions);
                if (file == null) {
                    throw new IOException("Modrinth 上没有找到"
                            + (mcVersion == null || mcVersion.isBlank() ? "" : " " + mcVersion)
                            + " 可用的整合包文件");
                }
                tempDir = Files.createTempDirectory("npl-modpack-");
                fxIf(gen, () -> ui.showIndeterminate("正在下载 " + file.filename() + "…"));
                // 单文件下载：Downloader 的 total 是任务数不是字节，进度条保持不确定态
                mrpack = svc.modrinth().download(file, tempDir, (done, total, label) -> {
                    lastProgressAt.set(0L);
                });
                fxIf(gen, () -> ui.showIndeterminate("正在安装整合包「" + title + "」…"));
                String packId = executeModpackInstall(svc, mrpack, ui, gen, onInstalled);
                if (packId == null && onError != null) {
                    fxIf(gen, () -> onError.accept("安装未完成，详情见右侧下载面板"));
                }
            } catch (Throwable t) {
                if (isCancelled(t)) {
                    fxIf(gen, () -> ui.showFinished("已取消安装", false));
                    if (onError != null) {
                        fxIf(gen, () -> onError.accept("已取消"));
                    }
                } else {
                    fail(ui, gen, "整合包安装失败：" + describe(t));
                    if (onError != null) {
                        String message = describe(t);
                        fxIf(gen, () -> onError.accept(message));
                    }
                }
            } finally {
                busy.set(false);
                deleteQuietly(mrpack);
                deleteQuietly(tempDir);
            }
        });
        return true;
    }

    /**
     * 从版本列表里挑可下载的 .mrpack：按发布时间倒序，取第一条带文件的版本
     * （Modrinth 的 {@code /version} 通常只有一条 files，{@code primaryFile()} 就是它）。
     */
    private static com.yjx.launcher.mod.ModrinthClient.ModFile pickModpackFile(
            List<com.yjx.launcher.mod.ModrinthClient.ModVersion> versions) {
        if (versions == null) {
            return null;
        }
        for (com.yjx.launcher.mod.ModrinthClient.ModVersion version : versions) {
            com.yjx.launcher.mod.ModrinthClient.ModFile file = version.primaryFile();
            if (file != null && file.url() != null) {
                return file;
            }
        }
        return null;
    }

    /** 删临时文件/目录（不存在或删不掉都忽略：只是个缓存产物）。 */
    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (Throwable ignored) {
            // 删不掉就留着，不影响安装结果
        }
    }

    /**
     * 安装模组加载器（内部会先确保对应原版已装）。
     * Forge / NeoForge 由 core 运行官方 installer（可能跑几分钟、需要联网），异常统一转成状态栏文字。
     */
    public void installLoader(LoaderType type, String mcVersion, String loaderVersion,
                              LaunchUi rawUi, Consumer<String> onInstalled) {
        final LaunchUi ui = rawUi == null ? NOOP_UI : rawUi;
        if (!busy.compareAndSet(false, true)) {
            return;
        }
        long gen = generation.get();
        LauncherService svc = service;
        Path dir = gameDir;
        lastProgressAt.set(0L);
        worker.execute(() -> {
            AtomicReference<String> stageText = new AtomicReference<>("准备中…");
            try {
                Files.createDirectories(dir);
                LauncherService.Listener listener = new LauncherService.Listener() {
                    @Override
                    public void onStage(String stage, String detail) {
                        String text = switch (stage == null ? "" : stage) {
                            case "base" -> "正在安装原版 " + mcVersion + "（首次安装需下载数百 MB）";
                            case "loader" -> "正在安装 " + type.displayName() + " " + loaderVersion;
                            default -> stageLabel(stage)
                                    + (detail == null || detail.isBlank() ? "" : " · " + detail);
                        };
                        stageText.set(text);
                        lastProgressAt.set(0L);
                        fxIf(gen, () -> ui.showIndeterminate(text));
                    }

                    @Override
                    public void onProgress(int done, int total, String current) {
                        pushProgress(ui, gen, stageText.get(), done, total, current);
                    }
                };
                String newId = svc.installLoader(type, mcVersion, loaderVersion, listener);
                fxIf(gen, () -> ui.showFinished("安装完成：" + newId, true));
                if (onInstalled != null) {
                    fxIf(gen, () -> onInstalled.accept(newId));
                }
            } catch (Throwable t) {
                if (t instanceof StackOverflowError) {
                    // 递归爆栈的 message 是空的，必须打堆栈才定位得到位置（调试用）
                    t.printStackTrace();
                }
                if (isCancelled(t)) {
                    // 用户点了取消：显示「已取消」而不是一长串异常，避免误以为是故障
                    fxIf(gen, () -> ui.showFinished("已取消安装", false));
                } else {
                    fail(ui, gen, "安装失败：" + describe(t));
                }
            } finally {
                busy.set(false);
            }
        });
    }

    /**
     * 后台安装并启动指定版本。整个流程不会阻塞 JavaFX 线程，异常统一转成中文状态文字。
     */
    public void launch(String versionId, LaunchUi ui) {
        launch(versionId, ui, null);
    }

    /**
     * 同 {@link #launch(String, LaunchUi)}，额外把「账号相关提示」交给 onNotice
     * （例如正版令牌失效回退离线时，左栏状态文字要能看到原因）。
     */
    public void launch(String versionId, LaunchUi rawUi, Consumer<String> onNotice) {
        // ui 兜底：以前没判空，ui 传 null 时异常要到后台回调里才炸
        final LaunchUi ui = rawUi == null ? NOOP_UI : rawUi;
        if (!busy.compareAndSet(false, true)) {
            // 上一次启动（或取消）还没收尾：明确告诉用户，别让「再点一次」看起来没反应
            fxIf(generation.get(), () -> ui.showIndeterminate("上一次启动还没结束，请稍候…"));
            return;
        }
        terminateRequested = false;
        userStoppedGame = false;
        long gen = generation.get();
        LauncherService svc = service;
        Path dir = gameDir;
        lastProgressAt.set(0L);
        worker.execute(() -> {
            AtomicReference<String> stageText = new AtomicReference<>("准备中…");
            boolean gameStarted = false;
            try {
                Files.createDirectories(dir);
                AccountInfo account = resolveAccount(ui, onNotice, gen, svc);
                LaunchBuilder.LaunchOptions options = launchOptions(versionId);
                Process process;
                if (svc.isInstalled(versionId)) {
                    // 快路径：已安装版本直接启动。
                    // 之前这里无脑走 svc.install()，每次都要遍历数千个 assets 与依赖算 SHA1 校验，
                    // 表现为「每次点启动都在下一堆东西」。
                    fxIf(gen, () -> ui.showIndeterminate("正在组装启动参数…"));
                    process = svc.launchInstalled(versionId, account, options);
                } else {
                    Installer.Installed installed = svc.install(versionId, listener(ui, gen, stageText));
                    fxIf(gen, () -> ui.showIndeterminate("正在组装启动参数并启动游戏…"));
                    process = svc.launch(installed, account, options);
                }

                // 启动成功后保持「运行中」状态，直到进程真正退出。
                // 之前这里直接 showFinished，会把状态刷回「点击启动」，导致用户以为没启动而重复点击。
                gameStarted = true;
                gameProcess = process;
                if (terminateRequested) {
                    // 用户在启动阶段就点了取消：不进运行态，进程一出来立刻杀掉
                    terminateRequested = false;
                    userStoppedGame = true;
                    killProcess(process);
                } else {
                    fxIf(gen, () -> {
                        ui.showRunning("游戏运行中 (pid=" + process.pid()
                                + ") · 窗口出现可能需要十几秒，请稍候");
                        onGameStarted.accept(process);
                    });
                }
                watchGame(process, ui, gen, versionId);
            } catch (Throwable t) {
                if (isCancelled(t)) {
                    // 安装/下载阶段被用户取消：显示「已取消」，别当成启动故障
                    terminateRequested = false;
                    fxIf(gen, () -> ui.showFinished("已取消启动", false));
                } else {
                    fail(ui, gen, "启动失败：" + describe(t));
                }
            } finally {
                if (!gameStarted) {
                    // 没进运行态就收尾：清掉「进程出来就杀」的残留登记，
                    // 否则下一次启动会把刚拉起的游戏直接杀掉
                    terminateRequested = false;
                    busy.set(false);
                }
            }
        });
    }

    /**
     * 启动前决定用哪个账号：
     * <ul>
     *   <li>没登录正版 → 离线身份（离线可用性不退化）；</li>
     *   <li>已登录正版 → 先 ensureMicrosoftAccount 续期（可能发网络请求）；</li>
     *   <li>续期失败（授权失效 / 网络 / 配置 / 凭据保存失败）→ 左栏按原因提示一句，
     *       再用离线身份启动，不阻断玩家；不会把网络问题误报成「令牌失效请重新登录」。</li>
     * </ul>
     *
     * <p>热切换：这里每次都重新 {@code svc.savedAccount()} 读本地账号文件（AccountStore
     * 没有内存缓存），所以登录成功 / 退出登录之后 <b>下一次点启动立刻</b> 用新身份，
     * 不需要重启启动器，也不需要手动清缓存。</p>
     */
    private AccountInfo resolveAccount(LaunchUi ui, Consumer<String> onNotice, long gen, LauncherService svc) {
        // 热切换：用户主动选了「离线身份」时，即使本地有正版令牌也用离线启动
        if (preferOffline) {
            return AccountInfo.offline(username);
        }
        AccountStore.LoadResult loaded;
        try {
            loaded = svc.loadSavedAccount();
        } catch (Throwable t) {
            loaded = new AccountStore.LoadResult(AccountStore.LoadStatus.READ_FAILED, null,
                    "读取账号文件失败：" + describe(t));
        }
        AccountStore.StoredAccount stored = loaded == null ? null : loaded.account();
        if (stored == null) {
            // 没保存过账号是正常情况；文件损坏 / 解密失败 / 读不出来必须告诉用户，
            // 不能悄悄当成「没登录」
            if (loaded != null && loaded.status() != AccountStore.LoadStatus.MISSING
                    && loaded.message() != null) {
                notice(onNotice, gen, "已保存的正版账号读取失败：" + loaded.message()
                        + "（本次按离线身份启动）");
            }
            return AccountInfo.offline(username);
        }
        if (loaded.message() != null) {
            // 旧版明文凭据未能迁移到加密存储等告警：账号照常可用，但原因要让人看见
            notice(onNotice, gen, loaded.message() + "（本次仍使用已保存的账号）");
        }
        AccountInfo saved = AccountStore.toAccountInfo(stored);
        if (saved == null || !saved.isMicrosoft()) {
            return AccountInfo.offline(username);
        }
        fxIf(gen, () -> ui.showIndeterminate("正在校验正版登录状态…"));
        try {
            // 令牌还新鲜时 ensure 直接返回本地账号，不需要 client_id；只在真要续期时才用到它
            AccountInfo fresh = svc.ensureMicrosoftAccount(clientId());
            if (fresh != null && fresh.isMicrosoft()) {
                return fresh;
            }
            notice(onNotice, gen, "正版登录已失效，请重新登录（本次按离线身份启动）");
        } catch (MicrosoftAuth.AuthException e) {
            switch (e.kind()) {
                case REAUTH_REQUIRED -> {
                    String code = e.errorCode() == null || e.errorCode().isBlank()
                            ? "授权失效" : e.errorCode();
                    notice(onNotice, gen, "正版登录已过期或被撤销（" + code
                            + "），请重新登录（本次按离线身份启动）");
                }
                case CLIENT_CONFIG -> notice(onNotice, gen, "正版登录续期需要有效的 client_id："
                        + e.getMessage() + "（本次按离线身份启动）");
                case TRANSIENT -> notice(onNotice, gen, "暂时无法续期正版登录："
                        + e.getMessage() + "（本次按离线身份启动，稍后启动会自动重试）");
                default -> notice(onNotice, gen, "正版登录续期失败：" + e.getMessage()
                        + "（本次按离线身份启动）");
            }
        } catch (AccountStoreException e) {
            notice(onNotice, gen, "正版账号凭据保存 / 读取失败：" + e.getMessage()
                    + "（本次按离线身份启动）");
        } catch (Throwable t) {
            notice(onNotice, gen, "正版登录续期失败：" + describe(t) + "（本次按离线身份启动）");
        }
        return AccountInfo.offline(username);
    }

    /** 账号提示只在界面线程显示，且目录切换后丢弃。 */
    private void notice(Consumer<String> onNotice, long gen, String text) {
        if (onNotice != null) {
            fxIf(gen, () -> onNotice.accept(text));
        }
    }

    /** 监视游戏进程：退出后才释放 busy 并刷新状态；非 0 退出码做崩溃分析。 */
    private void watchGame(Process process, LaunchUi ui, long gen, String versionId) {
        Thread watcher = new Thread(() -> {
            int code;
            try {
                code = process.waitFor();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                busy.set(false);
                return;
            }
            busy.set(false);
            gameProcess = null;
            // 用户主动结束游戏（点「结束游戏」/启动阶段取消）导致的非 0 退出码不算崩溃
            boolean stoppedByUser = userStoppedGame;
            userStoppedGame = false;
            fxIf(gen, () -> {
                // 先把启动器窗口放回来（隐藏模式），再刷新状态文字
                onGameExited.accept(code);
                ui.showFinished(stoppedByUser
                        ? "已结束游戏"
                        : "游戏已退出（退出码 " + code + "）", true);
            });
            if (code != 0 && !stoppedByUser) {
                // 非 0 退出：读 crash-report / latest.log 分析原因，弹窗告诉用户大概哪里出了问题
                try {
                    LauncherService current = service;
                    Path crashDir = current == null ? gameDir : current.gameDirOf(versionId);
                    com.yjx.launcher.crash.CrashAnalyzer.Analysis analysis =
                            com.yjx.launcher.crash.CrashAnalyzer.analyze(crashDir);
                    fxIf(gen, () -> onCrashReport.accept(analysis));
                } catch (Throwable ignored) {
                    // 分析失败不影响正常显示
                }
            }
        }, "ylauncher-game-watch");
        watcher.setDaemon(true);
        watcher.start();
    }

    /**
     * 取消当前安装 / 下载（下载详情抽屉的「取消」按钮接线到这里）。
     *
     * <p>以前 UI 的取消只走 {@link #terminate()}：安装阶段 terminate 仅登记
     * terminateRequested，下载照跑，等于「取消 = 装完再杀」。这里把 core 的
     * 取消链路真正接上：</p>
     * <ul>
     *   <li>{@code LauncherService.cancelInstall()} → {@code Installer.cancel()} →
     *       {@code Downloader.cancel()}，安装线程会在下一个分块 / 阶段抛
     *       {@link InterruptedException}，由各异步任务的 catch 转成「已取消」；</li>
     *   <li>{@code ResourceSearcher.cancelDownload()} 中断在途的 Mod 单文件下载。</li>
     * </ul>
     */
    public void cancelInstall() {
        try {
            service.cancelInstall();
        } finally {
            resourceSearcher.cancelDownload();
        }
    }

    /**
     * 终止当前运行中的游戏：先温和 destroy，3 秒内没退就强杀。
     * 可以在 JavaFX 线程直接调用（耗时部分丢到独立线程）。
     *
     * <p>启动阶段（进程还没拿到）调用时先登记取消请求，进程一出来立刻杀掉，
     * 同时中断正在进行的安装 / 下载（否则下载会一直跑完）；否则
     * 「点了取消没反应、再点开始进度条也不动」。</p>
     */
    public void terminate() {
        Process p = gameProcess;
        if (p == null || !p.isAlive()) {
            terminateRequested = true;
            // 进程还没出来：多半卡在安装/下载阶段，必须让安装器真正停下
            if (busy.get()) {
                cancelInstall();
            }
            return;
        }
        terminateRequested = false;
        userStoppedGame = true;
        killProcess(p);
    }

    /** 温和 destroy + 3 秒后强杀（不碰取消登记，调用方自己决定语义）。 */
    private void killProcess(Process p) {
        try {
            // 销毁子进程树：Minecraft 由 java.exe 直接拉起，destroy 即可
            p.descendants().forEach(ProcessHandle::destroy);
        } catch (Exception ignored) {
            // 拿不到子进程也无所谓，直接 destroy 主进程
        }
        p.destroy();
        Thread killer = new Thread(() -> {
            try {
                if (!p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                p.destroyForcibly();
            }
        }, "ylauncher-game-killer");
        killer.setDaemon(true);
        killer.start();
    }

    /** 当前是否有游戏正在运行。 */
    public boolean isGameRunning() {
        Process p = gameProcess;
        return p != null && p.isAlive();
    }

    /** 通用安装监听器：阶段名翻译成中文，进度走 100ms 节流。 */
    private LauncherService.Listener listener(LaunchUi ui, long gen, AtomicReference<String> stageText) {
        return new LauncherService.Listener() {
            @Override
            public void onStage(String stage, String detail) {
                String text = stageLabel(stage) + (detail == null || detail.isBlank() ? "" : " · " + detail);
                stageText.set(text);
                lastProgressAt.set(0L);
                fxIf(gen, () -> ui.showIndeterminate(text));
            }

            @Override
            public void onProgress(int done, int total, String current) {
                pushProgress(ui, gen, stageText.get(), done, total, current);
            }
        };
    }

    /**
     * 节流后的进度推送。下载器线程池会并发调用本方法。
     */
    private void pushProgress(LaunchUi ui, long gen, String stageText, int done, int total, String current) {
        if (total <= 0) {
            return;
        }
        boolean complete = done >= total;
        long now = System.nanoTime();
        long last = lastProgressAt.get();
        if (!complete) {
            if (now - last < PROGRESS_INTERVAL_NANOS) {
                return;
            }
            if (!lastProgressAt.compareAndSet(last, now)) {
                return;
            }
        } else {
            lastProgressAt.set(now);
        }

        double fraction = Math.min(1.0, Math.max(0.0, (double) done / total));
        int percent = (int) Math.round(fraction * 100);
        StringBuilder text = new StringBuilder(stageText)
                .append(' ').append(percent).append("% (")
                .append(done).append('/').append(total).append(')');
        if (current != null && !current.isBlank()) {
            text.append(" · ").append(shorten(current));
        }
        String statusText = text.toString();
        fxIf(gen, () -> ui.showProgress(fraction, statusText));
    }

    private void fail(LaunchUi ui, long gen, String text) {
        fxIf(gen, () -> ui.showFinished(text, false));
    }

    private static String stageLabel(String stage) {
        if (stage == null) {
            return "安装";
        }
        return switch (stage) {
            case "manifest" -> "获取版本清单";
            case "version" -> "获取版本文件";
            case "libraries" -> "下载依赖库";
            case "client" -> "下载客户端";
            case "natives" -> "解压本地库";
            case "assets" -> "下载资源文件";
            case "base" -> "安装原版";
            case "loader" -> "安装加载器";
            case "done" -> "安装完成";
            default -> stage;
        };
    }

    private static String shorten(String value) {
        return value.length() > 60 ? value.substring(0, 57) + "..." : value;
    }

    /** 取异常链里第一条非空消息，便于状态栏显示可读原因。 */
    private static String describe(Throwable t) {
        Throwable current = t;
        while (current != null) {
            String message = current.getMessage();
            if (message != null && !message.isBlank()) {
                return shorten(message);
            }
            current = current.getCause();
        }
        return t.getClass().getSimpleName();
    }

    /** 是否因用户取消而中止（下载中断 / 启动阶段取消），用来显示「已取消」而不是报错。 */
    private static boolean isCancelled(Throwable t) {
        Throwable current = t;
        while (current != null) {
            if (current instanceof InterruptedException) {
                return true;
            }
            String message = current.getMessage();
            if (message != null && message.contains("已取消")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * 只有在 generation 未变化时才执行界面回调；目录切换后旧请求的结果直接丢弃。
     */
    private void fxIf(long gen, Runnable action) {
        Runnable guarded = () -> {
            if (gen == generation.get()) {
                action.run();
            }
        };
        if (Platform.isFxApplicationThread()) {
            guarded.run();
        } else {
            Platform.runLater(guarded);
        }
    }

    // ===== 双源资源搜索（CurseForge + Modrinth） =====

    /** 资源搜索门面；自己 new（LauncherService 没有访问器），Http 是 daemon 线程安全复用的。 */
    private final ResourceSearcher resourceSearcher = new ResourceSearcher(new Http());

    /** 后台双源搜索，回调带降级报告（warning 非空时界面显示一行提示）。 */
    public void searchResources(ResourceType type, SearchQuery query,
                                Consumer<ResourceSearcher.SearchReport> onReport,
                                Consumer<String> onError) {
        long gen = generation.get();
        worker.execute(() -> {
            try {
                ResourceSearcher.SearchReport report = resourceSearcher.searchWithReport(type, query);
                fxIf(gen, () -> onReport.accept(report));
            } catch (Throwable t) {
                fxIf(gen, () -> onError.accept(describe(t)));
            }
        });
    }

    /** 后台查某资源在指定 MC 版本 + 加载器集合下可用的文件列表。 */
    public void loadResourceVersions(ResourceProject project, String mcVersion, Set<LoaderType> loaders,
                                     Consumer<List<ResourceSearcher.ResourceVersion>> onLoaded,
                                     Consumer<String> onError) {
        long gen = generation.get();
        worker.execute(() -> {
            try {
                List<ResourceSearcher.ResourceVersion> versions =
                        resourceSearcher.versions(project, mcVersion, loaders);
                fxIf(gen, () -> onLoaded.accept(versions));
            } catch (Throwable t) {
                fxIf(gen, () -> onError.accept(describe(t)));
            }
        });
    }

    /** 该版本的 mods 目录（版本隔离下是 versions/&lt;id&gt;/mods）。 */
    public Path modsDir(String versionId) {
        return service.modsDir(versionId);
    }

    /** 依赖跳转：按来源 + 项目 id 查单个资源项目（在启动器内打开，不跳浏览器）。 */
    public void loadResourceProject(String source, String id,
                                    Consumer<ResourceProject> onLoaded,
                                    Consumer<String> onError) {
        long gen = generation.get();
        worker.execute(() -> {
            try {
                ResourceProject project = resourceSearcher.projectById(source, id);
                fxIf(gen, () -> onLoaded.accept(project));
            } catch (Throwable t) {
                fxIf(gen, () -> onError.accept(describe(t)));
            }
        });
    }

    /**
     * 下载一个资源文件到目标目录（Mod 就是 modsDir）。进度走底部状态条。
     *
     * @return false 表示当前有安装/启动任务在跑，没开始下载
     */
    public boolean downloadResource(ResourceSearcher.ResourceVersion version, Path targetDir,
                                    String versionId, LaunchUi rawUi,
                                    Consumer<Path> onDone, Consumer<String> onError) {
        final LaunchUi ui = rawUi == null ? NOOP_UI : rawUi;
        if (!busy.compareAndSet(false, true)) {
            return false;
        }
        long gen = generation.get();
        lastProgressAt.set(0L);
        String name = version == null || version.fileName() == null ? "资源文件" : version.fileName();
        fxIf(gen, () -> ui.showIndeterminate("下载 " + name + "…"));
        worker.execute(() -> {
            try {
                Path saved = resourceSearcher.download(version, targetDir, (done, total, current) -> {
                    // 单文件下载：Downloader 的 total 是任务数不是字节，进度条保持不确定态
                    lastProgressAt.set(0L);
                });
                fxIf(gen, () -> {
                    ui.showFinished("已安装 " + name + " 到 " + versionId + "/mods", true);
                    if (onDone != null) {
                        onDone.accept(saved);
                    }
                });
            } catch (Throwable t) {
                if (isCancelled(t)) {
                    // 用户点了取消：按钮回落到「重试」，状态文字给「已取消」而不是报错
                    fxIf(gen, () -> ui.showFinished("已取消下载", false));
                    if (onError != null) {
                        fxIf(gen, () -> onError.accept("已取消"));
                    }
                } else {
                    fail(ui, gen, "下载失败：" + describe(t));
                    if (onError != null) {
                        String message = describe(t);
                        fxIf(gen, () -> onError.accept(message));
                    }
                }
            } finally {
                busy.set(false);
            }
        });
        return true;
    }
    // ===== 微软正版登录（UI 接线） =====

    /**
     * 内置公共 client_id：旧的 Minecraft 官方启动器 ID（00000000402b5328 等）
     * 2026-11 实测已被微软清理（AADSTS700016 应用不存在），不要再用。
     * 正版登录需要在设置里填自己注册的 Azure 应用 client_id（免费注册，不用绑卡）。
     */
    public static final String DEFAULT_CLIENT_ID = null;

    /** client_id 来源：设置面板保存后立刻生效，不用重启。 */
    public void setClientIdSupplier(Supplier<String> supplier) {
        this.clientIdSupplier = supplier == null ? () -> null : supplier;
    }

    /** 当前 client_id（去空白）；没配置返回 null。 */
    public String clientId() {
        Supplier<String> supplier = clientIdSupplier;
        String value = supplier == null ? null : supplier.get();
        if (value == null || value.isBlank()) {
            return DEFAULT_CLIENT_ID;
        }
        return value.strip();
    }

    /**
     * 后台读本地保存的账号（含加载 / 迁移失败原因），结果回到 JavaFX 线程（启动时显示正版身份）。
     * 没有账号时 status 是 MISSING（不是错误）；解密失败 / 文件损坏会带中文原因，界面必须提示。
     */
    public void loadSavedAccount(Consumer<AccountStore.LoadResult> onLoaded) {
        long gen = generation.get();
        LauncherService svc = service;
        worker.execute(() -> {
            AccountStore.LoadResult result;
            try {
                result = svc == null ? AccountStore.load() : svc.loadSavedAccount();
            } catch (Throwable t) {
                result = new AccountStore.LoadResult(AccountStore.LoadStatus.READ_FAILED, null,
                        "读取账号文件失败：" + describe(t));
            }
            AccountStore.LoadResult loaded = result == null
                    ? new AccountStore.LoadResult(AccountStore.LoadStatus.MISSING, null, null)
                    : result;
            fxIf(gen, () -> onLoaded.accept(loaded));
        });
    }

    /** 已登录账号名；没登录返回 null。 */
    public String savedAccountName() {
        try {
            return service.savedAccountName();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 退出正版登录：删本地账号文件。
     *
     * @throws AccountStoreException 删除账号文件失败；账号可能还在，调用方不能按「已退出」处理
     */
    public void logout() throws AccountStoreException {
        LauncherService current = service;
        if (current != null) {
            current.logout();
        }
    }

    /**
     * 旧版账号目录里是否还残留明文账号副本的提醒；没有残留返回 null。
     * 只检查旧文件是否存在，不读取其内容，也不改动文件。
     */
    public String legacyAccountWarning() {
        LauncherService current = service;
        if (current != null) {
            return current.legacyAccountWarning();
        }
        return AccountStore.legacyPlaintextWarning();
    }

    // 下面三个方法在 LoginDialog 的专用后台线程上同步调用：设备码轮询可能持续几分钟，
    // 不能占用单线程 worker，否则安装/启动任务会被堵住。
    public MicrosoftAuth.DeviceCode requestDeviceCode(String clientId) throws Exception {
        return service.microsoftAuth(clientId).requestDeviceCode();
    }

    public MicrosoftAuth.PollResult pollMicrosoftToken(String clientId, String deviceCode) throws Exception {
        return service.microsoftAuth(clientId).pollToken(deviceCode);
    }

    public AccountInfo completeMicrosoftLogin(String clientId, MicrosoftToken token) throws Exception {
        return service.completeMicrosoftLogin(clientId, token);
    }

    /**
     * 同 {@link #completeMicrosoftLogin(String, MicrosoftToken)}，额外传入本次登录的取消检查：
     * 取消先到则本次结果不写回账号文件；正常返回表示服务已提交成功，之后到达的取消不再撤销，
     * 调用方仍应把这个账号结果交给界面同步。
     */
    public AccountInfo completeMicrosoftLogin(String clientId, MicrosoftToken token,
                                              BooleanSupplier cancelled) throws Exception {
        return service.completeMicrosoftLogin(clientId, token, cancelled);
    }

    @Override
    public void close() {
        worker.shutdownNow();
        LauncherService current = service;
        if (current != null) {
            current.close();
        }
    }
}
