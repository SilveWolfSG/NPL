package com.yjx.launcher.ui.preview;

import com.yjx.launcher.loader.LoaderType;
import com.yjx.launcher.ui.AppShell;
import com.yjx.launcher.ui.config.LauncherConfig;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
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
 * 逛一遍主界面 / 下载第一级 / 下载第二级，把 PNG 存到该目录并自动退出。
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

    /** 浮层验证模式：依次打开「版本选择」「版本设置」，并留时间给外部截图。 */
    public static boolean popupEnabled() {
        return enabled() && "true".equalsIgnoreCase(System.getProperty(POPUP_PROPERTY));
    }

    public static void runPopupTest(Stage stage, AppShell shell, Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            log("创建输出目录失败: " + e.getMessage());
        }
        after(2600, () -> {
            shell.home().openVersionPicker();
            after(6000, () -> {
                log("「版本选择」浮层已打开");
                shell.home().openVersionInfo();
                after(8000, () -> {
                    log("「版本设置」浮层已打开，退出");
                    finish();
                });
            });
        });
    }

    public static Path switchTarget() {
        return Path.of(System.getProperty(SWITCH_PROPERTY));
    }

    public static Path outputDir() {
        return Path.of(System.getProperty(PROPERTY));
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

        after(2800, () -> {
            snapshot(stage, dir.resolve("preview-home.png"));

            shell.showDownload();
            await(() -> shell.downloadCenter().loadedProperty().get(), 60_000, "版本清单",
                    () -> after(700, () -> {
                        snapshot(stage, dir.resolve("preview-download.png"));

                        shell.downloadCenter().vanillaPane().selectVersion("1.20.1");
                        // 只自动探测 Fabric，进配置页基本秒出；等它的列表就够了
                        await(() -> shell.downloadCenter().vanillaPane().selectRecommendedLoader(LoaderType.FABRIC),
                                120_000, "Fabric 加载器列表", () -> {
                                    log("已选加载器: "
                                            + shell.downloadCenter().vanillaPane().pendingLoader());
                                    after(500, () -> {
                                        // 图一：四行加载器全貌（Forge/NeoForge 暂不支持、OptiFine 无）
                                        snapshot(stage, dir.resolve("preview-download-config.png"));

                                        // 图二：Fabric 展开，看推荐版本与测试版标记
                                        shell.downloadCenter().vanillaPane().expandLoader(LoaderType.FABRIC);
                                        after(700, () -> {
                                            snapshot(stage, dir.resolve("preview-download-config-fabric.png"));

                                            // 真正跑一次 Fabric 安装，验证状态栏进度链路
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
        });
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
