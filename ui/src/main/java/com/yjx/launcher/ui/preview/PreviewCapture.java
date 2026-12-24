package com.yjx.launcher.ui.preview;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.auth.AccountInfo;
import com.yjx.launcher.auth.AccountStore;
import com.yjx.launcher.auth.MicrosoftAuth;
import com.yjx.launcher.auth.MicrosoftToken;
import com.yjx.launcher.auth.OfflineAccountHistory;
import com.yjx.launcher.loader.LoaderType;
import com.yjx.launcher.launch.LaunchBuilder;
import com.yjx.launcher.ui.AppShell;
import com.yjx.launcher.ui.auth.LoginDialog;
import com.yjx.launcher.ui.view.EasterEggDialog;
import com.yjx.launcher.ui.view.ModDetailDialog;
import com.yjx.launcher.ui.view.ModDownloadPane;
import com.yjx.launcher.ui.view.OfflineHistoryDialog;
import com.yjx.launcher.ui.view.RenameDialog;
import com.yjx.launcher.ui.background.BackgroundCropDialog;
import com.yjx.launcher.ui.background.BackgroundStore;
import com.yjx.launcher.ui.config.LauncherConfig;
import com.yjx.launcher.ui.config.LaunchSettings;
import com.yjx.launcher.ui.config.LauncherTheme;
import com.yjx.launcher.ui.config.MemoryPlanner;
import com.yjx.launcher.ui.config.UiTheme;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.SnapshotParameters;
import javafx.scene.image.Image;
import javafx.scene.image.PixelReader;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.robot.Robot;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import javafx.util.Duration;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * 开发期截图脚本：设置 {@code -Dylauncher.preview.out=<目录>} 启动应用后会依次
 * 逛一遍启动页 / 版本选择 / 设置 / 版本设置 / 启动与终止 / 下载中心，把 PNG 存到该目录并自动退出。
 *
 * <p>只在系统属性存在时才会被执行，正常启动不影响任何行为。它驱动的是真实的
 * 界面对象（{@link AppShell} 的公开方法），所以截图内容与用户手点一致。</p>
 */
public final class PreviewCapture {

    private static final String PROPERTY = "ylauncher.preview.out";
    private static final String SWITCH_PROPERTY = "ylauncher.preview.switch";
    private static final String POPUP_PROPERTY = "ylauncher.preview.popup";

    private PreviewCapture() {
    }

    public static boolean enabled() {
        String dir = System.getProperty(PROPERTY);
        return dir != null && !dir.isBlank();
    }

    /** 目录切换验证模式：先切到空的默认目录（看空状态），再切到 -Dylauncher.preview.switch 指定的目录。 */
    public static boolean switchEnabled() {
        String target = System.getProperty(SWITCH_PROPERTY);
        return enabled() && target != null && !target.isBlank();
    }

    /** 浮层验证模式：打开版本选择列表与版本设置，并留时间给外部截图。 */
    public static boolean popupEnabled() {
        return enabled() && "true".equalsIgnoreCase(System.getProperty(POPUP_PROPERTY));
    }

    public static Path switchTarget() {
        return Path.of(System.getProperty(SWITCH_PROPERTY));
    }

    public static Path outputDir() {
        return Path.of(System.getProperty(PROPERTY));
    }

    /** 主题重置验证模式：启动时确认主题色已恢复，再点「恢复默认配色」清掉配置键。 */
    public static boolean resetThemeEnabled() {
        return enabled() && "true".equalsIgnoreCase(System.getProperty("ylauncher.preview.resetTheme"));
    }

    /** 无边框窗口 + 空指针彩蛋验证模式。 */
    public static boolean chromeEnabled() {
        return enabled() && "true".equalsIgnoreCase(System.getProperty("ylauncher.preview.chrome"));
    }

    /**
     * 扩充后的设置面板截图模式：{@code -Dylauncher.preview.settingsExt=true}。
     *
     * <p>只把控件填成一组有代表性的值（自动内存 / 调优 G1GC / 1280x720 自定义窗口 /
     * 隐藏启动器 / 中优先级 / 勾选高性能显卡），<b>不提交</b>——预览不该改用户的配置文件。</p>
     */
    public static boolean settingsExtEnabled() {
        return enabled() && ("true".equalsIgnoreCase(System.getProperty("ylauncher.preview.settingsExt"))
                || "true".equalsIgnoreCase(System.getProperty("ylauncher.preview.settings")));
    }

    public static void runSettingsExtPreview(Stage stage, AppShell shell, Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            log("创建输出目录失败: " + e.getMessage());
        }
        LaunchSettings.Values original = LaunchSettings.load();
        after(2600, () -> {
            shell.openSettings();
            after(700, () -> {
                LaunchSettings.Values demo = new LaunchSettings.Values(
                        LaunchSettings.RamMode.AUTO,
                        4096,
                        LaunchSettings.GcMode.G1_TUNED,
                        "",
                        "",
                        true,
                        LaunchSettings.Priority.NORMAL,
                        LaunchSettings.WindowType.CUSTOM,
                        1280,
                        720,
                        LaunchSettings.Visibility.HIDE);
                shell.settingsOverlay().setLaunchSettings(demo);
                shell.settingsOverlay().setMemoryInfo(MemoryPlanner.totalMemoryMb(), 0);
                log("设置面板演示值：自动内存=" + MemoryPlanner.suggestMb(MemoryPlanner.totalMemoryMb(), 0)
                        + "MB · 调优 G1GC · 1280x720 · 隐藏启动器");
                after(700, () -> {
                    snapshot(stage, dir.resolve("preview-settings-ext.png"));
                    log("设置面板截图完成");
                    // 保存链路冒烟：提交一次（写配置）→ 读回来核对 → 再把原值写回去
                    shell.settingsOverlay().applyLaunchSettingsForPreview(demo);
                    LaunchSettings.Values saved = LaunchSettings.load();
                    log("保存后读回：gcMode=" + saved.gcMode() + " window=" + saved.windowType()
                            + " " + saved.windowWidth() + "x" + saved.windowHeight()
                            + " visible=" + saved.launcherVisible()
                            + " gpu=" + saved.highPerformanceGpu()
                            + " ramMode=" + saved.ramMode());

                    // 可见性冒烟：当前是「隐藏，退出后重新打开」，模拟游戏启动/退出各一次
                    verifyLauncherVisibility(stage, shell);
                    // 真正启动时会用到的那份配置（自动内存在这里现算）
                    logPendingLaunchOptions(shell);

                    shell.settingsOverlay().applyLaunchSettingsForPreview(original);
                    log("已还原原配置：gcMode=" + LaunchSettings.load().gcMode()
                            + " window=" + LaunchSettings.load().windowType());
                    shell.closeSettings();
                    finish();
                });
            });
        });
    }

    /** 直接调用 AppShell 的「游戏启动 / 退出」可见性钩子，确认窗口真的藏起来又回来。 */
    private static void verifyLauncherVisibility(Stage stage, AppShell shell) {
        try {
            var started = AppShell.class.getDeclaredMethod("onGameStarted", Process.class);
            started.setAccessible(true);
            var exited = AppShell.class.getDeclaredMethod("onGameExited", int.class);
            exited.setAccessible(true);
            log("启动前 stage.isShowing=" + stage.isShowing());
            started.invoke(shell, (Object) null);
            log("游戏启动后 stage.isShowing=" + stage.isShowing());
            exited.invoke(shell, 0);
            log("游戏退出后 stage.isShowing=" + stage.isShowing());
        } catch (Exception e) {
            log("可见性验证失败: " + e);
        }
    }

    /** 读一份 AppShell.launchOptions(versionId)，确认设置真的进了启动配置。 */
    private static void logPendingLaunchOptions(AppShell shell) {
        try {
            String versionId = shell.selectedVersion() == null
                    ? "1.20.1" : shell.selectedVersion().id();
            var method = AppShell.class.getDeclaredMethod("launchOptions", String.class);
            method.setAccessible(true);
            Object options = method.invoke(shell, versionId);
            Class<?> type = options.getClass();
            log("实际启动配置(version=" + versionId + "): -Xmx" + type.getMethod("maxMemoryMb").invoke(options)
                    + "m · " + type.getMethod("width").invoke(options) + "x"
                    + type.getMethod("height").invoke(options)
                    + " · gcMode=" + type.getMethod("gcMode").invoke(options)
                    + " · fullscreen=" + type.getMethod("fullscreen").invoke(options)
                    + " · gpu=" + type.getMethod("highPerformanceGpu").invoke(options)
                    + " · priority=" + type.getMethod("processPriority").invoke(options));
        } catch (Exception e) {
            log("启动配置读取失败: " + e);
        }
    }

    public static void runChromePreview(Stage stage, AppShell shell, Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            log("创建输出目录失败: " + e.getMessage());
        }
        after(2400, () -> {
            log("窗口尺寸: " + Math.round(stage.getWidth()) + "x" + Math.round(stage.getHeight())
                    + "，最大化=" + stage.isMaximized() + "，标题=" + stage.getTitle());
            // 窗口本身是透明的（圆角 + 阴影），截图时垫一层深色底，否则透明区域在 PNG 里看不出来
            stage.getScene().getRoot().getStyleClass().add("preview-backdrop");
            snapshot(stage, dir.resolve("preview-borderless.png"));

            verifyResize(stage);
            after(700, () -> {
                verifyDrag(stage);
                after(700, () -> {
                    verifyMaximize(stage, dir);
                    after(2400, () -> {
                        verifyMinimize(stage);
                        after(1100, () -> showChromeEgg(stage, shell, dir));
                    });
                });
            });
        });
    }

    /**
     * 验证边缘缩放：直接向场景根派发 MOUSE_PRESSED/DRAGGED/RELEASED（坐标与真实鼠标一致），
     * 走的是 {@link com.yjx.launcher.ui.view.WindowResize} 的同一套 handler。
     * 用同步事件而不是 Robot，是因为自动化环境里 Robot 的鼠标事件不一定能送到窗口。
     */
    private static void verifyResize(Stage stage) {
        Region root = (Region) stage.getScene().getRoot();
        double width = root.getWidth();
        double height = root.getHeight();
        double startW = stage.getWidth();
        double startH = stage.getHeight();
        double startX = stage.getX();
        double startY = stage.getY();

        fireMouse(root, MouseEvent.MOUSE_PRESSED, width - 4, height - 4,
                startX + startW - 4, startY + startH - 4, true);
        fireMouse(root, MouseEvent.MOUSE_DRAGGED, width + 76, height + 56,
                startX + startW + 76, startY + startH + 56, true);
        fireMouse(root, MouseEvent.MOUSE_RELEASED, width + 76, height + 56,
                startX + startW + 76, startY + startH + 56, false);

        log("拖右下角缩放: " + Math.round(startW) + "x" + Math.round(startH)
                + " -> " + Math.round(stage.getWidth()) + "x" + Math.round(stage.getHeight())
                + "，可缩放=" + (stage.getWidth() > startW + 20 && stage.getHeight() > startH + 20));
    }

    /** 验证拖动标题栏移动窗口（同一套 handler，派发屏幕坐标）。 */
    private static void verifyDrag(Stage stage) {
        Node bar = stage.getScene().getRoot().lookup(".title-bar");
        if (bar == null) {
            log("找不到标题栏，跳过拖动验证");
            return;
        }
        double startX = stage.getX();
        double startY = stage.getY();
        fireMouse(bar, MouseEvent.MOUSE_PRESSED, 320, 20, startX + 320, startY + 20, true);
        fireMouse(bar, MouseEvent.MOUSE_DRAGGED, 380, 50, startX + 380, startY + 50, true);
        fireMouse(bar, MouseEvent.MOUSE_RELEASED, 380, 50, startX + 380, startY + 50, false);
        log("拖标题栏: (" + Math.round(startX) + "," + Math.round(startY) + ") -> ("
                + Math.round(stage.getX()) + "," + Math.round(stage.getY()) + ")，可拖动="
                + (Math.abs(stage.getX() - startX) > 10));
    }

    private static void fireMouse(Node target, javafx.event.EventType<MouseEvent> type,
                                  double x, double y, double screenX, double screenY, boolean primaryDown) {
        MouseEvent event = new MouseEvent(type, x, y, screenX, screenY, MouseButton.PRIMARY,
                1, false, false, false, false, primaryDown, false, false, false, false, false, null);
        javafx.event.Event.fireEvent(target, event);
    }

    /** 最小化再还原（关闭按钮走 stage.close，onHidden 里会释放 controller）。 */
    private static void verifyMinimize(Stage stage) {
        stage.setIconified(true);
        after(600, () -> {
            boolean iconified = stage.isIconified();
            stage.setIconified(false);
            after(400, () -> log("最小化再还原: iconified 变化=" + iconified + " -> " + stage.isIconified()));
        });
    }

    /** 双击标题栏最大化/还原（含最大化截图）。 */
    private static void verifyMaximize(Stage stage, Path dir) {
        Node bar = stage.getScene().getRoot().lookup(".title-bar");
        if (bar == null) {
            log("找不到标题栏，跳过多双击验证");
            return;
        }
        fireDoubleClick(bar);
        after(1000, () -> {
            log("双击标题栏: 最大化=" + stage.isMaximized()
                    + " " + Math.round(stage.getWidth()) + "x" + Math.round(stage.getHeight()));
            snapshot(stage, dir.resolve("preview-maximized.png"));
            fireDoubleClick(bar);
            after(1000, () -> log("再次双击还原: 最大化=" + stage.isMaximized()
                    + " " + Math.round(stage.getWidth()) + "x" + Math.round(stage.getHeight())));
        });
    }

    private static void fireDoubleClick(Node target) {
        MouseEvent event = new MouseEvent(MouseEvent.MOUSE_CLICKED, 320, 20, 0, 0, MouseButton.PRIMARY,
                2, false, false, false, false, false, false, false, false, false, false, null);
        javafx.event.Event.fireEvent(target, event);
    }
    private static void showChromeEgg(Stage stage, AppShell shell, Path dir) {
        EasterEggDialog dialog = shell.showEasterEgg();
        dialog.stage().getScene().getRoot().getStyleClass().add("preview-backdrop");
        after(900, () -> {
            log("彩蛋第一段状态（崩溃）");
            snapshot(dialog.stage(), dir.resolve("preview-egg-1.png"));
            after(2200, () -> {
                log("彩蛋第二段状态（玩笑）");
                snapshot(dialog.stage(), dir.resolve("preview-egg-2.png"));
                dialog.close();
                // 最后用标题栏关闭按钮关窗，验证 onHidden 里的 controller.close() 不漏
                Node close = stage.getScene().getRoot().lookup(".title-bar-close");
                if (close instanceof javafx.scene.control.Button button) {
                    log("点击标题栏关闭按钮，验证关窗清理");
                    button.fire();
                } else {
                    log("找不到关闭按钮，直接退出");
                    finish();
                }
                after(2500, PreviewCapture::finish);
            });
        });
    }
    /** Mod 页（五维筛选 + 双源）验证模式。 */
    public static boolean modSearchEnabled() {
        return enabled() && "true".equalsIgnoreCase(System.getProperty("ylauncher.preview.mod2"));
    }

    public static void runModSearchPreview(Stage stage, AppShell shell, Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            log("创建输出目录失败: " + e.getMessage());
        }
        after(2400, () -> {
            shell.showDownload();
            shell.downloadCenter().showMod();
            await(() -> shell.downloadCenter().modPane().installedCount() > 0, 30_000, "已安装版本", () -> {
                ModDownloadPane pane = shell.downloadCenter().modPane();
                log("已安装版本数: " + pane.installedCount() + "，安装到: " + pane.selectedInstallName());
                log("安装提示: " + pane.installHintText());

                // 1) 五维筛选条（先搜出结果，再把下拉展开截图；弹出层是独立窗口，要整屏截）
                pane.setVersionFilter("1.20.1");
                pane.setLoaders(LoaderType.FABRIC);
                pane.setSource("全部");
                pane.setQuery("sodium");
                log("筛选条(搜索前): " + pane.filterStateText());
                pane.search(false);
                await(() -> pane.hitCount() > 0, 60_000, "双源搜索结果", () -> {
                    log("筛选条(结果后): " + pane.filterStateText());
                    log("搜索 sodium: 条数=" + pane.hitCount() + "，总命中=" + pane.totalHits()
                            + "，CurseForge=" + pane.countBySource(true)
                            + "，Modrinth=" + pane.countBySource(false)
                            + "，警告=" + (pane.warningText().isBlank() ? "无" : pane.warningText()));

                    Runnable showFilters = () -> {
                        pane.showFilterPopups();
                        after(900, () -> {
                            snapshotWithPopups(stage, dir.resolve("preview-mod-filter.png"));
                            pane.hideFilterPopups();
                            after(600, () -> modResultsStage(stage, shell, pane, dir));
                        });
                    };

                    if (pane.countBySource(true) == 0 || pane.countBySource(false) == 0) {
                        log("首页只有单一来源，改用热门列表取双源样本");
                        pane.setQuery("");
                        pane.search(false);
                        await(() -> pane.hitCount() > 0, 60_000, "双源热门结果", showFilters);
                    } else {
                        showFilters.run();
                    }
                });
            });
        });
    }

    /** 截图双源结果 → 打开详情截版本列表 → 下载并核对落盘 → 类型筛选对比。 */
    private static void modResultsStage(Stage stage, AppShell shell, ModDownloadPane pane, Path dir) {
        log("结果: 条数=" + pane.hitCount() + "，总命中=" + pane.totalHits()
                + "，CurseForge=" + pane.countBySource(true)
                + "，Modrinth=" + pane.countBySource(false));
        int firstModrinth = pane.firstModrinthIndex();
        if (firstModrinth > 0) {
            // 让「最后一个 CurseForge + 第一个 Modrinth」同框，截图里能看到两种来源标记
            pane.scrollToRow(Math.max(0, firstModrinth - 1));
        }
        after(700, () -> {
            snapshot(stage, dir.resolve("preview-mod-results.png"));

            // 优先用 Modrinth 结果（加载器过滤更严格），避免把别的加载器构建下到 mods 里
            int index = pane.firstModrinthIndex() >= 0 ? pane.firstModrinthIndex() : 0;
            ModDetailDialog dialog = pane.openHit(index);
            if (dialog == null) {
                log("没有结果，退出");
                finish();
                return;
            }
            await(() -> dialog.versionCount() > 0, 60_000, "可用文件列表", () -> {
                log("详情: 可用文件 " + dialog.versionCount() + " 个");
                snapshot(dialog.stage(), dir.resolve("preview-mod-detail2.png"));

                log("按钮状态: " + dialog.downloadStates());
                // 首个文件可能已经装过，clickFirstDownload 会自动跳到第一个「下载」按钮
                dialog.clickFirstDownload();
                await(() -> dialog.statusText().startsWith("已安装")
                                || dialog.statusText().startsWith("下载失败")
                                || dialog.statusText().contains("稍后再下载"),
                        240_000, "文件下载完成", () -> {
                            log("下载后状态: " + dialog.statusText());
                            dialog.close();
                            after(500, () -> {
                                log("mods 目录: " + pane.modsDirPath());
                                log("目录内容: " + pane.listModFiles());

                                // 类型筛选：性能优化，总命中数应与默认类型不同
                                int before = pane.totalHits();
                                pane.setCategoryLabel("性能优化");
                                pane.setQuery("");
                                pane.search(false);
                                await(() -> pane.totalHits() != before, 90_000,
                                        "类型筛选搜索", () -> {
                                            log("类型=性能优化: 总命中=" + pane.totalHits()
                                                    + "（默认类型时 " + before + "）");
                                            snapshot(stage, dir.resolve("preview-mod-category.png"));
                                            shell.applyTheme(LauncherTheme.Mode.DARK, shell.themeColor());
                                            after(800, () -> {
                                                snapshot(stage, dir.resolve("preview-mod-dark.png"));

                                                // 版本下拉可编辑：手输一个不在列表里的版本也能搜
                                                pane.setCategoryLabel("全部");
                                                int categoryTotal = pane.totalHits();
                                                pane.setVersionFilter("1.21.9");
                                                pane.setQuery("");
                                                pane.search(false);
                                                await(() -> pane.totalHits() != categoryTotal, 90_000,
                                                        "手输版本搜索", () -> {
                                                            log("手输版本 1.21.9: 总命中=" + pane.totalHits()
                                                                    + "（可编辑下拉生效）");
                                                            log("Mod 五维筛选预览完成，退出");
                                                            finish();
                                                        });
                                            });
                                        });
                            });
                        });
            });
        });
    }
    /** 登录 UI 验证模式：设置里的 client_id 区块 + 设备码对话框 + 登录后的账号区（全部 mock，不联网）。 */
    public static boolean loginEnabled() {
        return enabled() && "true".equalsIgnoreCase(System.getProperty("ylauncher.preview.login"));
    }

    public static void runLoginPreview(Stage stage, AppShell shell, Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            log("创建输出目录失败: " + e.getMessage());
        }
        MicrosoftAuth.DeviceCode fakeCode = new MicrosoftAuth.DeviceCode(
                "ABCD-1234", "preview-device-code", "https://microsoft.com/link", 900, 5);
        after(2400, () -> {
            log("登录预览：当前 client_id=" + LauncherConfig.microsoftClientId());
            log("启动时账号区: " + shell.accountPane().accountName()
                    + "，正版=" + shell.accountPane().isMicrosoftLoggedIn());

            // 1) 设备码登录对话框（假设备码，不发起网络请求）
            LoginDialog dialog = new LoginDialog(stage, new LoginDialog.Flow() {
                @Override
                public MicrosoftAuth.DeviceCode requestDeviceCode() {
                    return fakeCode;
                }

                @Override
                public MicrosoftAuth.PollResult poll(MicrosoftAuth.DeviceCode code) {
                    return new MicrosoftAuth.Pending("等待在浏览器中完成登录");
                }

                @Override
                public AccountInfo complete(MicrosoftAuth.DeviceCode code, MicrosoftToken token) {
                    throw new IllegalStateException("预览模式不会真正登录");
                }
            }, account -> {
            });
            dialog.showForPreview(fakeCode);
            after(700, () -> {
                snapshot(dialog.stage(), dir.resolve("preview-login.png"));
                log("登录对话框状态文字: " + dialog.statusText());
                dialog.close();

                // 2) 登录后的账号区（假账号，验证正版标记/退出入口的排版）
                AccountInfo fakeAccount = new AccountInfo(
                        "Steve", "00000000000000000000000000000000", "preview-token", "msa", "0");
                shell.accountPane().setMicrosoftAccount(fakeAccount);
                shell.accountPane().setHint("已登录正版：Steve（预览 mock 数据）");
                after(600, () -> {
                    snapshot(stage, dir.resolve("preview-account.png"));

                    // 3) 无 client_id 时点「正版登录」只提示，不再打开设置
                    shell.requestMicrosoftLogin();
                    after(400, () -> {
                        log("无 client_id 时左栏提示: " + shell.accountPane().hintText());
                        log("登录预览完成，退出");
                        finish();
                    });
                });
            });
        });
    }

    public static void runThemeReset(Stage stage, AppShell shell, Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            log("创建输出目录失败: " + e.getMessage());
        }
        after(2600, () -> {
            log("重启后主题色: " + LauncherConfig.themeColor() + "，左栏主题=" + shell.themeColor());
            log("重启后背景: " + describeBackground());
            snapshot(stage, dir.resolve("preview-theme-persisted.png"));
            shell.openSettings();
            after(800, () -> {
                shell.settingsOverlay().resetTheme();
                log("恢复默认后 themeColor=" + LauncherConfig.themeColor());
                shell.backgroundManager().reset();
                log("恢复默认后背景: " + describeBackground());
                shell.closeSettings();
                after(500, () -> {
                    snapshot(stage, dir.resolve("preview-theme-reset.png"));
                    log("主题重置验证完成，退出");
                    finish();
                });
            });
        });
    }
    /** 浮层验证：左栏版本列表展开 + 版本设置页。 */
    public static void runPopupTest(Stage stage, AppShell shell, Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            log("创建输出目录失败: " + e.getMessage());
        }
        after(2600, () -> {
            shell.accountPane().openVersionList();
            after(4000, () -> {
                log("版本列表已展开");
                shell.accountPane().closeVersionList();
                shell.openVersionSettings();
                after(5000, () -> {
                    log("版本设置页已打开，退出");
                    finish();
                });
            });
        });
    }

    /**
     * 验证「切换游戏目录」：先切到一个没有 versions/ 的空目录（应显示空状态、不报错），
     * 再切到目标 .minecraft（应列出里面的全部版本），各截一张图后退出。
     */
    public static void runSwitch(Stage stage, AppShell shell, Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            log("创建输出目录失败: " + e.getMessage());
        }
        Path target = switchTarget();
        log("目录切换验证：空目录 -> " + LauncherConfig.defaultGameDir() + "，目标 -> " + target);

        after(2600, () -> {
            shell.switchGameDir(LauncherConfig.defaultGameDir());
            after(2600, () -> {
                snapshot(stage, dir.resolve("preview-switch-empty.png"));

                shell.switchGameDir(target);
                after(3200, () -> {
                    snapshot(stage, dir.resolve("preview-switch.png"));
                    log("目录切换验证完成，退出");
                    finish();
                });
            });
        });
    }

    public static void run(Stage stage, AppShell shell, Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            log("创建输出目录失败: " + e.getMessage());
        }
        log("预览模式启动，截图输出到 " + dir);
        log("启动主题色: " + LauncherConfig.themeColor());
        log("启动背景: " + describeBackground());

        after(2800, () -> {
            log("启动后选中: " + describe(shell.selectedVersion()));

            Image source = BackgroundStore.defaultImage();
            if (source == null) {
                runHomeFlow(stage, shell, dir);
                return;
            }
            double areaWidth = shell.backgroundAreaSize().width();
            double areaHeight = shell.backgroundAreaSize().height();
            BackgroundCropDialog dialog = new BackgroundCropDialog(stage, source,
                    areaWidth / areaHeight, areaWidth, areaHeight);
            dialog.showForPreview();
            after(900, () -> {
                snapshot(dialog.stage(), dir.resolve("preview-crop.png"));
                dialog.stage().close();

                // 模拟用户在对话框里点「确定」：焦点偏下 + 放大 1.25 倍
                applyFocusBackground(shell, source, 0.5, 0.42, 1.25);
                after(700, () -> {
                    snapshot(stage, dir.resolve("preview-home5.png"));

                    // 拉成明显不同比例，验证焦点重算后仍然居中、不露底
                    log("缩放窗口到 1420x680 验证焦点重算");
                    stage.setWidth(1420);
                    stage.setHeight(680);
                    after(900, () -> {
                        snapshot(stage, dir.resolve("preview-resized.png"));
                        stage.setWidth(1180);
                        stage.setHeight(720);
                        after(600, () -> runHomeFlow(stage, shell, dir));
                    });
                });
            });
        });
    }

    /** 模拟在裁剪对话框点「确定」：存一份测试原图，写焦点/缩放配置并立即应用。 */
    private static void applyFocusBackground(AppShell shell, Image source, double focusX, double focusY, double zoom) {
        Path original = BackgroundStore.customBackgroundDir().resolve("preview-source.png");
        try {
            Files.createDirectories(original.getParent());
            ImageIO.write(toBufferedImage(source), "png", original.toFile());
        } catch (IOException e) {
            log("写测试原图失败: " + e.getMessage());
            return;
        }
        BackgroundStore.saveSettings(original, focusX, focusY, zoom);
        shell.backgroundView().setImage(BackgroundStore.loadFile(original), focusX, focusY, zoom);
        log("已应用背景焦点: focus=(" + focusX + ", " + focusY + ") zoom=" + zoom);
    }

    private static BufferedImage toBufferedImage(Image image) {
        int width = (int) Math.round(image.getWidth());
        int height = (int) Math.round(image.getHeight());
        BufferedImage buffered = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        PixelReader reader = image.getPixelReader();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                buffered.setRGB(x, y, reader.getArgb(x, y));
            }
        }
        return buffered;
    }

    private static String describeBackground() {
        BackgroundStore.FocusSettings settings = BackgroundStore.loadSettings();
        if (settings == null) {
            return "内置默认背景";
        }
        return settings.imagePath() + " focus=(" + settings.focusX() + ", " + settings.focusY()
                + ") zoom=" + settings.zoom();
    }

    /** 左栏版本选择 / 设置 / 主题 / 版本设置页 / 启动终止 / 下载中心。 */
    private static void runHomeFlow(Stage stage, AppShell shell, Path dir) {
            // ===== 左栏版本选择展开 + 切换版本 =====
            shell.accountPane().openVersionList();
            after(700, () -> {
                snapshot(stage, dir.resolve("preview-version-picker.png"));

                var versions = shell.accountPane().installedVersions();
                if (versions.size() > 1) {
                    LauncherService.InstalledVersion first = versions.get(0);
                    LauncherService.InstalledVersion last = versions.get(versions.size() - 1);
                    String current = shell.selectedVersion() == null ? null : shell.selectedVersion().id();
                    String target = last.id().equals(current) ? first.id() : last.id();
                    log("切换版本 -> " + target);
                    shell.accountPane().chooseVersion(target);
                }
                after(600, () -> {
                    log("切换后选中: " + describe(shell.selectedVersion()));
                    snapshot(stage, dir.resolve("preview-version-switched.png"));

                    // ===== 设置浮层 =====
                    shell.openSettings();
                    after(800, () -> {
                        // 顺手验证「内存」能写回（写的是用户配置，脚本结束后由外部恢复）
                        shell.settingsOverlay().setMemoryMb(3072);
                        shell.settingsOverlay().applyMemoryValue();
                        log("内存应用后 controller=" + shell.memoryMb() + " MB");
                        snapshot(stage, dir.resolve("preview-settings.png"));

                        // 验证 ESC 能关掉面板
                        var esc = new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED,
                                "", "", javafx.scene.input.KeyCode.ESCAPE, false, false, false, false);
                        stage.getScene().getRoot().fireEvent(esc);
                        log("ESC 后设置面板 isOpen=" + shell.settingsOverlay().isOpen());

                        // ===== 主题颜色：换一个明显不同的颜色，验证立即生效 + 写配置 =====
                        shell.openSettings();
                        shell.settingsOverlay().selectThemeColor(javafx.scene.paint.Color.web("#3B2A5A"));
                        log("主题色已写入配置: " + LauncherConfig.themeColor());
                        shell.closeSettings();
                        after(500, () -> {
                            snapshot(stage, dir.resolve("preview-theme.png"));

                            // ===== 版本设置页 =====
                            shell.openVersionSettings();
                            after(900, () -> {
                                snapshot(stage, dir.resolve("preview-version-settings.png"));
                                shell.showHome();
                                after(500, () -> runLaunchSequence(stage, shell, dir));
                            });
                        });
                    });
                });
            });
    }


    /** 启动 -> 截图（启动中 / 运行中）-> 终止 -> 确认左栏回到启动按钮。 */
    private static void runLaunchSequence(Stage stage, AppShell shell, Path dir) {
        log("开始启动: " + describe(shell.selectedVersion()));
        shell.launchSelected();

        // 启动瞬间：左栏应切到「正在启动…」状态区
        after(500, () -> {
            snapshot(stage, dir.resolve("preview-starting.png"));
            log("启动 0.5s 后左栏 busy=" + shell.accountPane().isBusy());
        });

        // 游戏进程拉起后：状态区显示「已启动游戏」
        after(4000, () -> {
            snapshot(stage, dir.resolve("preview-running.png"));
            log("4s 后 busy=" + shell.accountPane().isBusy() + "，准备终止游戏");
            shell.terminateGame();
            await(() -> !shell.accountPane().isBusy(), 60_000, "游戏退出", () -> after(700, () -> {
                snapshot(stage, dir.resolve("preview-terminated.png"));
                log("终止后左栏已回到启动按钮");
                after(300, () -> runDownloadFlow(stage, shell, dir));
            }));
        });
    }

    /** 下载中心回归截图：第一级 / 第二级 / 安装进度 / 安装完成。 */
    private static void runDownloadFlow(Stage stage, AppShell shell, Path dir) {
        shell.showDownload();
        await(() -> shell.downloadCenter().loadedProperty().get(), 60_000, "版本清单",
                () -> after(700, () -> {
                    snapshot(stage, dir.resolve("preview-download.png"));

                    shell.downloadCenter().vanillaPane().selectVersion("1.20.1");
                    await(() -> shell.downloadCenter().vanillaPane().selectRecommendedLoader(LoaderType.FABRIC),
                            120_000, "Fabric 加载器列表", () -> {
                                log("已选加载器: "
                                        + shell.downloadCenter().vanillaPane().pendingLoader());
                                after(500, () -> {
                                    snapshot(stage, dir.resolve("preview-download-config.png"));
                                    shell.downloadCenter().vanillaPane().expandLoader(LoaderType.FABRIC);
                                    after(700, () -> {
                                        snapshot(stage, dir.resolve("preview-download-config-fabric.png"));
                                        shell.downloadCenter().vanillaPane().startDownload();
                                        after(1600,
                                                () -> snapshot(stage, dir.resolve("preview-fabric-installing.png")));
                                        await(() -> !shell.launchBar().isBusy(), 240_000, "Fabric 安装",
                                                () -> after(900, () -> {
                                                    snapshot(stage, dir.resolve("preview-fabric-done.png"));
                                                    log("预览完成，退出");
                                                    finish();
                                                }));
                                    });
                                });
                            });
                }));
    }

    private static String describe(LauncherService.InstalledVersion version) {
        return version == null ? "null" : version.id() + " / " + version.displayName();
    }

    private static void after(long millis, Runnable action) {
        PauseTransition pause = new PauseTransition(Duration.millis(millis));
        pause.setOnFinished(e -> action.run());
        pause.play();
    }

    /** 轮询等待某个条件成立（或超时），条件成立后在 JavaFX 线程继续。 */
    private static void await(BooleanSupplier condition, long timeoutMs, String what, Runnable next) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        poll(condition, deadline, what, next);
    }

    private static void poll(BooleanSupplier condition, long deadline, String what, Runnable next) {
        PauseTransition pause = new PauseTransition(Duration.millis(200));
        pause.setOnFinished(e -> {
            if (condition.getAsBoolean()) {
                next.run();
                return;
            }
            if (System.currentTimeMillis() > deadline) {
                log("等待「" + what + "」超时，继续");
                next.run();
                return;
            }
            poll(condition, deadline, what, next);
        });
        pause.play();
    }

    /**
     * 本次三项 UI 改造的验证模式：
     * <ul>
     *   <li>{@code -Dylauncher.preview.theme=all}：浅色主界面 → 深色主界面 → 离线改名对话框
     *       → 正版/离线切换，并留下「改名 + 深色主题」的持久化状态；</li>
     *   <li>{@code -Dylauncher.preview.theme=verify}：重启后检查上一步的状态是否还在
     *       （名字、主题），再切回浅色并清理测试状态。</li>
     * </ul>
     */
    public static boolean themeEnabled() {
        String value = System.getProperty("ylauncher.preview.theme");
        return enabled() && value != null && !value.isBlank();
    }

    private static boolean themeVerifyOnly() {
        return "verify".equalsIgnoreCase(System.getProperty("ylauncher.preview.theme"));
    }

    public static void runThemePreview(Stage stage, AppShell shell, Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            log("创建输出目录失败: " + e.getMessage());
        }
        if (themeVerifyOnly()) {
            verifyAfterRestart(stage, shell, dir);
            return;
        }
        after(2600, () -> {
            log("==== 启动状态 ====");
            log("配置 themeMode=" + LauncherConfig.themeModeKey()
                    + "，themeColor=" + LauncherConfig.themeColor()
                    + "（旧键已迁移为强调色）");
            log("界面主题=" + UiTheme.mode() + " / 强调色 " + LauncherTheme.toHex(UiTheme.accent()));
            log("离线用户名=" + shell.offlineUsername() + "，下次启动身份=" + shell.pendingIdentity());

            // ---- 1) 浅色主题（默认主题） ----
            shell.openSettings();
            shell.settingsOverlay().selectThemeMode(LauncherTheme.Mode.LIGHT);
            shell.settingsOverlay().selectAccent(LauncherTheme.accentFor(LauncherTheme.Mode.LIGHT));
            after(700, () -> {
                snapshot(stage, dir.resolve("preview-theme-picker.png"));
                shell.closeSettings();
                after(600, () -> {
                    log("浅色：界面=" + UiTheme.mode()
                            + "，配置 themeMode=" + LauncherConfig.themeModeKey());
                    snapshot(stage, dir.resolve("preview-light.png"));
                    // 浅色下右侧页面 / 各种对话框也要协调
                    after(300, () -> lightPagesFlow(stage, shell, dir,
                            () -> lightDialogsFlow(stage, shell, dir,
                                    () -> renameFlow(stage, shell, dir))));
                });
            });
        });
    }

    /** 浅色主题下的版本设置页 + 下载中心（卡片 / 按钮 / 行都要看得清）。 */
    private static void lightPagesFlow(Stage stage, AppShell shell, Path dir, Runnable next) {
        shell.openVersionSettings();
        after(900, () -> {
            snapshot(stage, dir.resolve("preview-light-version-settings.png"));
            shell.showHome();
            shell.showDownload();
            await(() -> shell.downloadCenter().loadedProperty().get(), 20_000,
                    "浅色下载中心的版本清单", () -> after(700, () -> {
                        snapshot(stage, dir.resolve("preview-light-download.png"));
                        log("浅色页面截图完成（版本设置 / 下载中心）");
                        shell.showHome();
                        after(300, next);
                    }));
        });
    }

    /** 浅色主题下的登录对话框 + 空指针彩蛋（对话框跟随主题）。 */
    private static void lightDialogsFlow(Stage stage, AppShell shell, Path dir, Runnable next) {
        MicrosoftAuth.DeviceCode fakeCode = new MicrosoftAuth.DeviceCode(
                "ABCD-1234", "preview-device-code", "https://microsoft.com/link", 900, 5);
        LoginDialog login = new LoginDialog(stage, new LoginDialog.Flow() {
            @Override
            public MicrosoftAuth.DeviceCode requestDeviceCode() {
                return fakeCode;
            }

            @Override
            public MicrosoftAuth.PollResult poll(MicrosoftAuth.DeviceCode code) {
                return new MicrosoftAuth.Pending("等待在浏览器中完成登录");
            }

            @Override
            public AccountInfo complete(MicrosoftAuth.DeviceCode code, MicrosoftToken token) {
                throw new IllegalStateException("预览模式不会真正登录");
            }
        }, account -> {
        });
        login.showForPreview(fakeCode);
        after(800, () -> {
            snapshot(login.stage(), dir.resolve("preview-login-light.png"));
            login.close();
            after(400, () -> {
                EasterEggDialog egg = shell.showEasterEgg();
                after(900, () -> {
                    snapshot(egg.stage(), dir.resolve("preview-egg-light.png"));
                    egg.close();
                    after(400, next);
                });
            });
        });
    }

    // ===== 离线改名 =====
    private static void renameFlow(Stage stage, AppShell shell, Path dir) {
        String before = shell.offlineUsername();
        log("==== 离线改名 ====");
        log("点左栏铅笔入口打开改名对话框（当前 " + before + "）");
        RenameDialog dialog = shell.openRenameDialog();
        after(800, () -> {
            log("对话框已打开：输入框=" + dialog.name() + "，保存按钮禁用=" + dialog.isSaveDisabled());
            dialog.setName("Y");
            after(300, () -> {
                log("非法输入 \"Y\" → " + dialog.errorText());
                snapshot(dialog.stage(), dir.resolve("preview-rename-invalid.png"));
                dialog.setName("YJX_Alex");
                dialog.setAcknowledged(true);
                after(300, () -> {
                    log("合法输入 \"YJX_Alex\"：保存按钮禁用=" + dialog.isSaveDisabled());
                    log("对话框里的换身份警告：" + dialog.warnText());
                    snapshot(dialog.stage(), dir.resolve("preview-rename.png"));
                    dialog.requestSave();
                    after(600, () -> {
                        log("改名后：离线用户名=" + shell.offlineUsername()
                                + "，账号区=" + shell.accountPane().accountName()
                                + "，启动区=" + shell.accountPane().identityText()
                                + "，配置 offlineUsername=" + LauncherConfig.offlineUsername());
                        accountSwitchFlow(stage, shell, dir);
                    });
                });
            });
        });
    }

    // ===== 正版 / 离线热切换 =====
    private static void accountSwitchFlow(Stage stage, AppShell shell, Path dir) {
        log("==== 正版 / 离线热切换 ====");
        log("切换前：账号区正版=" + shell.accountPane().isMicrosoftLoggedIn()
                + "，下次启动身份=" + shell.pendingIdentity());

        // 真实微软登录要联网 + client_id，这里只模拟「登录成功后 account.json 落盘」这一步，
        // 之后验证的是 LaunchController.resolveAccount 的读取路径（无缓存，立刻生效）。
        // 但预览绝不能覆盖或清掉用户的真实登录凭据：本机已有真实账号文件（当前目录或旧版 ~/.ylauncher）
        // 时完全跳过落盘模拟，只验证界面层热切换；没有真实账号时才落假账号，并在下面「退出登录」时清掉。
        boolean realAccountPresent;
        try {
            realAccountPresent = Files.exists(AccountStore.storePath())
                    || Files.exists(com.yjx.launcher.AppPaths.legacyDir().resolve("account.json"));
        } catch (RuntimeException e) {
            realAccountPresent = true; // 判断不了就按「有真实账号」处理：宁可不写，也不能误伤
        }
        AccountInfo fake = new AccountInfo("Steve", "00000000000000000000000000000000",
                "preview-access-token", "msa", "0");
        if (realAccountPresent) {
            log("预览：检测到本机已有真实账号文件，跳过假账号落盘（不覆盖真实凭据），只验证界面层热切换");
        } else {
            try {
                AccountStore.save(new AccountStore.StoredAccount("microsoft", fake.username(), fake.uuid(),
                        fake.accessToken(), "preview-refresh-token", "0", System.currentTimeMillis()));
            } catch (Exception e) {
                // 预览里落盘失败不拦流程：下面照常验证界面上的热切换路径
                log("预览：账号凭据未能加密落盘（" + e.getMessage() + "）");
            }
        }
        // 等价于 LoginDialog 登录成功回调里 AppShell 做的那两句
        shell.accountPane().setMicrosoftAccount(fake);
        shell.accountPane().setHint("已登录正版：Steve，下次启动游戏立即使用正版身份");
        after(700, () -> {
            log("登录后：账号区正版=" + shell.accountPane().isMicrosoftLoggedIn()
                    + "，账号名=" + shell.accountPane().accountName()
                    + "，启动区=" + shell.accountPane().identityText()
                    + "，下次启动身份=" + shell.pendingIdentity());
            snapshotNode(shell.accountPane(), dir.resolve("preview-account-switch.png"));

            // 点左栏真实的「退出登录」按钮 → AppShell.logoutMicrosoft → controller.logout()
            shell.accountPane().fireLogout();
            after(700, () -> {
                log("登出后：账号区正版=" + shell.accountPane().isMicrosoftLoggedIn()
                        + "，账号名=" + shell.accountPane().accountName()
                        + "，启动区=" + shell.accountPane().identityText()
                        + "，下次启动身份=" + shell.pendingIdentity()
                        + "，account.json 还在=" + Files.exists(AccountStore.storePath()));
                snapshotNode(shell.accountPane(), dir.resolve("preview-account-offline.png"));
                after(300, () -> darkThemeFlow(stage, shell, dir));
            });
        });
    }

    // ===== 深色主题：立即生效 + 对话框跟随主题 =====
    private static void darkThemeFlow(Stage stage, AppShell shell, Path dir) {
        shell.openSettings();
        shell.settingsOverlay().selectThemeMode(LauncherTheme.Mode.DARK);
        shell.settingsOverlay().selectAccent(LauncherTheme.accentFor(LauncherTheme.Mode.DARK));
        after(700, () -> {
            shell.closeSettings();
            after(700, () -> {
                log("深色：界面=" + UiTheme.mode()
                        + "，配置 themeMode=" + LauncherConfig.themeModeKey()
                        + "，强调色=" + LauncherTheme.toHex(UiTheme.accent()));
                snapshot(stage, dir.resolve("preview-dark.png"));

                RenameDialog dialog = shell.openRenameDialog();
                after(800, () -> {
                    snapshot(dialog.stage(), dir.resolve("preview-rename-dark.png"));
                    dialog.close();
                    after(400, () -> {
                        log("三项目验证完成，退出（当前持久化：themeMode="
                                + LauncherConfig.themeModeKey() + "，offlineUsername="
                                + LauncherConfig.offlineUsername() + "）");
                        finish();
                    });
                });
            });
        });
    }

    // ===== 重启后检查（第二次启动） =====
    private static void verifyAfterRestart(Stage stage, AppShell shell, Path dir) {
        after(2600, () -> {
            log("==== 重启后检查 ====");
            log("配置：themeMode=" + LauncherConfig.themeModeKey()
                    + "，themeColor=" + LauncherConfig.themeColor()
                    + "，offlineUsername=" + LauncherConfig.offlineUsername());
            log("界面：主题=" + UiTheme.mode() + "，强调色=" + LauncherTheme.toHex(UiTheme.accent()));
            log("账号区名字=" + shell.accountPane().accountName()
                    + "，启动区=" + shell.accountPane().identityText()
                    + "，下次启动身份=" + shell.pendingIdentity());
            snapshot(stage, dir.resolve("preview-restart-dark.png"));

            shell.openSettings();
            shell.settingsOverlay().selectThemeMode(LauncherTheme.Mode.LIGHT);
            shell.settingsOverlay().selectAccent(LauncherTheme.accentFor(LauncherTheme.Mode.LIGHT));
            after(700, () -> {
                shell.closeSettings();
                after(600, () -> {
                    log("切回浅色：界面=" + UiTheme.mode()
                            + "，配置 themeMode=" + LauncherConfig.themeModeKey());
                    snapshot(stage, dir.resolve("preview-restart-light.png"));
                    // 清理测试状态，别把测试用的名字留给用户
                    LauncherConfig.saveOfflineUsername(null);
                    log("已清理 offlineUsername（恢复 user.name 兜底），当前="
                            + LauncherConfig.offlineUsername());
                    log("重启验证完成，退出");
                    finish();
                });
            });
        });
    }

    // ===== 离线账号历史 =====

    private static final String OFFLINE_HISTORY_PROPERTY = "ylauncher.preview.offlineHistory";

    /** 离线账号历史验证模式：{@code =true} 走完整流程，{@code =restart} 只验证重启后历史还在。 */
    public static boolean offlineHistoryEnabled() {
        return enabled() && offlineHistoryMode() != null;
    }

    private static String offlineHistoryMode() {
        String value = System.getProperty(OFFLINE_HISTORY_PROPERTY);
        return value == null || value.isBlank() ? null : value.strip().toLowerCase(java.util.Locale.ROOT);
    }

    public static void runOfflineHistoryPreview(Stage stage, AppShell shell, Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            log("创建输出目录失败: " + e.getMessage());
        }
        if ("restart".equals(offlineHistoryMode())) {
            offlineHistoryRestart(stage, shell, dir);
        } else {
            offlineHistoryStart(stage, shell, dir);
        }
    }

    /** 第一次运行：改名两条 → 历史浮层 → 切回原身份 → 深色 / 空状态 → 还原历史。 */
    private static void offlineHistoryStart(Stage stage, AppShell shell, Path dir) {
        after(2600, () -> {
            log("==== 离线账号历史（第一次运行） ====");
            log("启动时：离线用户名=" + shell.offlineUsername()
                    + "，历史文件=" + OfflineAccountHistory.storePath()
                    + "，历史条数=" + shell.offlineHistory().list().size());
            shell.offlineHistory().clear();
            log("已清空历史文件（模拟第一次用这个功能）");

            if (!"YJX".equals(shell.offlineUsername())) {
                log("当前不是 YJX（" + shell.offlineUsername() + "），先走一次改名把起点设成 YJX");
                shell.applyOfflineUsername("YJX");
                shell.offlineHistory().clear();
            }
            log("改名前：用户名=" + shell.offlineUsername()
                    + "，离线 UUID=" + AccountInfo.offlineUuid(shell.offlineUsername()));

            // 真实的改名路径（和改名对话框保存后走的是同一个方法）
            shell.applyOfflineUsername("YJX_Alex");
            log("改名后：用户名=" + shell.offlineUsername()
                    + "，账号区=" + shell.accountPane().accountName()
                    + "，启动区=" + shell.accountPane().identityText()
                    + "，配置 offlineUsername=" + LauncherConfig.offlineUsername());
            log("改名后历史（应有两条）：" + describeHistory(shell));
            snapshotNode(shell.accountPane(), dir.resolve("preview-offline-pane.png"));

            // 再造两条「以前用过」的记录，让相对时间有层次（等价于历史里真有旧账号）
            long now = System.currentTimeMillis();
            shell.offlineHistory().touch("Steve123", now - ((3L * 24 + 4) * 3600L) * 1000L);
            shell.offlineHistory().touch("Alex_PvP", now - 2L * 3600L * 1000L);
            log("补两条旧记录后：" + describeHistory(shell));

            OfflineHistoryDialog dialog = shell.openOfflineHistory();
            after(900, () -> {
                log("历史浮层已打开：条目=" + dialog.rowCount() + "，" + dialog.currentText());
                for (String row : dialog.rowTexts()) {
                    log("  · " + row);
                }
                snapshot(dialog.stage(), dir.resolve("preview-offline-history.png"));

                log("点列表里的 YJX 行 → 切回原身份");
                dialog.selectAccount("YJX");
                after(900, () -> {
                    log("切换后：用户名=" + shell.offlineUsername()
                            + "，账号区=" + shell.accountPane().accountName()
                            + "，启动区=" + shell.accountPane().identityText()
                            + "，配置 offlineUsername=" + LauncherConfig.offlineUsername());
                    log("切换后提示：" + shell.accountPane().hintText());
                    log("切换后历史：" + describeHistory(shell));
                    snapshotNode(shell.accountPane(), dir.resolve("preview-offline-switched.png"));
                    after(300, () -> offlineHistoryDark(stage, shell, dir));
                });
            });
        });
    }

    /** 深色主题下同一浮层：确认 -np-* 变量都生效。 */
    private static void offlineHistoryDark(Stage stage, AppShell shell, Path dir) {
        shell.openSettings();
        shell.settingsOverlay().selectThemeMode(LauncherTheme.Mode.DARK);
        shell.settingsOverlay().selectAccent(LauncherTheme.accentFor(LauncherTheme.Mode.DARK));
        after(600, () -> {
            shell.closeSettings();
            after(600, () -> {
                log("深色主题：界面=" + UiTheme.mode()
                        + "，强调色=" + LauncherTheme.toHex(UiTheme.accent()));
                OfflineHistoryDialog dark = shell.openOfflineHistory();
                after(900, () -> {
                    snapshot(dark.stage(), dir.resolve("preview-offline-history-dark.png"));
                    log("深色浮层：" + dark.currentText() + "，条目=" + dark.rowCount());
                    dark.close();
                    after(400, () -> offlineHistoryEmpty(stage, shell, dir));
                });
            });
        });
    }

    /** 空状态（浅色）+ 还原历史，别把测试数据留成唯一内容。 */
    private static void offlineHistoryEmpty(Stage stage, AppShell shell, Path dir) {
        shell.openSettings();
        shell.settingsOverlay().selectThemeMode(LauncherTheme.Mode.LIGHT);
        shell.settingsOverlay().selectAccent(LauncherTheme.accentFor(LauncherTheme.Mode.LIGHT));
        after(500, () -> {
            shell.closeSettings();
            shell.offlineHistory().clear();
            OfflineHistoryDialog empty = shell.openOfflineHistory();
            after(900, () -> {
                log("空历史：isEmptyList=" + empty.isEmptyList() + "，文案=" + empty.emptyText());
                snapshot(empty.stage(), dir.resolve("preview-offline-history-empty.png"));
                empty.close();
                after(300, () -> {
                    // 还原成「改名两条」的状态，留给重启验证
                    long now = System.currentTimeMillis();
                    shell.offlineHistory().touch("YJX_Alex", now - 5L * 60L * 1000L);
                    shell.offlineHistory().touch(shell.offlineUsername());
                    log("还原后历史：" + describeHistory(shell));
                    log("第一次运行完成，退出（历史文件已落盘，下一步重启验证）");
                    finish();
                });
            });
        });
    }

    /** 第二次运行：进程重开，只确认历史还在 + 仍能切换。 */
    private static void offlineHistoryRestart(Stage stage, AppShell shell, Path dir) {
        after(2600, () -> {
            log("==== 重启后检查（第二次运行） ====");
            log("配置 offlineUsername=" + LauncherConfig.offlineUsername()
                    + "，账号区=" + shell.accountPane().accountName()
                    + "，启动区=" + shell.accountPane().identityText());
            log("历史文件存在=" + Files.isRegularFile(OfflineAccountHistory.storePath())
                    + "，路径=" + OfflineAccountHistory.storePath());
            log("重启后历史：" + describeHistory(shell));

            OfflineHistoryDialog dialog = shell.openOfflineHistory();
            after(900, () -> {
                for (String row : dialog.rowTexts()) {
                    log("  · " + row);
                }
                snapshot(dialog.stage(), dir.resolve("preview-offline-restart.png"));

                log("重启后从历史切到 YJX_Alex");
                dialog.selectAccount("YJX_Alex");
                after(900, () -> {
                    log("切换后：用户名=" + shell.offlineUsername()
                            + "，账号区=" + shell.accountPane().accountName()
                            + "，启动区=" + shell.accountPane().identityText()
                            + "，配置 offlineUsername=" + LauncherConfig.offlineUsername());
                    log("切换后历史：" + describeHistory(shell));
                    snapshotNode(shell.accountPane(), dir.resolve("preview-offline-restart-switched.png"));
                    // 测试完把测试用的名字从配置里清掉（历史文件保留，作为功能证据）
                    LauncherConfig.saveOfflineUsername(null);
                    log("已清理 offlineUsername（回到 user.name 兜底），当前="
                            + LauncherConfig.offlineUsername());
                    log("重启验证完成，退出");
                    finish();
                });
            });
        });
    }

    private static String describeHistory(AppShell shell) {
        List<OfflineAccountHistory.OfflineAccount> entries = shell.offlineHistory().list();
        if (entries.isEmpty()) {
            return "空";
        }
        StringBuilder sb = new StringBuilder(String.valueOf(entries.size())).append(" 条：");
        for (int i = 0; i < entries.size(); i++) {
            OfflineAccountHistory.OfflineAccount account = entries.get(i);
            if (i > 0) {
                sb.append("；");
            }
            sb.append(account.name())
                    .append("(").append(OfflineHistoryDialog.shortUuid(account.uuid())).append("… ")
                    .append(OfflineHistoryDialog.relativeTime(account.lastUsedAt())).append(")");
        }
        return sb.toString();
    }

    private static void snapshot(Stage stage, Path out) {
        try {
            write(stage.getScene().snapshot(null), out);
        } catch (Exception e) {
            log("截图失败 " + out + " -> " + e);
        }
    }

    /** 只截某个节点（例如左栏账号区），背景透明处保留该节点自己画的颜色。 */
    private static void snapshotNode(Node node, Path out) {
        try {
            SnapshotParameters params = new SnapshotParameters();
            params.setFill(javafx.scene.paint.Color.TRANSPARENT);
            write(node.snapshot(params, null), out);
        } catch (Exception e) {
            log("截图失败 " + out + " -> " + e);
        }
    }

    /**
     * 场景截图 + 把所有弹层窗口（ComboBox / MenuButton 的 popup）按屏幕坐标合成上去。
     *
     * <p>JavaFX 的下拉弹层是独立 Window，{@code stage.getScene().snapshot()} 截不到；
     * 这台机器上整屏抓图又会被前台窗口挡掉，所以直接对每个 popup 的 scene 各截一张，
     * 再按 {@code popup.getX() - stage.getX()} 偏移做 alpha 混合。</p>
     */
    private static void snapshotWithPopups(Stage stage, Path out) {
        try {
            WritableImage base = stage.getScene().snapshot(null);
            int width = (int) base.getWidth();
            int height = (int) base.getHeight();
            WritableImage result = new WritableImage(width, height);
            PixelReader baseReader = base.getPixelReader();
            PixelWriter writer = result.getPixelWriter();
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    writer.setArgb(x, y, baseReader.getArgb(x, y));
                }
            }

            for (javafx.stage.Window window : javafx.stage.Window.getWindows()) {
                if (window == stage || !window.isShowing() || window.getScene() == null) {
                    continue;
                }
                WritableImage popup = window.getScene().snapshot(null);
                int offsetX = (int) Math.round(window.getX() - stage.getX());
                int offsetY = (int) Math.round(window.getY() - stage.getY());
                PixelReader popupReader = popup.getPixelReader();
                int popupWidth = (int) popup.getWidth();
                int popupHeight = (int) popup.getHeight();
                for (int y = 0; y < popupHeight; y++) {
                    int targetY = offsetY + y;
                    if (targetY < 0 || targetY >= height) {
                        continue;
                    }
                    for (int x = 0; x < popupWidth; x++) {
                        int targetX = offsetX + x;
                        if (targetX < 0 || targetX >= width) {
                            continue;
                        }
                        int argb = popupReader.getArgb(x, y);
                        int alpha = (argb >>> 24) & 0xFF;
                        if (alpha == 0) {
                            continue;
                        }
                        if (alpha == 255) {
                            writer.setArgb(targetX, targetY, argb);
                            continue;
                        }
                        int below = baseReader.getArgb(targetX, targetY);
                        int r = blend((argb >> 16) & 0xFF, (below >> 16) & 0xFF, alpha);
                        int g = blend((argb >> 8) & 0xFF, (below >> 8) & 0xFF, alpha);
                        int b = blend(argb & 0xFF, below & 0xFF, alpha);
                        writer.setArgb(targetX, targetY, (255 << 24) | (r << 16) | (g << 8) | b);
                    }
                }
            }
            write(result, out);
        } catch (Throwable t) {
            log("弹层合成截图失败（退回场景截图）: " + t);
            snapshot(stage, out);
        }
    }

    private static int blend(int top, int bottom, int alpha) {
        return (top * alpha + bottom * (255 - alpha)) / 255;
    }
    private static void write(WritableImage image, Path out) throws IOException {
        int width = (int) image.getWidth();
        int height = (int) image.getHeight();
        BufferedImage buffered = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        PixelReader reader = image.getPixelReader();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                buffered.setRGB(x, y, reader.getArgb(x, y));
            }
        }
        if (out.getParent() != null) {
            Files.createDirectories(out.getParent());
        }
        ImageIO.write(buffered, "png", out.toFile());
        log("已保存 " + out);
    }

    private static void finish() {
        Platform.exit();
        System.exit(0);
    }

    private static void log(String message) {
        System.out.println("[preview] " + message);
    }
}
