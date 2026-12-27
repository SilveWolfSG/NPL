package com.yjx.launcher.ui;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.auth.AccountInfo;
import com.yjx.launcher.auth.AccountStore;
import com.yjx.launcher.auth.AccountStoreException;
import com.yjx.launcher.auth.MicrosoftAuth;
import com.yjx.launcher.auth.MicrosoftToken;
import com.yjx.launcher.auth.OfflineAccountHistory;
import com.yjx.launcher.crash.CrashAnalyzer;
import com.yjx.launcher.launch.LaunchBuilder;
import com.yjx.launcher.net.DownloadSource;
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
import com.yjx.launcher.ui.view.CapeDialog;
import com.yjx.launcher.ui.view.CrashReportDialog;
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
import javafx.animation.Animation;
import javafx.animation.FadeTransition;
import javafx.animation.ParallelTransition;
import javafx.animation.TranslateTransition;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.Node;
import javafx.scene.paint.Color;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.stage.WindowEvent;
import javafx.util.Duration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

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
    /** 右侧全屏抽屉：版本选择 / 下载中心 / 版本设置各一个（左上角返回箭头，无胶囊）。 */
    private final com.yjx.launcher.ui.view.RightDrawer versionDrawer =
            new com.yjx.launcher.ui.view.RightDrawer();
    private final com.yjx.launcher.ui.view.RightDrawer downloadDrawer =
            new com.yjx.launcher.ui.view.RightDrawer();
    private final com.yjx.launcher.ui.view.RightDrawer settingsDrawer =
            new com.yjx.launcher.ui.view.RightDrawer();
    /** 启动器全局设置（内存/GC/JVM/主题/目录）的抽屉。 */
    private final com.yjx.launcher.ui.view.RightDrawer appSettingsDrawer =
            new com.yjx.launcher.ui.view.RightDrawer();
    /** 下载详情覆盖层：从右往左拉出，盖住右侧内容区（背景图所在整块），底部状态条保持常驻。 */
    private final StackPane downloadPane = new StackPane();
    /** 拉出下载抽屉的悬浮按钮（右侧内容区右边缘垂直居中，展开后跟着抽屉走到左边缘）。 */
    private final javafx.scene.control.Button expandButton = new javafx.scene.control.Button("‹");
    /** 抽屉外的压暗层（点它收回抽屉）。 */
    private final javafx.scene.layout.Region dim = new javafx.scene.layout.Region();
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
    /** 当前抽屉动画（展开/收起共用）：新动画播放前先停掉旧的，连点不会两个动画并发改同一批节点。 */
    private Animation drawerAnim;
    /** 当前动画是否在往「收起」方向跑：onFinished 里据此判断是否还该隐藏抽屉。 */
    private boolean drawerCollapsing;
    /**
     * 拉出抽屉前的页面快照（null = 主页）。
     *
     * <p>收起时恢复这一页，而不是无条件 showHome()：用户在下载中心 / 版本设置页
     * 点「收起」应该回到原来的页面，而不是被强切回空主页。</p>
     */
    private Node pageBeforeDrawer;

    private Color themeColor = LauncherTheme.DEFAULT_COLOR;
    private LauncherTheme.Mode themeMode = LauncherTheme.DEFAULT_MODE;
    private BackgroundManager backgroundManager;
    private List<LauncherService.InstalledVersion> installed = List.of();
    private LauncherService.InstalledVersion selected;
    private String pendingSelectId;
    private LoginDialog loginDialog;
    /** 当前这一次正版登录的令牌；对话框关闭 / 取消 / 被新登录替换 / 退出登录后作废。 */
    private LoginAttempt activeLogin;
    private RenameDialog renameDialog;
    private OfflineHistoryDialog historyDialog;
    /** 离线皮肤对话框（左栏「皮肤」入口）。 */
    private SkinDialog skinDialog;
    /** 披风对话框（左栏「披风」入口，正版账号）。 */
    private CapeDialog capeDialog;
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
        // 三个功能各自一个全屏抽屉，盖住壁纸那块、从右滑入（不是全屏、不是突然出现）
        downloadDrawer.setContent(downloadCenter, "下载中心");
        settingsDrawer.setContent(versionSettings, "版本设置");
        appSettingsDrawer.setContent(settings, "设置");
        pages.getChildren().addAll(downloadDrawer, settingsDrawer, versionDrawer, appSettingsDrawer);

        // 下载详情是独立的覆盖层（不是 pages 里的页面）：从右往左拉出，盖住右侧内容区。
        // 底部状态条已移除，右侧边缘的胶囊是唯一入口。
        downloadPane.getStyleClass().add("download-pane");
        downloadPane.getChildren().add(downloadProgress);
        downloadPane.setVisible(false);
        downloadPane.setMaxHeight(Double.MAX_VALUE);
        javafx.scene.layout.StackPane.setAlignment(downloadPane, javafx.geometry.Pos.TOP_RIGHT);

        // 抽屉外压暗层：点它收回抽屉
        dim.getStyleClass().add("drawer-dim");
        dim.setVisible(false);
        dim.setOpacity(0);
        dim.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        dim.setOnMouseClicked(e -> collapseDownload());

        // 拉出抽屉的悬浮按钮：右侧边缘垂直居中；抽屉展开后跟着走到抽屉左边缘
        expandButton.getStyleClass().add("expand-drawer-button");
        expandButton.setFocusTraversable(false);
        // 点胶囊永远拉出抽屉：没下载任务时抽屉内容区常驻一行「目前还没有下载内容」（见 expandDownload）
        // 点胶囊切换抽屉：收起动画还没播完时再点是「重新展开」，不是又收一次
        expandButton.setOnAction(e -> {
            if (downloadPane.isVisible() && !drawerCollapsing) {
                collapseDownload();
            } else {
                expandDownload();
            }
        });
        // 背景图只作为右侧区域的底层，左栏是独立纯色，不再被图"盖住一截"
        rightArea.getChildren().addAll(background, pages, dim, downloadPane, expandButton);
        javafx.scene.layout.StackPane.setAlignment(expandButton, javafx.geometry.Pos.CENTER_RIGHT);
        javafx.scene.layout.StackPane.setMargin(expandButton, new javafx.geometry.Insets(0, 14, 0, 0));

        layout.setLeft(account);
        layout.setCenter(rightArea);
        // 底部状态条移除：不再显示 launchBar（对象保留，任务/进度仍经它桥接到抽屉）

        getChildren().addAll(layout, deleteOverlay);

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
        account.setOnOpenVersionPicker(this::openVersionPicker);
        // 设置内容的 ESC / 关闭 → 收起抽屉
        settings.setOnClose(() -> appSettingsDrawer.close());
        // 设置里的 client_id：留空 = 内置公共 ID，填了写配置
        settings.setOnMicrosoftClientIdChanged(id -> LauncherConfig.saveMicrosoftClientId(id));

        // ===== 右侧页面 =====
        downloadCenter.setOnBack(this::showHome);
        downloadCenter.setOnInstalled(id -> {
            downloadCenter.markDirty();
            pendingSelectId = id;
            showHome();
            reloadInstalled();
            // 新下载的版本默认简体中文（设置 → 外观与行为里可关）：
            // 写 options.txt 的 lang 键，第一次启动游戏直接中文，不弹语言选择界面
            if (LauncherConfig.defaultChinese()) {
                String versionId = id;
                Thread worker = new Thread(
                        () -> controller.applyChineseLanguage(versionId), "npl-lang-default");
                worker.setDaemon(true);
                worker.start();
            }
        });
        // 整合包：导入 .mrpack → 后台安装（进度走下载抽屉）
        downloadCenter.setOnImportModpack(path -> {
            downloadCenter.markDirty();
            controller.installModpack(path, launchBar, id -> {
                pendingSelectId = id;
                reloadInstalled();
            });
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
        // 「下载新 Mod」→ 打开下载中心并切到 Mod 页签
        versionSettings.setOnOpenModDownload(() -> {
            showDownload();
            downloadCenter.showMod();
        });
        // Mod 管理里点「更新」→ 查 Modrinth 最新版并下载替换
        versionSettings.setOnUpdateMod(this::updateModFromVersionSettings);
        // 「补全文件」→ 复用现有安装流程（按 SHA1 校验、补下缺失/损坏的文件），
        // 进度由 LaunchBar 桥接到右侧下载抽屉
        versionSettings.setOnRepairFiles(this::repairVersionFiles);
        // 「导出启动脚本」→ 生成 launch.bat（拼命令行要扫 JRE，放后台线程）
        versionSettings.setOnExportLaunchScript(this::exportLaunchScript);

        // ===== 底部状态条（只服务下载中心） =====
        launchBar.setOnTerminate(controller::terminate);
        // 任务开始/进度/完成时把右侧内容区切成下载详情页
        launchBar.setListener(new LaunchBar.Listener() {
            @Override
            public void onTaskStarted(String text) {
                downloadProgress.begin(text);
                expandDownload();
            }

            @Override
            public void onProgress(double fraction, String text) {
                // 不再用「抽屉是否可见」丢弃回调：抽屉收起时任务照样在跑，
                // 进度/完成必须先记进 downloadProgress，展开时才看得到真实状态。
                if (fraction < 0) {
                    downloadProgress.updateIndeterminate(text);
                } else {
                    downloadProgress.update(fraction, text);
                }
            }

            @Override
            public void onFinished(String text, boolean success) {
                // 同上：即使抽屉收起着也要执行 finish()，否则结果丢失，
                // 再展开时 busy 已 false，会被「目前还没有下载内容」覆盖掉。
                // 不自动跳走：下载常常一两秒就完事，自动切页会让用户完全没看到结果。
                // 结果页停留，用户点「返回主界面」或「收起」再走。
                downloadProgress.finish(text, success);
            }
        });
        // 抽屉里的「取消」= 取消安装/下载（core 的 Installer/Downloader 才能真正中断）；
        // 游戏运行中的终止仍走 AccountPane 的「终止游戏」→ controller.terminate()。
        downloadProgress.setOnCancel(this::cancelCurrentTask);
        // 收起 = 只是看一眼（保留上次记录）；「返回主界面」= 结束任务，清空记录
        downloadProgress.setOnCollapse(this::collapseDownload);
        downloadProgress.setOnReturnHome(() -> {
            downloadProgress.clear();
            collapseDownload();
        });
        // 底部状态条已从场景移除；这两个回调是它当年的入口，统一走同一个展开逻辑
        launchBar.setOnExpandDetail(this::expandDownload);
        launchBar.setOnIdleClick(() -> {
            // 没内容时不打开下载区域，只写一句提示
            if (!launchBar.isBusy()) {
                launchBar.setStatus("目前还没有下载内容");
            }
        });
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
        // 热切换：身份偏好持久化（正版令牌保留，随时切回）
        controller.setPreferOffline(LauncherConfig.preferOffline());
        account.setOnLogin(this::startMicrosoftLogin);
        account.setOnLogout(this::logoutMicrosoft);
        account.setOnSwitchToPremium(this::switchAccountToPremium);
        account.setOnSwitchToOffline(this::switchAccountToOffline);
        account.setOnEasterEgg(this::showEasterEgg);
        account.setOnEditOfflineUsername(this::openRenameDialog);
        account.setOnOpenOfflineHistory(this::openOfflineHistory);
        account.setOnOpenSkin(this::openSkinDialog);
        account.setOnOpenProfile(this::openMojangProfile);
        account.setOnOpenCape(this::openCapeDialog);
        controller.loadSavedAccount(this::restoreSavedAccount);

        // ===== 设置浮层 =====
        settings.setOnGameDirChosen(this::switchGameDir);
        settings.setOnMemoryChanged(this::applyMemory);
        settings.setOnLaunchSettingsChanged(this::applyLaunchSettings);
        // 下载源：启动时把配置读进 core 的静态设置（原版 / Mod 各一套），
        // 之后设置页一改就立刻覆盖，不用重启启动器
        pushDownloadSources(downloadSourceValues());
        settings.setOnDownloadSourceChanged(this::applyDownloadSources);
        settings.setDownloadSources(downloadSourceValues());
        settings.setLaunchSettings(launchSettings);
        settings.setMemoryInfo(MemoryPlanner.totalMemoryMb(), 0);
        // 启动参数每次启动现读配置，改完不用重启启动器
        controller.setLaunchOptionsFactory(this::launchOptions);
        controller.setOnGameStarted(this::onGameStarted);
        controller.setOnGameExited(this::onGameExited);
        controller.setOnCrashReport(this::showCrashReport);

        account.setGameDir(controller.gameDir().toString());
        account.setGameDirSupplier(() -> controller.gameDir());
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
        checkRemoteConfig();
    }

    // ===== 远程投送（公告 / 新版本提示）=====

    /** 后台拉远程配置；失败静默，不影响启动和离线使用。 */
    private void checkRemoteConfig() {
        String url = LauncherConfig.remoteConfigUrl();
        if (url == null || url.isBlank()) {
            return;
        }
        Thread thread = new Thread(() -> {
            com.yjx.launcher.remote.RemoteConfig.Config config = null;
            try {
                config = com.yjx.launcher.remote.RemoteConfig.fetch(
                        new com.yjx.launcher.net.Http(), url);
            } catch (Throwable ignored) {
                // 网络失败：下面走缓存
            }
            if (config != null) {
                com.yjx.launcher.remote.RemoteConfig.saveCache(
                        com.yjx.launcher.AppPaths.configDir(), config);
            } else {
                // 拉不到就用上次缓存（离线也能看到上一次的公告）
                config = com.yjx.launcher.remote.RemoteConfig.loadCache(
                        com.yjx.launcher.AppPaths.configDir());
            }
            final com.yjx.launcher.remote.RemoteConfig.Config result = config;
            javafx.application.Platform.runLater(() -> applyRemoteConfig(result));
        }, "remote-config");
        thread.setDaemon(true);
        thread.start();
    }

    /** 应用远程配置：显示第一条未过期公告 + 新版本提示。 */
    private void applyRemoteConfig(com.yjx.launcher.remote.RemoteConfig.Config config) {
        if (config == null) {
            return;
        }
        if (config.announcements() != null) {
            for (com.yjx.launcher.remote.RemoteConfig.Announcement announcement : config.announcements()) {
                if (announcement.title() == null || announcement.title().isBlank()
                        || announcement.expired()) {
                    continue;
                }
                String text = announcement.content() == null || announcement.content().isBlank()
                        ? announcement.title()
                        : announcement.title() + "：" + announcement.content();
                account.setHint(text);
                break;
            }
        }
        com.yjx.launcher.remote.RemoteConfig.UpdateInfo update = config.update();
        if (com.yjx.launcher.remote.RemoteConfig.needsUpdate(
                LauncherConfig.APP_VERSION, update)) {
            showUpdateDialog(update);
        }
    }

    /** 新版本提示：只提示 + 打开下载页，不自动下载/替换（KAMUCL 式）。 */
    private void showUpdateDialog(com.yjx.launcher.remote.RemoteConfig.UpdateInfo update) {
        javafx.scene.control.Alert alert = new javafx.scene.control.Alert(
                javafx.scene.control.Alert.AlertType.INFORMATION);
        alert.initOwner(getScene() == null ? null : getScene().getWindow());
        alert.setTitle("发现新版本");
        alert.setHeaderText("NPL " + update.latest() + " 已发布（当前 " + LauncherConfig.APP_VERSION + "）");
        alert.setContentText(update.notes() == null ? "" : update.notes());
        javafx.scene.control.ButtonType download = new javafx.scene.control.ButtonType(
                "前往下载", javafx.scene.control.ButtonBar.ButtonData.YES);
        alert.getButtonTypes().setAll(download, javafx.scene.control.ButtonType.CLOSE);
        alert.showAndWait().ifPresent(button -> {
            if (button == download && update.downloadUrl() != null) {
                openUrl(update.downloadUrl());
            }
        });
    }

    /** 用系统浏览器打开链接（只允许 http/https）。 */
    private static void openUrl(String url) {
        if (url == null || !(url.startsWith("https://") || url.startsWith("http://"))) {
            return;
        }
        // 调默认浏览器可能等 Shell 关联 / 安全软件扫描数百毫秒甚至更久，不能占 JavaFX 线程
        Thread opener = new Thread(() -> {
            try {
                if (java.awt.Desktop.isDesktopSupported()) {
                    java.awt.Desktop.getDesktop().browse(java.net.URI.create(url));
                }
            } catch (Exception ignored) {
                // 打不开浏览器不影响启动器
            }
        }, "npl-open-url");
        opener.setDaemon(true);
        opener.start();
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
        if (busyAll.get() || controller.isBusy()) {
            account.setHint("正在安装/下载/启动，请稍候");
            return;
        }
        account.beginLaunch(version.displayName());
        controller.launch(version.id(), account, account::setHint);
    }

    /**
     * 下载详情抽屉的「取消」：中断正在进行的安装 / 下载。
     *
     * <p>不能只调 {@code terminate()}——安装阶段那只是登记「进程出来再杀」，
     * 下载照跑。这里直接走 {@link LaunchController#cancelInstall()}，
     * 由 core 的 Installer / Downloader 在下一个分块停下。</p>
     */
    private void cancelCurrentTask() {
        account.setHint("正在取消…");
        controller.cancelInstall();
        // 立即反馈：后台可能正卡在 45 秒超时的网络请求里（拉清单/版本 JSON），
        // 不能等它返回才显示结果，否则用户会以为「取消是假的」。
        // 后台线程返回后还会再报一次「已取消」，覆盖同一状态，无副作用。
        if (downloadPane.isVisible()) {
            downloadProgress.finish("已取消安装", false);
        }
    }

    /** 终止当前运行中的游戏（预览脚本 / 外部入口）。 */
    public void terminateGame() {
        controller.terminate();
    }

    // ===== 版本设置：补全文件 / 导出启动脚本 =====

    /**
     * 「补全文件」：走 {@link LaunchController#install} 的现有安装流程
     * （按版本 JSON 里的 SHA1 逐个校验，缺失 / 损坏的重新下载），
     * 进度由 launchBar 桥接到右侧下载抽屉。
     */
    private void repairVersionFiles(String versionId) {
        if (versionId == null || versionId.isBlank()) {
            return;
        }
        // 防重入：安装 / 下载 / 启动期间这条链路自己会拒绝（controller 里的 CAS），
        // 但那会静默什么都不发生，所以先在这里给一句明确提示
        if (busyAll.get() || controller.isBusy()) {
            versionSettings.setActionHint("正在安装 / 下载 / 启动，稍后再补全");
            return;
        }
        controller.install(versionId, launchBar, repairedId ->
                versionSettings.setActionHint("补全完成：" + repairedId
                        + "（缺失 / 损坏的文件已按 SHA1 校验补下）"));
    }

    /**
     * 「导出启动脚本」：生成 {@code versions/<id>/launch.bat}。
     *
     * <p>脚本里只写启动器入口、版本 id、游戏目录、工作目录和导出时确定的模式
     * （见 {@link LaunchController#writeLaunchScript(String)}）：账号、令牌与展开后的
     * 启动命令都不落进脚本，运行脚本时再由启动器入口按当前账号和启动设置解析。</p>
     */
    private void exportLaunchScript() {
        LauncherService.InstalledVersion version = versionSettings.version();
        if (version == null) {
            return;
        }
        String id = version.id();
        Path versionDir = controller.gameDir().resolve("versions").resolve(id);
        if (!Files.isRegularFile(versionDir.resolve(id + ".json"))) {
            versionSettings.setActionHint("该版本还没安装（找不到 " + id + ".json），先安装/启动一次再导出");
            return;
        }
        versionSettings.setActionHint("正在生成启动脚本…");
        // 生成脚本只读写少量本地文件（不扫 JRE、不联网），仍放后台线程，别占 JavaFX 线程
        Thread writer = new Thread(() -> {
            try {
                LaunchController.ExportedLaunchScript exported = controller.writeLaunchScript(id);
                Platform.runLater(() -> versionSettings.setActionHint(
                        "已导出启动脚本：" + exported.script() + "（" + exported.mode().displayName()
                                + "，运行时由本机启动器解析账号）。以前导出的旧脚本可能仍含正版令牌，"
                                + "建议检查并重新导出。"));
            } catch (Throwable t) {
                String message = t.getMessage();
                if (message == null || message.isBlank()) {
                    message = t.getClass().getSimpleName();
                }
                String reason = message;
                Platform.runLater(() -> versionSettings.setActionHint("导出失败：" + reason));
            }
        }, "npl-export-launch-script");
        writer.setDaemon(true);
        writer.start();
    }

    /**
     * Mod 管理里点「更新」：后台查 Modrinth 最新版并下载到 mods，成功后删除旧 jar 并刷新列表。
     */
    private void updateModFromVersionSettings(com.yjx.launcher.mod.ModScanner.ModInfo info) {
        if (selected == null) {
            // 行内「更新」按钮点击时已经切成「更新中…」：没选中版本也要刷新列表把按钮恢复
            versionSettings.refreshMods();
            return;
        }
        // 防重复：上一次更新 / 安装 / 启动还在进行时，再起一条线程会并发写 mods 目录、
        // 互相覆盖下载抽屉进度，先拒绝并恢复那一行的按钮
        if (busyAll.get() || launchBar.isBusy() || controller.isBusy()) {
            account.setHint("正在更新其他 Mod 或执行其他任务，稍候再试");
            versionSettings.refreshMods();
            return;
        }
        String versionId = selected.id();
        String mcVersion = selected.mcVersion();
        com.yjx.launcher.loader.LoaderType loader = selected.loaderType();
        java.util.Set<com.yjx.launcher.loader.LoaderType> loaders =
                loader == null ? java.util.Set.of() : java.util.Set.of(loader);
        Path modsDir = controller.modsDir(versionId);
        // 走 launchBar 的进度桥接：抽屉展开显示下载进度
        launchBar.begin("更新 Mod：" + info.displayName());
        Thread thread = new Thread(() -> {
            try {
                Path newFile = controller.updateMod(info.modId(), mcVersion, loaders, modsDir, launchBar);
                if (newFile != null && !newFile.equals(info.path())) {
                    Files.deleteIfExists(info.path());
                }
                Platform.runLater(() -> {
                    launchBar.showFinished("Mod 已更新：" + info.displayName() + "（重启游戏后生效）", true);
                    versionSettings.refreshMods();
                });
            } catch (Throwable e) {
                String message = e.getMessage();
                if (message == null || message.isBlank()) {
                    message = e.getClass().getSimpleName();
                }
                String reason = message;
                Platform.runLater(() -> {
                    // 失败也要恢复列表（否则那一行的「更新中…」按钮永远卡住）
                    launchBar.showFinished("更新失败：" + reason, false);
                    versionSettings.refreshMods();
                    account.setHint("更新失败：" + reason);
                });
            }
        }, "npl-update-mod");
        thread.setDaemon(true);
        thread.start();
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
        // 版本选择抽屉开着时，切目录 / 列表刷新后同步重建内容。
        // 否则抽屉里还停留在打开那一刻的快照，空目录切回有版本的目录后仍显示「没有版本」
        if (versionDrawer.isOpen()) {
            versionDrawer.setContent(buildVersionPickerPane());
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

    /**
     * 回主界面（右侧不铺任何页面）。
     *
     * <p><b>这里不再隐藏下载抽屉</b>：安装完成时外层是「先 showHome 再刷新列表」，
     * 以前的 hideDownloadPane 会把刚画好的「✓ 安装完成」结果页立刻藏掉，
     * 用户只看到抽屉闪一下。抽屉的隐藏交给显式入口（{@link #collapseDownload()}
     * / 返回主界面按钮 / 点压暗层）。</p>
     */
    public void showHome() {
        closeRightDrawers();
        updateBottomBar();
    }

    public void showDownload() {
        // 再点一次收起（toggle）
        if (downloadDrawer.isOpen()) {
            downloadDrawer.close();
            return;
        }
        hideDownloadPane();
        downloadCenter.onShown();
        openDrawer(downloadDrawer, "下载中心");
        updateBottomBar();
        if (!launchBar.isBusy()) {
            launchBar.setStatus("下载中心 · 先选 Minecraft 版本，再决定加载器");
        }
    }

    /** 打开版本设置页（壁纸那块从右滑入的抽屉；再点一次收起）。 */
    public void openVersionSettings() {
        if (settingsDrawer.isOpen()) {
            settingsDrawer.close();
            return;
        }
        if (selected == null) {
            account.setHint("还没有选择版本");
            return;
        }
        versionSettings.show(selected);
        openDrawer(settingsDrawer, "版本设置");
        updateBottomBar();
    }

    /** 打开「版本选择」抽屉：已安装版本列表，点一行选中并收起；再点一次则收起。 */
    private void openVersionPicker() {
        if (versionDrawer.isOpen()) {
            versionDrawer.close();
            return;
        }
        try {
            versionDrawer.setContent(buildVersionPickerPane());
        } catch (RuntimeException e) {
            // 兜底：配置里路径异常 / 读取失败时也要能打开抽屉切回有效目录，
            // 否则用户会卡在空目录里点什么都不动
            javafx.scene.layout.VBox fallback = new javafx.scene.layout.VBox(12);
            fallback.setPadding(new javafx.geometry.Insets(16));
            javafx.scene.control.Label label = new javafx.scene.control.Label(
                    "读取版本列表失败：" + (e.getMessage() == null ? e.toString() : e.getMessage()));
            label.setWrapText(true);
            javafx.scene.control.Button back = new javafx.scene.control.Button("切回默认游戏目录");
            back.setOnAction(ev -> switchGameDir(LauncherConfig.defaultGameDir()));
            fallback.getChildren().addAll(label, back);
            versionDrawer.setContent(fallback);
        }
        openDrawer(versionDrawer, "版本选择");
    }

    /**
     * 打开抽屉的统一入口。
     * 首次打开：果冻滑入；已有别的抽屉开着（顶替）：旧抽屉从左上往右下消失，
     * 新抽屉从左上展开补上。
     */
    private void openDrawer(com.yjx.launcher.ui.view.RightDrawer target, String title) {
        boolean replacing = false;
        for (com.yjx.launcher.ui.view.RightDrawer drawer
                : new com.yjx.launcher.ui.view.RightDrawer[]{versionDrawer, downloadDrawer,
                        settingsDrawer, appSettingsDrawer}) {
            if (drawer != target && drawer.isOpen()) {
                drawer.wipeOut();
                replacing = true;
            }
        }
        if (replacing) {
            target.wipeIn(title);
        } else {
            target.open(title);
        }
    }

    /** 关闭所有右侧抽屉（各自播滑出动画）。 */
    private void closeRightDrawers() {
        if (versionDrawer.isOpen()) {
            versionDrawer.close();
        }
        if (downloadDrawer.isOpen()) {
            downloadDrawer.close();
        }
        if (settingsDrawer.isOpen()) {
            settingsDrawer.close();
        }
        if (appSettingsDrawer.isOpen()) {
            appSettingsDrawer.close();
        }
    }

    /** 版本选择抽屉内容：已安装版本列表。 */
    private javafx.scene.Node buildVersionPickerPane() {
        javafx.scene.layout.VBox content = new javafx.scene.layout.VBox(12);
        content.setPadding(new javafx.geometry.Insets(12));

        // 游戏目录（对齐 PCL 版本选择：文件夹列表 + 添加已有文件夹 + 导入整合包）
        javafx.scene.control.Label dirTitle = new javafx.scene.control.Label("游戏目录");
        dirTitle.getStyleClass().add("settings-section-title");
        javafx.scene.layout.VBox dirList = new javafx.scene.layout.VBox(6);
        Path currentDir = controller.gameDir();
        for (Path dir : LauncherConfig.gameDirHistory()) {
            javafx.scene.control.Button dirRow = new javafx.scene.control.Button(dir.toString());
            dirRow.getStyleClass().add("version-entry");
            if (currentDir != null && currentDir.equals(dir)) {
                dirRow.getStyleClass().add("version-entry-selected");
            }
            dirRow.setMaxWidth(Double.MAX_VALUE);
            dirRow.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
            // 切目录时抽屉保持打开，由 renderInstalled 重建内容（旧写法先 close 会闪一下，
            // 而且再打开时可能还没加载完，出现「有版本却显示没有」）
            dirRow.setOnAction(e -> switchGameDir(dir));
            dirList.getChildren().add(dirRow);
        }
        javafx.scene.control.Button addDir = new javafx.scene.control.Button("添加已有文件夹");
        addDir.getStyleClass().add("ghost-button");
        addDir.setOnAction(e -> pickGameDirForDrawer());
        javafx.scene.control.Button importPack = new javafx.scene.control.Button("导入整合包");
        importPack.getStyleClass().add("ghost-button");
        importPack.setOnAction(e -> importModpackFromDrawer());
        javafx.scene.layout.HBox dirActions =
                new javafx.scene.layout.HBox(8, addDir, importPack);

        // 已安装版本列表
        javafx.scene.control.Label versionTitle = new javafx.scene.control.Label("已安装版本");
        versionTitle.getStyleClass().add("settings-section-title");
        javafx.scene.layout.VBox list = new javafx.scene.layout.VBox(8);
        if (installed.isEmpty()) {
            javafx.scene.control.Label empty = new javafx.scene.control.Label(
                    "这个目录里还没有安装任何版本。\n点上面「游戏目录」里的其他目录切回去，"
                            + "或点「添加已有文件夹」选一个带版本的 .minecraft。");
            empty.getStyleClass().add("settings-hint");
            empty.setWrapText(true);
            list.getChildren().add(empty);
        } else {
            for (LauncherService.InstalledVersion version : installed) {
                javafx.scene.control.Button row =
                        new javafx.scene.control.Button(version.displayName());
                row.getStyleClass().add("version-entry");
                row.setMaxWidth(Double.MAX_VALUE);
                row.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
                if (selected != null && selected.id().equals(version.id())) {
                    row.getStyleClass().add("version-entry-selected");
                }
                row.setOnAction(e -> {
                    selectVersionById(version.id());
                    versionDrawer.close();
                });
                list.getChildren().add(row);
            }
        }

        content.getChildren().addAll(dirTitle, dirList, dirActions,
                new javafx.scene.control.Separator(), versionTitle, list);
        javafx.scene.control.ScrollPane scroll =
                new javafx.scene.control.ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("settings-scroll");
        return scroll;
    }

    /** 版本选择抽屉里「添加已有文件夹」：选目录后切过去。 */
    private void pickGameDirForDrawer() {
        javafx.stage.DirectoryChooser chooser = new javafx.stage.DirectoryChooser();
        chooser.setTitle("选择 .minecraft 目录");
        Path current = controller.gameDir();
        if (current != null && Files.isDirectory(current)) {
            chooser.setInitialDirectory(current.toFile());
        }
        java.io.File chosen = chooser.showDialog(getScene() == null ? null : getScene().getWindow());
        if (chosen != null) {
            switchGameDir(chosen.toPath());
        }
    }

    /** 版本选择抽屉里「导入整合包」：选 .mrpack 后后台安装。 */
    private void importModpackFromDrawer() {
        javafx.stage.FileChooser chooser = new javafx.stage.FileChooser();
        chooser.setTitle("选择 Modrinth 整合包（.mrpack）");
        chooser.getExtensionFilters().add(
                new javafx.stage.FileChooser.ExtensionFilter("Modrinth 整合包 (*.mrpack)", "*.mrpack"));
        java.io.File file = chooser.showOpenDialog(getScene() == null ? null : getScene().getWindow());
        if (file != null) {
            versionDrawer.close();
            controller.installModpack(file.toPath(), launchBar, id -> {
                pendingSelectId = id;
                reloadInstalled();
            });
        }
    }

    private void showPage(Node page) {
        for (Node child : pages.getChildren()) {
            boolean active = child == page;
            child.setVisible(active);
            child.setManaged(active);
        }
    }

    /**
     * 切页，并在抽屉开着时把这一页记为「收起后要回到的页面」。
     *
     * <p>抽屉开着时右侧页面被压暗层盖住，用户点不到；能在这种时候切页的只有
     * 程序行为（例如安装完成跳主页）。把这类切页同步进快照，收起后的落点才和
     * 抽屉背后的页面一致。</p>
     */
    private void showPageAndRemember(Node page) {
        showPage(page);
        if (downloadPane.isVisible()) {
            pageBeforeDrawer = page;
        }
    }

    /** 当前右侧显示的是哪一页（null = 主页）。 */
    private Node currentPage() {
        for (Node child : pages.getChildren()) {
            if (child.isVisible()) {
                return child;
            }
        }
        return null;
    }

    /** 抽屉宽度：右侧内容区的一半多一点，不占满整块。 */
    private double drawerWidth() {
        double w = rightArea.getWidth();
        if (w <= 0) {
            w = getWidth() * 0.6;
        }
        return Math.max(460, w * 0.55);
    }

    /**
     * 展开下载详情：从右往左拉出抽屉，胶囊跟着走到抽屉左边缘。
     *
     * <p>收起动画还没播完就再点展开时，会停掉旧动画从当前位置拉回来，
     * 不会再出现「两个动画并发改同一批节点」。</p>
     */
    private void expandDownload() {
        if (downloadPane.isVisible() && !drawerCollapsing) {
            return;
        }
        double drawer = drawerWidth();
        if (!downloadPane.isVisible()) {
            // 记住进抽屉前的页面：收起时恢复它（不再强制回主页）
            pageBeforeDrawer = currentPage();
            downloadPane.setVisible(true);
            downloadPane.setTranslateX(drawer);
            downloadPane.setOpacity(0);
            dim.setVisible(true);
            dim.setOpacity(0);
            expandButton.setTranslateX(0);
        } else {
            // 正在收起：保证压暗层回来，再往展开方向拉
            dim.setVisible(true);
        }
        // 只有「没有可显示的状态」时才写空闲提示；任务进行中 / 已完成时展开
        // 必须看到真实进度或结果，不能被它覆盖。任务进行中但没有可见进度时
        //（Mod 单文件下载只走 showIndeterminate），给一句中性提示而不是空白。
        if (!downloadProgress.hasContent()) {
            downloadProgress.showIdle(launchBar.isBusy()
                    ? "正在处理任务…"
                    : "目前还没有下载内容");
        }
        // 展开后胶囊在抽屉左边缘，点它是收回 → 箭头朝右
        expandButton.setText("›");
        downloadPane.setMinWidth(drawer);
        downloadPane.setPrefWidth(drawer);
        downloadPane.setMaxWidth(drawer);

        stopDrawerAnim();
        drawerCollapsing = false;

        TranslateTransition slide = new TranslateTransition(Duration.millis(300), downloadPane);
        slide.setToX(0);
        FadeTransition fade = new FadeTransition(Duration.millis(200), downloadPane);
        fade.setToValue(1);
        FadeTransition dimFade = new FadeTransition(Duration.millis(220), dim);
        dimFade.setToValue(1);
        // 胶囊跟着走到抽屉左边缘
        TranslateTransition pill = new TranslateTransition(Duration.millis(300), expandButton);
        pill.setToX(-(drawer - 28));
        drawerAnim = new ParallelTransition(slide, fade, dimFade, pill);
        drawerAnim.play();
    }

    /**
     * 收起下载详情：抽屉滑回右边，胶囊回到右边缘；任务本身不受影响。
     *
     * <p>收尾只隐藏抽屉、恢复进抽屉前的页面，不再无条件 showHome()——
     * 否则在下载中心 / 版本设置页点「收起」会被强切回空主页。</p>
     */
    private void collapseDownload() {
        if (!downloadPane.isVisible()) {
            hideDownloadPane();
            return;
        }
        stopDrawerAnim();
        drawerCollapsing = true;
        double drawer = drawerWidth();
        TranslateTransition slide = new TranslateTransition(Duration.millis(240), downloadPane);
        slide.setToX(drawer);
        FadeTransition fade = new FadeTransition(Duration.millis(180), downloadPane);
        fade.setToValue(0);
        FadeTransition dimFade = new FadeTransition(Duration.millis(220), dim);
        dimFade.setToValue(0);
        TranslateTransition pill = new TranslateTransition(Duration.millis(240), expandButton);
        pill.setToX(0);
        ParallelTransition anim = new ParallelTransition(slide, fade, dimFade, pill);
        drawerAnim = anim;
        anim.setOnFinished(e -> {
            // 动画期间被新的展开覆盖（或已被强制隐藏）：不能再执行 hide
            if (drawerAnim != anim || !drawerCollapsing || !downloadPane.isVisible()) {
                return;
            }
            drawerAnim = null;
            drawerCollapsing = false;
            hideDownloadPane();
            // 不再恢复「进抽屉前的页面」：现在右侧页面都是独立抽屉，
            // 收起下载进度后下面开着的抽屉（如下载中心）保持原样即可
        });
        anim.play();
    }

    /** 收起抽屉后回到进抽屉前的页面（进抽屉时就在主页就回主页）。 */
    private void restorePageAfterDrawer() {
        Node page = pageBeforeDrawer;
        pageBeforeDrawer = null;
        showPage(page);
    }

    /** 立即隐藏下载覆盖层（显式切页时用，不播退出动画）。 */
    private void hideDownloadPane() {
        stopDrawerAnim();
        drawerCollapsing = false;
        downloadPane.setVisible(false);
        downloadPane.setTranslateX(0);
        downloadPane.setOpacity(1);
        dim.setVisible(false);
        dim.setOpacity(0);
        expandButton.setTranslateX(0);
        expandButton.setVisible(true);
        // 收起后胶囊回到右侧边缘，点它是展开 → 箭头朝左
        expandButton.setText("‹");
    }

    /** 停掉正在播放的抽屉动画（不触发 onFinished 收尾）。 */
    private void stopDrawerAnim() {
        Animation anim = drawerAnim;
        drawerAnim = null;
        if (anim != null) {
            anim.stop();
        }
    }

    /** 底部状态条只在下载中心、或真有下载任务时出现。 */
    private void updateBottomBar() {
        // 抽屉的显隐由 LaunchBar 自己按任务状态管理（有任务才出现，完成 2 秒后收起），
        // 这里不再强制显示，否则又回到「常驻空条」的老样子
    }

    private void updateBusy() {
        // busyAll 是左栏 / 下载中心所有入口的统一忙碌源：
        // account 自己的启动流程 + LaunchBar 的安装/下载。
        // 以前只算这两者时，Mod 单文件下载只调 LaunchBar.showIndeterminate（不动 busy），
        // busyAll 一直是 false，用户在下载期间点启动会把左栏永久卡在「正在启动…」。
        // 现在 LaunchBar.showIndeterminate 会把 busy 置起来，这条链路就通了。
        //
        // 注意：这里故意不把 controller.isBusy() 算进来——controller 的 busy 在
        // worker 的 finally 里复位，晚于 UI 的 showFinished，若在这里读它可能读到
        // 瞬时 true，之后又没有属性变化来重算，会把入口永久锁死。
        // 那个 CAS 窗口由 launchSelected() 里的 controller.isBusy() 直接兜底。
        boolean busy = account.isBusy() || launchBar.isBusy();
        busyAll.set(busy);
        settings.setGameDirSwitchEnabled(!busy);
        // 版本设置页里会写版本文件的入口（补全文件 / 导出启动脚本）跟着一起禁用
        versionSettings.setBusy(busy);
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

    /**
     * 正版「改皮肤 · 改名」：浏览器打开 Minecraft 官网个人资料页
     * （改皮肤 / 改名 / 管理官方披风都在这里）。
     */
    private void openMojangProfile() {
        openUrl("https://www.minecraft.net/zh-hans/profile");
        account.setHint("已在浏览器打开 Minecraft 官网（改皮肤 / 改名 / 披风）");
    }

    /**
     * 正版「披风」：打开启动器内的披风切换对话框。
     *
     * <p>官方披风走 {@code api.minecraftservices.com}（见 {@link com.yjx.launcher.skin.SkinCapeApi}），
     * 点一下就能换，不用去网页。</p>
     */
    private void openCapeDialog() {
        if (!account.isMicrosoftLoggedIn()) {
            account.setHint("换披风需要先登录正版账号");
            return;
        }
        if (capeDialog != null && capeDialog.stage().isShowing()) {
            return;
        }
        capeDialog = new CapeDialog(window(), controller);
        capeDialog.show();
    }

    // ===== 微软正版登录 =====

    /**
     * 启动器启动时读本地账号：有正版就显示正版身份（不联网，续期留到真正启动游戏时）。
     *
     * <p>加载失败（解密失败 / 文件损坏 / 读不出来）不能悄悄当成离线：左栏要明确提示原因。
     * 旧版明文凭据未能加密迁移时账号照常显示，但同样把告警带给用户。没登录过（MISSING）不提示。</p>
     */
    private void restoreSavedAccount(AccountStore.LoadResult result) {
        AccountInfo saved = result == null ? null : AccountStore.toAccountInfo(result.account());
        String problem = result == null ? null : result.message();
        String inlineProblem = problem == null ? null : problem.replace('\r', ' ').replace('\n', '；');
        if (saved == null || !saved.isMicrosoft()) {
            account.setOfflineUser(controller.username());
            if (result != null && inlineProblem != null) {
                if (result.status() == AccountStore.LoadStatus.MISSING) {
                    // 没保存账号（或已退出登录）但旧目录还留着明文副本：只提示处理残留，不冒充读取失败
                    account.setHint("注意：" + inlineProblem);
                } else {
                    account.setHint("已保存的正版账号读取失败：" + inlineProblem + "；当前为离线身份");
                }
            }
            return;
        }
        if (LauncherConfig.preferOffline()) {
            // 正版账号已保存，但用户上次切到了离线身份 —— 保留令牌，左栏显示离线
            account.setOfflineUser(controller.username());
            account.setHint("正版账号已保存（" + saved.username() + "），当前为离线身份，点「正版」可切回"
                    + (inlineProblem == null ? "" : "；注意：" + inlineProblem));
            return;
        }
        account.setMicrosoftAccount(saved);
        account.setHint("已登录正版：" + saved.username()
                + (inlineProblem == null ? "" : "（注意：" + inlineProblem + "）"));
    }

    /** 切到离线身份：保留正版令牌，下次启动游戏立即用离线身份。 */
    private void switchAccountToOffline() {
        if (!account.isMicrosoftLoggedIn()) {
            account.setHint("当前已经是离线身份");
            return;
        }
        controller.setPreferOffline(true);
        LauncherConfig.savePreferOffline(true);
        account.setOfflineUser(controller.username());
        account.setHint("已切换为离线身份 " + controller.username()
                + "（正版账号保留，点「正版」随时切回）");
    }

    /** 切回正版身份：用本地已保存的令牌，无需重新登录。 */
    private void switchAccountToPremium() {
        if (account.isMicrosoftLoggedIn()) {
            account.setHint("当前已经是正版身份");
            return;
        }
        AccountInfo saved = controller.savedMicrosoftAccount();
        if (saved == null || !saved.isMicrosoft()) {
            account.setHint("还没有登录过正版，点「正版登录」开始登录");
            return;
        }
        controller.setPreferOffline(false);
        LauncherConfig.savePreferOffline(false);
        account.setMicrosoftAccount(saved);
        account.setHint("已切换为正版身份 " + saved.username() + "（下次启动游戏使用正版）");
    }

    /** 左栏「正版登录」入口（预览脚本也会直接调用，验证无 client_id 时的降级）。 */
    public void requestMicrosoftLogin() {
        startMicrosoftLogin();
    }

    /** 左栏「正版登录」：设备码流（设置里填自己注册的 Azure client_id）。 */
    private void startMicrosoftLogin() {
        String clientId = controller.clientId();
        if (clientId == null || clientId.isBlank()) {
            account.setHint("正版登录需要 client_id：设置 → 微软正版登录 填写（Azure 免费注册，不用绑卡）");
            return;
        }
        if (loginDialog != null && loginDialog.isShowing()) {
            return;
        }
        // 上一次对话框已经关闭 / 取消，或者旧后台线程还卡在网络请求上：先作废旧尝试
        if (activeLogin != null) {
            activeLogin.cancel();
        }
        LoginAttempt attempt = new LoginAttempt();
        activeLogin = attempt;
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
                if (attempt.isCancelled()) {
                    throw new MicrosoftAuth.AuthException(MicrosoftAuth.AuthErrorKind.OTHER,
                            "login_cancelled", "登录已取消，本次获取的账号未保存");
                }
                // 取消检查一路带到落盘前：关闭窗口后旧线程即使已经换完令牌，也不会写回账号文件
                AccountInfo account = controller.completeMicrosoftLogin(clientId, token, attempt::isCancelled);
                // 正常返回表示服务已经落盘提交；之后再到达的关窗 / 取消不能丢弃这次成功
                attempt.markCommitted();
                return account;
            }
        };
        LoginDialog dialog = new LoginDialog(window(), flow, saved -> {
            if (activeLogin != attempt) {
                if (attempt.isCommitted()) {
                    // 已被新的登录替换或退出登录作废：不直接改界面，按磁盘真实状态同步一次
                    controller.loadSavedAccount(this::restoreSavedAccount);
                }
                return;
            }
            if (!attempt.isCommitted() && attempt.isCancelled()) {
                return;
            }
            // 热切换：登录成功后左栏立刻变正版身份；LaunchController 下次启动会重新读
            // account.json（resolveAccount 没有缓存），所以不用重启就能用正版启动。
            // 同时把身份偏好切回正版，避免登录完仍是离线偏好。
            controller.setPreferOffline(false);
            LauncherConfig.savePreferOffline(false);
            account.setMicrosoftAccount(saved);
            String legacyWarning = controller.legacyAccountWarning();
            account.setHint("已登录正版：" + saved.username() + "，下次启动游戏立即使用正版身份"
                    + (legacyWarning == null ? "" : "；注意：" + legacyWarning));
        });
        // LoginDialog 自己已在 onHidden 里停止轮询；这里再挂一个监听，窗口隐藏（关闭 / 取消 / 成功后自动关窗）时作废本次登录
        dialog.stage().addEventHandler(WindowEvent.WINDOW_HIDDEN, e -> attempt.cancel());
        loginDialog = dialog;
        dialog.show();
    }

    /** 退出正版登录：删本地账号、左栏回到离线身份（游戏仍可用离线启动）。 */
    private void logoutMicrosoft() {
        if (activeLogin != null) {
            activeLogin.cancel();
            // 防止已提交的旧登录回调在退出登录成功后把界面重新显示为正版
            activeLogin = null;
        }
        try {
            controller.logout();
        } catch (AccountStoreException e) {
            // 账号文件没删掉：不能切离线偏好，不能显示已退出，左栏保持已登录并给出原因
            account.setHint("退出登录失败：" + e.getMessage()
                    + "（账号文件未能删除，下次启动可能仍会自动登录，请重试）");
            return;
        }
        controller.setPreferOffline(true);
        LauncherConfig.savePreferOffline(true);
        account.setOfflineUser(controller.username());
        String legacyWarning = controller.legacyAccountWarning();
        account.setHint("已退出正版登录，当前离线身份 " + controller.username()
                + "（下次启动游戏立即用离线身份）"
                + (legacyWarning == null ? "" : "；注意：" + legacyWarning));
    }

    /** 一次微软登录的令牌：对话框关闭 / 取消 / 被新登录替换 / 退出登录时作废，晚到的结果不能再保存或改界面。 */
    private static final class LoginAttempt {
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private volatile boolean committed;

        void cancel() {
            cancelled.set(true);
        }

        boolean isCancelled() {
            return cancelled.get();
        }

        /** 服务已把账号落盘并正常返回：之后关窗 / 取消不能再丢弃这次成功。 */
        void markCommitted() {
            committed = true;
        }

        boolean isCommitted() {
            return committed;
        }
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
        if (appSettingsDrawer.isOpen()) {
            appSettingsDrawer.close();
            return;
        }
        launchSettings = LaunchSettings.load();
        settings.setLaunchSettings(launchSettings);
        settings.setGameDir(controller.gameDir().toString());
        settings.setMemoryInfo(MemoryPlanner.totalMemoryMb(),
                modsCount(selected == null ? null : selected.id()));
        settings.setMemoryMb(launchSettings.memoryMb());
        settings.setGameDirSwitchEnabled(!busyAll.get());
        settings.setMicrosoftClientId(LauncherConfig.microsoftClientId());
        settings.setDownloadSources(downloadSourceValues());
        settings.open();
        openDrawer(appSettingsDrawer, "设置");
    }

    public void closeSettings() {
        appSettingsDrawer.close();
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

    // ===== 下载源（原版 / Mod 各一套）=====

    /** 读配置生成下载源快照（启动时应用 + 设置页回填共用）。 */
    private static SettingsOverlay.DownloadSourceValues downloadSourceValues() {
        return new SettingsOverlay.DownloadSourceValues(
                DownloadSource.Mode.ofKey(LauncherConfig.mojangSourceModeKey()),
                LauncherConfig.mojangSourceBase(),
                DownloadSource.Mode.ofKey(LauncherConfig.modSourceModeKey()),
                LauncherConfig.modSourceBase());
    }

    /** 把快照应用到 core 的静态下载源（只改内存状态，不写配置）。 */
    private static void pushDownloadSources(SettingsOverlay.DownloadSourceValues values) {
        if (values == null) {
            return;
        }
        DownloadSource.setMojangMode(values.mojangMode());
        DownloadSource.setMojangCustomBase(values.mojangBase());
        DownloadSource.setModMode(values.modMode());
        DownloadSource.setModCustomBase(values.modBase());
    }

    /** 设置页改了下载源：立刻生效 + 存配置（镜像失败回退官方的逻辑在 core 的 Downloader 里）。 */
    private void applyDownloadSources(SettingsOverlay.DownloadSourceValues values) {
        if (values == null) {
            return;
        }
        pushDownloadSources(values);
        DownloadSource.Mode mojang = values.mojangMode() == null
                ? DownloadSource.Mode.AUTO : values.mojangMode();
        DownloadSource.Mode mod = values.modMode() == null
                ? DownloadSource.Mode.AUTO : values.modMode();
        LauncherConfig.saveMojangSourceMode(mojang.key());
        LauncherConfig.saveMojangSourceBase(values.mojangBase());
        LauncherConfig.saveModSourceMode(mod.key());
        LauncherConfig.saveModSourceBase(values.modBase());
        account.setHint("下载源已更新：原版 " + mojang.displayName()
                + " · Mod " + mod.displayName() + "（下次下载生效）");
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

    /**
     * 游戏异常退出（退出码非 0）：弹出崩溃分析。
     *
     * <p>结论 + 建议 + 日志片段；「保存完整日志」会生成带版本 / Java / 内存 /
     * Mod 列表的完整报告文件，玩家直接发给别人就能排查。</p>
     */
    private void showCrashReport(CrashAnalyzer.Analysis analysis) {
        if (analysis == null) {
            return;
        }
        CrashReportDialog dialog = new CrashReportDialog(window(), analysis, () -> {
            try {
                String versionId = selected == null ? "" : selected.id();
                return CrashAnalyzer.saveFullLog(controller.gameDirOf(versionId), analysis,
                        versionId, System.getProperty("java.version"), controller.memoryMb());
            } catch (IOException e) {
                // 把真实原因带给弹窗（以前返回 null，界面只能显示「保存失败：未知原因」）
                String reason = e.getMessage() == null || e.getMessage().isBlank()
                        ? e.toString() : e.getMessage();
                throw new java.io.UncheckedIOException(reason, e);
            }
        });
        dialog.show();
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
        account.setGameDirSupplier(() -> controller.gameDir());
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
