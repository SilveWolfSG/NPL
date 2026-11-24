package com.yjx.launcher.ui.preview;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.loader.LoaderType;
import com.yjx.launcher.ui.AppShell;
import com.yjx.launcher.ui.background.BackgroundCropDialog;
import com.yjx.launcher.ui.background.BackgroundStore;
import com.yjx.launcher.ui.config.LauncherConfig;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.image.Image;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.stage.Stage;
import javafx.util.Duration;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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

    private static void snapshot(Stage stage, Path out) {
        try {
            WritableImage image = stage.getScene().snapshot(null);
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
        } catch (Exception e) {
            log("截图失败 " + out + " -> " + e);
        }
    }

    private static void finish() {
        Platform.exit();
        System.exit(0);
    }

    private static void log(String message) {
        System.out.println("[preview] " + message);
    }
}
