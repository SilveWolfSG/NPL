package com.yjx.launcher.ui;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.auth.AccountInfo;
import com.yjx.launcher.auth.MicrosoftAuth;
import com.yjx.launcher.auth.MicrosoftToken;
import com.yjx.launcher.auth.OfflineAccountHistory;
import com.yjx.launcher.launch.LaunchBuilder;
import com.yjx.launcher.ui.auth.LoginDialog;
import com.yjx.launcher.ui.config.LauncherConfig;
import com.yjx.launcher.ui.background.BackgroundManager;
import com.yjx.launcher.ui.background.BackgroundView;
import com.yjx.launcher.ui.config.LaunchSettings;
import com.yjx.launcher.ui.config.LauncherTheme;
import com.yjx.launcher.ui.config.MemoryPlanner;
import com.yjx.launcher.ui.config.UiTheme;
import com.yjx.launcher.ui.config.VersionSettings;
import com.yjx.launcher.ui.view.AccountPane;
import com.yjx.launcher.ui.view.DownloadCenterView;
import com.yjx.launcher.ui.view.EasterEggDialog;
import com.yjx.launcher.ui.view.LaunchBar;
import com.yjx.launcher.ui.view.OfflineHistoryDialog;
import com.yjx.launcher.ui.view.RenameDialog;
import com.yjx.launcher.ui.view.SettingsOverlay;
import com.yjx.launcher.ui.view.SkinDialog;
import com.yjx.launcher.util.GameWindowWatcher;
import com.yjx.launcher.ui.view.DownloadProgressPane;
import com.yjx.launcher.ui.view.VersionSettingsPage;
import com.yjx.launcher.ui.view.DeleteVersionOverlay;
import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.Node;
import javafx.scene.paint.Color;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 应用外壳：左侧栏（账号 + 启动区 + 版本选择，固定 360px） / 右侧整块留给背景图 /
 * 底部状态条（只在下载中心用） / 全窗设置浮层。
 *
 * <p>右侧「内容区」只有两个可选页面：下载中心、版本设置页；启动页时两张都隐藏，
 * 什么都不铺，背景图完整露出来。启动进度显示在左栏的状态区（{@link AccountPane}
 * 实现 {@link LaunchController.LaunchUi}），底部状态条只负责下载中心的进度，
 * 同一个任务不会在两处重复显示。</p>
 */
public final class AppShell extends StackPane {

    private final LaunchController controller;
    private final AccountPane account;
    private final LaunchBar launchBar = new LaunchBar();
    private final DownloadCenterView downloadCenter;
    private final DownloadProgressPane downloadProgress = new DownloadProgressPane();
    private final VersionSettingsPage versionSettings;
    private final SettingsOverlay settings = new SettingsOverlay();
    /** 删除版本确认遮罩层（叠在主窗口上，不是独立窗口）。 */
    private final DeleteVersionOverlay deleteOverlay = new DeleteVersionOverlay();
    /** 右侧区域：背景图只铺这一块（不含左栏）。 */
    private final StackPane rightArea = new StackPane();
    private final BackgroundView background = new BackgroundView();
    private final StackPane pages = new StackPane();
    private final BorderPane layout = new BorderPane();
    private final BooleanProperty busyAll = new SimpleBooleanProperty(false);

    private Color themeColor = LauncherTheme.DEFAULT_COLOR;
    private LauncherTheme.Mode themeMode = LauncherTheme.DEFAULT_MODE;
    private BackgroundManager backgroundManager;
    private List<LauncherService.InstalledVersion> installed = List.of();
    private LauncherService.InstalledVersion selected;
    private String pendingSelectId;
    private LoginDialog loginDialog;
    private RenameDialog renameDialog;
    private OfflineHistoryDialog historyDialog;
    /** 离线皮肤对话框（左栏「皮肤」入口）。 */
    private SkinDialog skinDialog;
    /**
     * 离线账号历史：记录用过的所有离线用户名。
     *
     * <p>放 UI 层而不是 {@link com.yjx.launcher.LauncherService} 里，是因为它本身就是
     * 「无状态文件读写」（每次操作都重新读 {@code offline-accounts.json}），UI 直接 new
     * 一个用即可；改名 / 切换时各记一次，重复写盘的代价可以忽略（一次一个几 KB 的小文件）。</p>
     */
    private final OfflineAccountHistory offlineHistory = new OfflineAccountHistory();

    /** 启动参数设置快照（内存 / GC / JVM / 游戏参数 / 窗口 / 可见性 / 优先级 / 显卡）。 */
    private LaunchSettings.Values launchSettings = LaunchSettings.load();
    /** 「隐藏，退出后重新打开」模式下，窗口是被启动器自己藏起来的（游戏退出要 show 回来）。 */
    private boolean hiddenForGame;

    public AppShell(LaunchController controller, AccountPane account) {
        this.controller = controller;
        this.account = account;
        getStyleClass().addAll("app-content", "app-shell");

        downloadCenter = new DownloadCenterView(controller, launchBar);
        versionSettings = new VersionSettingsPage(controller);
        pages.getChildren().addAll(downloadCenter, versionSettings, downloadProgress);
        // 背景图只作为右侧区域的底层，左栏是独立纯色，不再被图"盖住一截"
        rightArea.getChildren().addAll(background, pages);

        layout.setLeft(account);
        layout.setCenter(rightArea);
        layout.setBottom(launchBar);

        getChildren().addAll(layout, settings, deleteOverlay);

        downloadCenter.setBusyModel(busyAll);
        account.bindBusyAll(busyAll);

        // ===== 左栏 =====
        account.setOnLaunchRequested(this::launchSelected);
        account.setOnVersionChosen(this::selectVersionById);
        account.setOnTerminate(() -> {
            // 启动阶段点取消：terminate 会登记取消请求，进程一出来立刻杀掉。
            // 这里给句提示，否则用户看不出「取消」到底有没有被受理。
            account.setHint("正在取消…");
            controller.terminate();
        });
        account.setOnOpenSettings(this::openSettings);
        account.setOnOpenDownload(this::showDownload);
        account.setOnOpenVersionSettings(this::openVersionSettings);

        // ===== 右侧页面 =====
        downloadCenter.setOnBack(this::showHome);
        downloadCenter.setOnInstalled(id -> {
            downloadCenter.markDirty();
            pendingSelectId = id;
            showHome();
            reloadInstalled();
        });
        versionSettings.setOnBack(this::showHome);
        versionSettings.setOnOptionsChanged(values -> {
            if (values == null) {
                return;
            }
            String id = selected == null ? "" : selected.id();
            account.setHint("版本设置已保存：" + id + "（独立设置，只影响这个版本）");
        });
        versionSettings.setOnVersionRenamed((oldId, newId) -> {
            if (selected != null && selected.id().equals(oldId)) {
                selected = null;
                pendingSelectId = newId;
            }
            reloadInstalled();
            account.setHint("版本已重命名为「" + newId + "」");
        });
        versionSettings.setOnVersionDeleted(id -> {
            if (selected != null && selected.id().equals(id)) {
                selected = null;
            }
            reloadInstalled();
            account.setHint("已删除版本「" + id + "」");
        });
        versionSettings.setOnDeleteRequested(id ->
                deleteOverlay.show(id, () -> versionSettings.performDelete(id)));

        // ===== 底部状态条（只服务下载中心） =====
        launchBar.setOnTerminate(controller::terminate);
        // 任务开始/进度/完成时把右侧内容区切成下载详情页
        launchBar.setListener(new LaunchBar.Listener() {
            @Override
            public void onTaskStarted(String text) {
                downloadProgress.begin(text);
                showPage(downloadProgress);
            }

            @Override
            public void onProgress(double fraction, String text) {
                if (!downloadProgress.isVisible()) {
                    return;
                }
                if (fraction < 0) {
                    downloadProgress.updateIndeterminate(text);
                } else {
                    downloadProgress.update(fraction, text);
                }
            }

            @Override
            public void onFinished(String text, boolean success) {
                if (!downloadProgress.isVisible()) {
                    return;
                }
                // 不自动跳走：下载常常一两秒就完事，自动切页会让用户完全没看到结果。
                // 结果页停留，用户点「返回主界面」或「收起」再走。
                downloadProgress.finish(text, success);
            }
        });
        downloadProgress.setOnCancel(() -> controller.terminate());
        // 抽屉两级：右侧详情页（展开）↔ 底部摘要条（收起）
        downloadProgress.setOnCollapse(this::showHome);
        launchBar.setOnExpandDetail(() -> {
            if (launchBar.isBusy() && !downloadProgress.isVisible()) {
                showPage(downloadProgress);
            }
        });
        launchBar.setOnIdleClick(this::showDownload);
        launchBar.setOnIdle(() -> {
            if (downloadCenter.isVisible()) {
                reloadInstalled();
            }
        });
        launchBar.busyProperty().addListener((obs, oldValue, value) -> updateBusy());
        account.busyProperty().addListener((obs, oldValue, value) -> updateBusy());

        // ===== 微软正版登录 =====
        // client_id 的配置入口和登录流程改造等用户拿到 Azure client_id 后再接
        // （见 README 待办）；这里先保证入口不崩、提示明确。
        controller.setClientIdSupplier(LauncherConfig::microsoftClientId);
        account.setOnLogin(this::startMicrosoftLogin);
        account.setOnLogout(this::logoutMicrosoft);
        account.setOnEasterEgg(this::showEasterEgg);
        account.setOnEditOfflineUsername(this::openRenameDialog);
        account.setOnOpenOfflineHistory(this::openOfflineHistory);
        account.setOnOpenSkin(this::openSkinDialog);
        controller.loadSavedAccount(this::restoreSavedAccount);

        // ===== 设置浮层 =====
        settings.setOnGameDirChosen(this::switchGameDir);
        settings.setOnMemoryChanged(this::applyMemory);
        settings.setOnLaunchSettingsChanged(this::applyLaunchSettings);
        settings.setLaunchSettings(launchSettings);
        settings.setMemoryInfo(MemoryPlanner.totalMemoryMb(), 0);
        // 启动参数每次启动现读配置，改完不用重启启动器
        controller.setLaunchOptionsFactory(this::launchOptions);
        controller.setOnGameStarted(this::onGameStarted);
        controller.setOnGameExited(this::onGameExited);

        account.setGameDir(controller.gameDir().toString());
        settings.setGameDir(controller.gameDir().toString());
        settings.setMemoryMb(controller.memoryMb());

        // 主题：基础主题（浅色 / 深色）+ 强调色，启动时读配置（旧 themeColor 自动迁移）
        LauncherConfig.migrateTheme();
        LauncherTheme.Mode savedMode = LauncherConfig.resolveThemeMode();
        Color savedAccent = LauncherConfig.resolveAccent(savedMode);
        UiTheme.set(savedMode, savedAccent);
        settings.setOnThemeModeChanged(this::onThemeModeChosen);
        settings.setOnThemeColorChanged(this::onAccentChosen);
        settings.setOnResetTheme(this::onThemeReset);
        applyTheme(savedMode, savedAccent);

        showHome();
        updateBusy();
    }

    // ===== 启动流程 =====

    /** 首次进入：读本地已安装版本，并恢复上次选中的版本。 */
    public void start() {
        String saved = LauncherConfig.savedSelectedVersion();
        if (saved != null && !saved.isBlank()) {
            pendingSelectId = saved;
        }
        reloadInstalled();
    }

    /** 左栏点了「启动游戏」：先把左栏切到状态区，再把任务交给 controller。 */
    public void launchSelected() {
        LauncherService.InstalledVersion version = selected;
        if (version == null) {
            account.setHint("还没有选择要启动的版本");
            return;
        }
        if (busyAll.get()) {
            account.setHint("正在安装/启动，请稍候");
            return;
        }
        account.beginLaunch(version.displayName());
        controller.launch(version.id(), account, account::setHint);
    }

    /** 终止当前运行中的游戏（预览脚本 / 外部入口）。 */
    public void terminateGame() {
        controller.terminate();
    }

    // ===== 版本数据 =====

    private void reloadInstalled() {
        controller.loadInstalled(this::renderInstalled, this::installedError);
    }

    private void renderInstalled(List<LauncherService.InstalledVersion> list) {
        installed = list == null ? List.of() : list;
        String keepId = selected == null ? null : selected.id();
        selected = null;

        String wantedId = pendingSelectId != null ? pendingSelectId : keepId;
        pendingSelectId = null;
        if (wantedId != null) {
            for (LauncherService.InstalledVersion version : installed) {
                if (version.id().equals(wantedId)) {
                    selected = version;
                    break;
                }
            }
        }
        if (selected == null && !installed.isEmpty()) {
            selected = installed.get(0);
        }

        account.setInstalledVersions(installed);
        account.setSelectedVersion(selected);
        if (selected != null) {
            LauncherConfig.saveSelectedVersion(selected.id());
        }
    }

    private void installedError(String message) {
        installed = List.of();
        selected = null;
        account.setInstalledVersions(List.of());
        account.setSelectedVersion(null);
        account.setHint("读取本地版本失败：" + message);
    }

    private void selectVersionById(String versionId) {
        for (LauncherService.InstalledVersion version : installed) {
            if (version.id().equals(versionId)) {
                selected = version;
                account.setSelectedVersion(version);
                LauncherConfig.saveSelectedVersion(version.id());
                return;
            }
        }
    }

    // ===== 页面切换 =====

    public void showHome() {
        showPage(null);
        updateBottomBar();
    }

    public void showDownload() {
        showPage(downloadCenter);
        downloadCenter.onShown();
        updateBottomBar();
        if (!launchBar.isBusy()) {
            launchBar.setStatus("下载中心 · 先选 Minecraft 版本，再决定加载器");
        }
    }

    /** 打开版本设置页（整页覆盖右侧内容区）。 */
    public void openVersionSettings() {
        if (selected == null) {
            account.setHint("还没有选择版本");
            return;
        }
        versionSettings.show(selected);
        showPage(versionSettings);
        updateBottomBar();
    }

    private void showPage(Node page) {
        for (Node child : pages.getChildren()) {
            boolean active = child == page;
            child.setVisible(active);
            child.setManaged(active);
        }
    }

    /** 底部状态条只在下载中心、或真有下载任务时出现。 */
    private void updateBottomBar() {
        // 抽屉的显隐由 LaunchBar 自己按任务状态管理（有任务才出现，完成 2 秒后收起），
        // 这里不再强制显示，否则又回到「常驻空条」的老样子
    }

    private void updateBusy() {
        boolean busy = account.isBusy() || launchBar.isBusy();
        busyAll.set(busy);
        settings.setGameDirSwitchEnabled(!busy);
        updateBottomBar();
    }

    // ===== 主题 =====

    /** 应用主题（基础主题 + 强调色），只改界面、不写配置；立刻生效。 */
    public void applyTheme(LauncherTheme.Mode mode, Color accent) {
        themeMode = mode == null ? LauncherTheme.DEFAULT_MODE : mode;
        themeColor = accent == null ? LauncherTheme.accentFor(themeMode) : accent;
        UiTheme.set(themeMode, themeColor);
        settings.setTheme(themeMode, themeColor);
    }

    /** 兼容旧入口（预览 / 外部脚本）：只给强调色，基础主题不变。 */
    public void applyTheme(Color accent) {
        applyTheme(themeMode, accent);
    }

    /** 当前强调色（旧字段名保留，预览脚本会打印它）。 */
    public Color themeColor() {
        return themeColor;
    }

    /** 当前基础主题。 */
    public LauncherTheme.Mode themeMode() {
        return themeMode;
    }

    private void onThemeModeChosen(LauncherTheme.Mode mode) {
        applyTheme(mode, themeColor);
        LauncherConfig.saveThemeMode(themeMode.key());
        account.setHint("已切到" + (themeMode.isLight() ? "浅色主题" : "深色主题") + "（下次启动保持）");
    }

    private void onAccentChosen(Color accent) {
        applyTheme(themeMode, accent);
        LauncherConfig.saveThemeColor(LauncherTheme.toHex(themeColor));
    }

    private void onThemeReset() {
        applyTheme(themeMode, LauncherTheme.accentFor(themeMode));
        LauncherConfig.clearThemeColor();
    }

    // ===== 离线用户名 =====

    /** 打开改名对话框（铅笔 / 点「离线模式 · xxx」都走这里）。 */
    public RenameDialog openRenameDialog() {
        if (renameDialog != null && renameDialog.stage().isShowing()) {
            return renameDialog;
        }
        renameDialog = new RenameDialog(window(), controller.username(), this::applyOfflineUsername);
        renameDialog.show();
        return renameDialog;
    }

    /**
     * 保存新的离线用户名：写配置 + 立刻刷新账号区和启动区。
     *
     * <p>离线 UUID 是按名字算的，所以这里只改名字，不改已安装版本 / 存档；
     * 提示里说明「下次启动游戏即用新名字」。</p>
     *
     * <p>同时把<b>旧名字和新名字都记进离线账号历史</b>（{@link OfflineAccountHistory}）：
     * 旧名字不记的话，用户改完名就再也算不回原来那个 UUID 了（{@code AccountInfo.offlineUuid}），
     * 原来身份下的物品栏 / 成就也就找不回来。</p>
     */
    public void applyOfflineUsername(String name) {
        String previous = controller.username();
        controller.setOfflineUsername(name);
        LauncherConfig.saveOfflineUsername(controller.username());
        // 旧名字留档（等于当前名字时不用重复记，touch 本来也会去重）
        if (previous != null && !previous.isBlank()) {
            offlineHistory.touch(previous);
        }
        offlineHistory.touch(controller.username());
        if (!account.isMicrosoftLoggedIn()) {
            account.setOfflineUser(controller.username());
        }
        account.setHint("离线用户名已改为 " + controller.username() + "（下次启动游戏即用新名字）");
    }

    // ===== 离线账号历史 =====

    /**
     * 打开「离线账号历史」浮层（左栏「历史」按钮 / 预览脚本都走这里）。
     *
     * <p>浮层里点某一项 → {@link #switchToOfflineAccount(String)}，等价于改名。</p>
     */
    public OfflineHistoryDialog openOfflineHistory() {
        if (historyDialog != null && historyDialog.stage().isShowing()) {
            return historyDialog;
        }
        historyDialog = new OfflineHistoryDialog(window(), offlineHistory, controller.username(),
                this::switchToOfflineAccount);
        historyDialog.show();
        return historyDialog;
    }

    /**
     * 从历史里切回某个离线账号（等价于改名为该账号）。
     *
     * <p>切过去之后 touch 一次，把这个名字的 lastUsedAt 顶到最新，下次打开历史它排最前面；
     * 切换前的名字不在这里补记——它要么是改名的旧名字（{@link #applyOfflineUsername} 已记），
     * 要么本来就是历史里的条目。</p>
     */
    public void switchToOfflineAccount(String name) {
        if (name == null || name.isBlank()) {
            return;
        }
        String clean = name.strip();
        controller.setOfflineUsername(clean);
        LauncherConfig.saveOfflineUsername(controller.username());
        offlineHistory.touch(controller.username());
        if (!account.isMicrosoftLoggedIn()) {
            account.setOfflineUser(controller.username());
        }
        account.setHint("已切换到离线账号 " + controller.username() + "（下次启动游戏即用这个名字）");
    }

    // ===== 离线皮肤 =====

    /**
     * 打开「离线皮肤」对话框（左栏「皮肤」按钮 / 预览脚本都走这里）。
     *
     * <p>已安装版本列表直接从本类的 {@code installed} 快照给过去：对话框里的版本下拉
     * 与左栏版本选择永远是同一份数据，装完新版本不会再对不上。</p>
     */
    public SkinDialog openSkinDialog() {
        if (skinDialog != null && skinDialog.stage().isShowing()) {
            return skinDialog;
        }
        skinDialog = new SkinDialog(window(), controller, () -> installed);
        skinDialog.show();
        return skinDialog;
    }

    // ===== 微软正版登录 =====

    /** 启动器启动时读本地账号：有正版就显示正版身份（不联网，续期留到真正启动游戏时）。 */
    private void restoreSavedAccount(AccountInfo saved) {
        if (saved == null || !saved.isMicrosoft()) {
            account.setOfflineUser(controller.username());
            return;
        }
        account.setMicrosoftAccount(saved);
        account.setHint("已登录正版：" + saved.username());
    }

    /** 左栏「正版登录」入口（预览脚本也会直接调用，验证无 client_id 时的降级）。 */
    public void requestMicrosoftLogin() {
        startMicrosoftLogin();
    }

    /** 左栏「正版登录」：client_id 未配置前只给明确提示，不引导去设置（设置里已无入口）。 */
    private void startMicrosoftLogin() {
        String clientId = LauncherConfig.microsoftClientId();
        if (clientId == null || clientId.isBlank()) {
            account.setHint("微软正版登录待接入（需要 Azure 应用 client_id），当前请用离线身份");
            return;
        }
        if (loginDialog != null && loginDialog.isShowing()) {
            return;
        }
        LoginDialog.Flow flow = new LoginDialog.Flow() {
            @Override
            public MicrosoftAuth.DeviceCode requestDeviceCode() throws Exception {
                return controller.requestDeviceCode(clientId);
            }

            @Override
            public MicrosoftAuth.PollResult poll(MicrosoftAuth.DeviceCode code) throws Exception {
                return controller.pollMicrosoftToken(clientId, code.deviceCode());
            }

            @Override
            public AccountInfo complete(MicrosoftAuth.DeviceCode code, MicrosoftToken token) throws Exception {
                return controller.completeMicrosoftLogin(clientId, token);
            }
        };
        loginDialog = new LoginDialog(window(), flow, saved -> {
            // 热切换：登录成功后左栏立刻变正版身份；LaunchController 下次启动会重新读
            // account.json（resolveAccount 没有缓存），所以不用重启就能用正版启动。
            account.setMicrosoftAccount(saved);
            account.setHint("已登录正版：" + saved.username() + "，下次启动游戏立即使用正版身份");
        });
        loginDialog.show();
    }

    /** 退出正版登录：删本地账号、左栏回到离线身份（游戏仍可用离线启动）。 */
    private void logoutMicrosoft() {
        controller.logout();
        account.setOfflineUser(controller.username());
        account.setHint("已退出正版登录，当前离线身份 " + controller.username()
                + "（下次启动游戏立即用离线身份）");
    }

    private Window window() {
        return getScene() == null ? null : getScene().getWindow();
    }

    // ===== 空指针彩蛋 =====

    /** 左栏头像连点 7 次触发：先装崩溃 2 秒，再变玩笑（见 EasterEggDialog）。 */
    public EasterEggDialog showEasterEgg() {
        EasterEggDialog dialog = new EasterEggDialog(window());
        dialog.show();
        return dialog;
    }

    // ===== 设置面板 =====

    public void openSettings() {
        launchSettings = LaunchSettings.load();
        settings.setLaunchSettings(launchSettings);
        settings.setGameDir(controller.gameDir().toString());
        settings.setMemoryInfo(MemoryPlanner.totalMemoryMb(),
                modsCount(selected == null ? null : selected.id()));
        settings.setMemoryMb(launchSettings.memoryMb());
        settings.setGameDirSwitchEnabled(!busyAll.get());
        settings.open();
    }

    public void closeSettings() {
        settings.close();
    }

    private void applyMemory(int memoryMb) {
        controller.setMemoryMb(memoryMb);
        LauncherConfig.saveMemoryMb(memoryMb);
        settings.setMemoryMb(controller.memoryMb());
        account.setHint("内存已设为 " + controller.memoryMb() + " MB（下次启动游戏生效）");
    }

    /**
     * 设置面板里任何启动参数变化都会走到这里：存配置 + 更新左栏提示。
     * 真正的注入在 {@link #launchOptions(String)} 里现读，所以下一次启动就生效。
     */
    private void applyLaunchSettings(LaunchSettings.Values values) {
        if (values == null) {
            return;
        }
        launchSettings = values;
        LaunchSettings.save(values);
        controller.setMemoryMb(values.memoryMb());
        int memoryMb = values.effectiveMemoryMb(MemoryPlanner.totalMemoryMb(),
                modsCount(selected == null ? null : selected.id()));
        account.setHint("启动设置已保存：" + MemoryPlanner.gb(memoryMb)
                + (values.ramMode() == LaunchSettings.RamMode.AUTO ? "（自动）" : "")
                + " · " + values.gcMode()
                + (values.fullscreen() ? " · 全屏" : " · " + values.effectiveWidth()
                + "x" + values.effectiveHeight())
                + "（下次启动生效）");
    }

    /** 当前版本实际会用的启动配置（版本级设置优先，自动内存在这里按物理内存 + Mod 数现算）。 */
    private LaunchBuilder.LaunchOptions launchOptions(String versionId) {
        LaunchSettings.Values values = VersionSettings.resolve(versionId, LaunchSettings.load());
        int memoryMb = values.effectiveMemoryMb(MemoryPlanner.totalMemoryMb(), modsCount(versionId));
        return LaunchBuilder.LaunchOptions.of(null,
                memoryMb,
                values.jvmArgs(),
                values.gameArgs(),
                values.gcMode().value(),
                values.effectiveWidth(),
                values.effectiveHeight(),
                values.fullscreen(),
                values.highPerformanceGpu(),
                values.processPriority().key());
    }

    /** 该版本的 mod 数量（版本隔离目录优先，和启动时的 --gameDir 规则一致）。 */
    private int modsCount(String versionId) {
        return MemoryPlanner.countMods(controller.gameDir(), versionId);
    }

    // ===== 启动器可见性 =====

    /** 游戏进程已拉起：按设置保持不变 / 最小化 / 隐藏。 */
    private void onGameStarted(Process process) {
        LaunchSettings.Values values = LaunchSettings.load();
        if (!(window() instanceof Stage stage)) {
            return;
        }
        switch (values.launcherVisible()) {
            case MINIMIZE -> stage.setIconified(true);
            case HIDE -> {
                // 等游戏主窗口真正创建后再隐藏：进程刚起来就藏会让用户看不到启动进度、
                // 「取消游戏」也点不到，还会以为启动器崩了
                account.setHint("游戏正在启动，主窗口出现后启动器会自动隐藏（退出游戏后恢复）");
                waitForGameWindowThenHide(stage, process);
            }
            default -> {
                // 保持不变
            }
        }
    }

    /**
     * 等游戏主窗口出现后再隐藏启动器；进程先退出（启动失败）则不隐藏，5 分钟超时兜底。
     *
     * <p>主判据是窗口检测（{@link GameWindowWatcher}，EnumWindows 按窗口类名找，PCL 同款）；
     * JNA 不可用时退回「只看启动后新写入的日志」。旧日志里有上次的 {@code Backend library}，
     * 所以必须从启动时刻的日志长度往后读，否则会立即误判成窗口已创建。</p>
     */
    private void waitForGameWindowThenHide(Stage stage, Process process) {
        Path log = gameLogPath();
        long[] offset = {logSize(log)};
        boolean windowMode = GameWindowWatcher.isAvailable();
        Thread thread = new Thread(() -> {
            long deadline = System.currentTimeMillis() + 5 * 60_000L;
            while (System.currentTimeMillis() < deadline) {
                if (!process.isAlive()) {
                    // 游戏没起来就退了：不隐藏，让用户留在启动器看错误
                    return;
                }
                if (windowMode) {
                    if (GameWindowWatcher.hasGameWindow(process.pid())) {
                        Platform.runLater(() -> hideForGame(stage));
                        return;
                    }
                } else if (log != null) {
                    long size = logSize(log);
                    if (size < offset[0]) {
                        // 新游戏把 latest.log 截断重写了：从头开始看
                        offset[0] = 0;
                    }
                    if (size > offset[0]) {
                        String fresh = readRange(log, offset[0], size);
                        offset[0] = size;
                        if (fresh.contains("Backend library") || fresh.contains("OpenAL initialized")) {
                            Platform.runLater(() -> hideForGame(stage));
                            return;
                        }
                    }
                }
                try {
                    Thread.sleep(200);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            Platform.runLater(() -> hideForGame(stage));
        }, "npl-wait-game-window");
        thread.setDaemon(true);
        thread.start();
    }

    private static long logSize(Path log) {
        try {
            return log != null && Files.isRegularFile(log) ? Files.size(log) : 0;
        } catch (IOException e) {
            return 0;
        }
    }

    /** 读日志 [from, to) 区间（单次最多 16 KB，避免大日志撑爆内存）。 */
    private static String readRange(Path log, long from, long to) {
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(log.toFile(), "r")) {
            raf.seek(from);
            int length = (int) Math.min(to - from, 16384);
            byte[] buffer = new byte[length];
            raf.readFully(buffer);
            return new String(buffer, java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private void hideForGame(Stage stage) {
        hiddenForGame = true;
        // 藏起来不等于关掉：这条期间不能因为「没有可见窗口」把 JavaFX 关掉
        Platform.setImplicitExit(false);
        stage.hide();
    }

    /** 当前版本的实际游戏目录（隔离版本是 versions/&lt;id&gt;，否则是 .minecraft 根）。 */
    private Path gameLogPath() {
        if (selected == null) {
            return null;
        }
        Path versionDir = controller.gameDir().resolve("versions").resolve(selected.id());
        boolean instance = selected.loaderType() != null
                || Files.isRegularFile(versionDir.resolve("options.txt"))
                || Files.isDirectory(versionDir.resolve("saves"))
                || Files.isDirectory(versionDir.resolve("mods"));
        Path gameDir = instance ? versionDir : controller.gameDir();
        return gameDir.resolve("logs").resolve("latest.log");
    }

    /** 游戏进程退出：隐藏模式把启动器窗口重新打开。 */
    private void onGameExited(int exitCode) {
        if (!hiddenForGame) {
            return;
        }
        hiddenForGame = false;
        if (window() instanceof Stage stage) {
            stage.show();
            stage.setIconified(false);
            stage.toFront();
        }
        Platform.setImplicitExit(true);
    }

    /** 窗口是启动器为了启动游戏自己藏起来的（LauncherApp 的 onHidden 据此跳过 controller.close）。 */
    public boolean isHiddenForGame() {
        return hiddenForGame;
    }

    /** 切换游戏目录：持久化 + 重建 LauncherService + 立刻刷新左栏版本列表与下载中心。 */
    public void switchGameDir(Path dir) {
        if (dir == null) {
            return;
        }
        if (busyAll.get()) {
            account.setHint("正在安装/启动，稍后再切换游戏目录");
            return;
        }
        Path normalized = dir.toAbsolutePath().normalize();
        account.setHint("游戏目录已切换：" + normalized);
        LauncherConfig.saveGameDir(normalized);
        controller.switchGameDir(normalized);
        account.setGameDir(controller.gameDir().toString());
        settings.setGameDir(controller.gameDir().toString());

        installed = List.of();
        selected = null;
        account.setInstalledVersions(List.of());
        account.setSelectedVersion(null);
        reloadInstalled();

        downloadCenter.reset();
        if (downloadCenter.isVisible()) {
            downloadCenter.onShown();
        }
        if (versionSettings.isVisible()) {
            showHome();
        }
        launchBar.reset("已切换游戏目录：" + controller.gameDir());
    }

    // ===== 访问器（预览脚本 / 外部接线用） =====

    public LaunchBar launchBar() {
        return launchBar;
    }

    /** 右侧背景区的像素尺寸：裁剪对话框用它算选框比例。 */
    public BackgroundManager.AreaSize backgroundAreaSize() {
        return new BackgroundManager.AreaSize() {
            @Override
            public double width() {
                double width = rightArea.getWidth();
                return width > 0 ? width : 820;
            }

            @Override
            public double height() {
                double height = rightArea.getHeight();
                return height > 0 ? height : 720;
            }
        };
    }

    /** 背景管理器（预览脚本的恢复默认测试会用到）。 */
    public void bindBackgroundManager(BackgroundManager manager) {
        this.backgroundManager = manager;
    }

    public BackgroundManager backgroundManager() {
        return backgroundManager;
    }

    /** 右侧区域的背景层（BackgroundManager 用它加载/更换背景图）。 */
    public BackgroundView backgroundView() {
        return background;
    }

    public AccountPane accountPane() {
        return account;
    }

    public DownloadCenterView downloadCenter() {
        return downloadCenter;
    }

    public VersionSettingsPage versionSettingsPage() {
        return versionSettings;
    }

    public SettingsOverlay settingsOverlay() {
        return settings;
    }

    public LauncherService.InstalledVersion selectedVersion() {
        return selected;
    }

    public int memoryMb() {
        return controller.memoryMb();
    }

    /** 下一次启动会用的账号身份（预览脚本验证热切换用）。 */
    public String pendingIdentity() {
        return controller.pendingIdentity();
    }

    /** 当前离线用户名。 */
    public String offlineUsername() {
        return controller.username();
    }

    /** 离线账号历史存储（预览脚本读日志 / 造历史用；本身无状态，随时 new 也行）。 */
    public OfflineAccountHistory offlineHistory() {
        return offlineHistory;
    }
}
