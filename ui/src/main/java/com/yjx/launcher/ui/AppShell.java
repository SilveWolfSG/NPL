package com.yjx.launcher.ui;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.ui.config.LauncherConfig;
import com.yjx.launcher.ui.view.AccountPane;
import com.yjx.launcher.ui.view.DownloadCenterView;
import com.yjx.launcher.ui.view.HomeView;
import com.yjx.launcher.ui.view.LaunchBar;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.StackPane;

import java.nio.file.Path;

/**
 * 应用外壳：左账号栏 / 中间「启动页 ↔ 下载中心」整页切换 / 底部状态条。
 *
 * <p>启动页与下载中心是同一个 {@link StackPane} 里的两张页面，同一时刻只有一张
 * visible + managed；下载是独立区域，启动页不再展示官方版本清单。</p>
 *
 * <p>游戏目录切换在这里收口：持久化 → {@link LaunchController#switchGameDir(Path)}
 * 重建 LauncherService → 刷新启动页并让下载中心标记为需要重新加载。</p>
 */
public final class AppShell extends BorderPane {

    private final LaunchController controller;
    private final AccountPane account;
    private final LaunchBar launchBar = new LaunchBar();
    private final HomeView home;
    private final DownloadCenterView downloadCenter;
    private final StackPane center = new StackPane();

    public AppShell(LaunchController controller, AccountPane account) {
        this.controller = controller;
        this.account = account;
        getStyleClass().addAll("app-content", "app-shell");

        home = new HomeView(controller, launchBar);
        downloadCenter = new DownloadCenterView(controller, launchBar);
        center.getChildren().addAll(home, downloadCenter);
        showHome();

        setLeft(account);
        setCenter(center);
        setBottom(launchBar);

        home.setOnOpenDownload(this::showDownload);
        home.setOnSelectionChanged(this::onSelectionChanged);
        downloadCenter.setOnBack(this::showHome);
        downloadCenter.setOnInstalled(id -> {
            downloadCenter.markDirty();
            showHome();
            home.reloadThenSelect(id);
        });
        launchBar.setOnIdle(() -> {
            if (home.isVisible()) {
                home.reload();
            }
        });
        launchBar.setOnTerminate(controller::terminate);
        account.setOnChooseGameDir(this::switchGameDir);
        account.bindChooseGameDirDisabled(launchBar.busyProperty());
    }

    /** 首次进入：读本地已安装版本，并恢复上次选中的版本。 */
    public void start() {
        String saved = LauncherConfig.savedSelectedVersion();
        if (saved != null && !saved.isBlank()) {
            home.reloadThenSelect(saved);
        } else {
            home.reload();
        }
    }

    public LaunchBar launchBar() {
        return launchBar;
    }

    public HomeView home() {
        return home;
    }

    public DownloadCenterView downloadCenter() {
        return downloadCenter;
    }

    public void showHome() {
        home.setVisible(true);
        home.setManaged(true);
        downloadCenter.setVisible(false);
        downloadCenter.setManaged(false);
        if (!launchBar.isBusy()) {
            launchBar.setStatus(statusFor(home.selectedVersion()));
        }
    }

    public void showDownload() {
        home.setVisible(false);
        home.setManaged(false);
        downloadCenter.setVisible(true);
        downloadCenter.setManaged(true);
        downloadCenter.onShown();
        if (!launchBar.isBusy()) {
            launchBar.setStatus("下载中心 · 先选 Minecraft 版本，再决定加载器");
        }
    }

    private void onSelectionChanged(LauncherService.InstalledVersion version) {
        if (!launchBar.isBusy()) {
            launchBar.setStatus(statusFor(version));
        }
        // 记住选择，下次打开启动器直接回到这个版本
        if (version != null) {
            LauncherConfig.saveSelectedVersion(version.id());
        }
    }

    private static String statusFor(LauncherService.InstalledVersion version) {
        return version == null
                ? LaunchBar.IDLE_STATUS
                : "已选择 " + version.displayName() + " · 点击「启动游戏」开始";
    }

    /** 切换游戏目录：持久化 + 重建 LauncherService + 立刻刷新启动页与下载中心。 */
    public void switchGameDir(Path dir) {
        if (dir == null) {
            return;
        }
        if (launchBar.isBusy()) {
            account.setHint("正在安装/启动，稍后再切换游戏目录");
            return;
        }
        Path normalized = dir.toAbsolutePath().normalize();
        account.setHint("游戏目录已切换：" + normalized);
        LauncherConfig.saveGameDir(normalized);
        controller.switchGameDir(normalized);
        account.setGameDir(controller.gameDir().toString());

        home.reset();
        home.reload();
        downloadCenter.reset();
        if (downloadCenter.isVisible()) {
            downloadCenter.onShown();
        }
        launchBar.reset("已切换游戏目录：" + controller.gameDir());
        if (home.isVisible()) {
            launchBar.setStatus(statusFor(home.selectedVersion()));
        }
    }
}
