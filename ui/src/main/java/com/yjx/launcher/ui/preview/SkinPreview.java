package com.yjx.launcher.ui.preview;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.skin.SkinInfo;
import com.yjx.launcher.skin.SkinResult;
import com.yjx.launcher.skin.SkinStore;
import com.yjx.launcher.ui.LaunchController;
import com.yjx.launcher.ui.config.LauncherTheme;
import com.yjx.launcher.ui.config.UiTheme;
import com.yjx.launcher.ui.view.SkinDialog;
import javafx.animation.PauseTransition;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.image.Image;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import javafx.util.Duration;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 「离线皮肤」对话框的独立截图 / 冒烟脚本（开发期工具，正常启动不涉及）。
 *
 * <p>用法（不依赖主程序入口，也不碰 {@code PreviewCapture} 那套主界面脚本）：</p>
 * <pre>
 * java -cp "ui/build/install/ui/lib/*" com.yjx.launcher.ui.preview.SkinPreview \
 *      -Dylauncher.skin.preview.out=ui \
 *      -Dylauncher.skin.preview.gameDir=&lt;测试游戏目录&gt;
 * </pre>
 *
 * <p>它做四件事，每一步都把关键文本打到 stdout 方便断言：</p>
 * <ol>
 *   <li>皮肤库空时现场画一张 64×64 测试皮肤导入（保证截图里列表不空）；</li>
 *   <li>选 1.19.2 → 截图 {@code preview-skin.png}（资源包路线）；</li>
 *   <li>选一个装了 CustomSkinLoader 的 1.20.1-Fabric → 点「应用」→ 截图
 *       {@code preview-skin-applied.png}（1.19.3+ 路线 + 成功提示）；</li>
 *   <li>切浅色主题再截一张 {@code preview-skin-light.png}，确认浅色下也正常。</li>
 * </ol>
 */
public final class SkinPreview extends Application {

    private static final String OUT_PROPERTY = "ylauncher.skin.preview.out";
    private static final String GAME_DIR_PROPERTY = "ylauncher.skin.preview.gameDir";

    /** 测试皮肤文件名（导入到 ~/.nullpointer/skins）。 */
    private static final String TEST_SKIN = "NPL-测试皮肤";

    private LaunchController controller;
    private SkinDialog dialog;
    private Path outDir;
    private List<LauncherService.InstalledVersion> installed = List.of();

    public static void main(String[] args) {
        launch(args);
    }

    @Override
    public void start(Stage stage) {
        outDir = Path.of(property(OUT_PROPERTY, "ui"));
        Path gameDir = Path.of(property(GAME_DIR_PROPERTY, ".")).toAbsolutePath().normalize();
        try {
            Files.createDirectories(outDir);
        } catch (IOException e) {
            log("创建截图目录失败：" + e.getMessage());
        }

        UiTheme.set(LauncherTheme.Mode.DARK, LauncherTheme.accentFor(LauncherTheme.Mode.DARK));

        // 垫一层和主界面同色的「宿主窗口」：对话框是模态子窗，截图时位置/阴影和真实使用一致
        StackPane backdrop = new StackPane();
        backdrop.setStyle("-fx-background-color: -np-bg;");
        Scene scene = new Scene(backdrop, 1180, 720);
        String css = UiTheme.stylesheet();
        if (css != null) {
            scene.getStylesheets().add(css);
        }
        UiTheme.decorate(backdrop);
        stage.setScene(scene);
        stage.setTitle("NullPointer Launcher · 离线皮肤预览");
        stage.show();

        controller = new LaunchController(gameDir, "YJX", 4096);
        installed = readInstalled(gameDir);
        log("测试游戏目录：" + gameDir);
        log("已安装版本：" + installed.stream().map(LauncherService.InstalledVersion::id).toList());

        dialog = new SkinDialog(stage, controller, () -> installed);
        dialog.show();

        after(700, this::prepareSkinLibrary);
        after(1300, this::shotResourcePackRoute);
        after(1900, this::shotApplySuccess);
        after(2500, this::shotLightTheme);
        after(3200, () -> {
            log("==== 预览结束 ====");
            Platform.exit();
        });
    }

    // ===== 步骤 =====

    /** 皮肤库空时画一张 64×64 测试皮肤导入，并顺手验证「非法尺寸被拒」。 */
    private void prepareSkinLibrary() {
        SkinStore store = dialog.store();
        store.ensureDir();
        log("皮肤库目录：" + store.dir() + "，现有 " + store.list().size() + " 个皮肤");
        if (store.list().isEmpty()) {
            try {
                Path generated = Path.of(System.getProperty("java.io.tmpdir"))
                        .resolve("npl-skin-test-64.png").toAbsolutePath();
                writeTestSkin(generated, 64);
                SkinResult imported = store.importSkin(generated, TEST_SKIN);
                log("导入测试皮肤：" + imported.message());
            } catch (IOException e) {
                log("生成测试皮肤失败：" + e.getMessage());
            }
        }
        // 非法尺寸必须被明确拒绝（32×32 不是合法皮肤）
        try {
            Path bad = Path.of(System.getProperty("java.io.tmpdir"))
                    .resolve("npl-skin-test-invalid-32.png").toAbsolutePath();
            writeTestSkin(bad, 32);
            log("非法 PNG（32×32）导入结果：" + store.importSkin(bad, "非法尺寸").message());
            Files.deleteIfExists(bad);
        } catch (IOException e) {
            log("非法 PNG 用例失败：" + e.getMessage());
        }

        List<SkinInfo> skins = store.list();
        if (!skins.isEmpty()) {
            dialog.selectSkin(skins.get(0).name());
            log("列表：" + dialog.rowTexts());
        }
    }

    /** 1.19.2 及以前：资源包路线。 */
    private void shotResourcePackRoute() {
        dialog.selectVersionById("1.19.2");
        log("[1.19.2] 路线提示：" + dialog.routeText()
                + "，警示样式=" + dialog.routeIsWarning()
                + "，自动安装按钮可见=" + dialog.isInstallButtonVisible());
        snapshot("preview-skin.png");
    }

    /** 1.19.3+：CustomSkinLoader 路线 + 应用成功提示。 */
    private void shotApplySuccess() {
        dialog.selectVersionById("1.20.1-fabric-0.15.11");
        if (dialog.routeText().isBlank()) {
            // 没有那个测试版本时退回任意 >= 1.19.3 的版本，至少把「缺 CSL」文案截出来
            dialog.selectVersionById("1.20.1");
        }
        log("[1.20.1-fabric] 路线提示：" + dialog.routeText()
                + "，自动安装按钮可见=" + dialog.isInstallButtonVisible());
        log("[1.20.1-fabric] 应用结果：" + dialog.applyNow());
        snapshot("preview-skin-applied.png");

        // 顺带把「原版 1.20.1 缺 CSL」的文案打出来（不截图）
        dialog.selectVersionById("1.20.1");
        log("[1.20.1 原版] 路线提示：" + dialog.routeText()
                + "，警示样式=" + dialog.routeIsWarning());
        dialog.selectVersionById("1.20.1-fabric-0.15.11");
    }

    /** 浅色主题：确认皮肤对话框在浅色下也正常。 */
    private void shotLightTheme() {
        UiTheme.set(LauncherTheme.Mode.LIGHT, LauncherTheme.accentFor(LauncherTheme.Mode.LIGHT));
        dialog.selectVersionById("1.19.2");
        dialog.show();
        snapshot("preview-skin-light.png", Color.web("#F2F3F6"));
        log("[浅色] 路线提示：" + dialog.routeText());
    }

    // ===== 小工具 =====

    private List<LauncherService.InstalledVersion> readInstalled(Path gameDir) {
        try {
            return new LauncherService(gameDir).installedVersionDetails();
        } catch (IOException e) {
            log("读已安装版本失败：" + e.getMessage());
            return List.of();
        }
    }

    private void snapshot(String fileName) {
        snapshot(fileName, UiTheme.isLight() ? Color.web("#F2F3F6") : Color.web("#0E0B16"));
    }

    private void snapshot(String fileName, Color fill) {
        Path out = outDir.resolve(fileName).toAbsolutePath();
        try {
            SnapshotParameters params = new SnapshotParameters();
            params.setFill(fill);
            WritableImage image = dialog.stage().getScene().getRoot().snapshot(params, null);
            writePng(image, out);
            log("截图：" + out + "（" + Math.round(image.getWidth()) + "×"
                    + Math.round(image.getHeight()) + "）");
        } catch (Exception e) {
            log("截图失败 " + out + " -> " + e);
        }
    }

    private static void writePng(Image image, Path out) throws IOException {
        int width = (int) Math.round(image.getWidth());
        int height = (int) Math.round(image.getHeight());
        BufferedImage buffered = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        PixelReader reader = image.getPixelReader();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                buffered.setRGB(x, y, reader.getArgb(x, y));
            }
        }
        ImageIO.write(buffered, "png", out.toFile());
    }

    /**
     * 现场画一张测试皮肤（不是从网上抓图，避免预览依赖网络）。
     *
     * <p>尺寸 64 时画现代皮肤的完整布局（头 / 身 / 手臂 / 腿 + 第二层衣角），
     * 尺寸 32 时只画旧版布局——用来验证「非法尺寸被拒」。</p>
     */
    static void writeTestSkin(Path out, int size) throws IOException {
        int height = size;
        BufferedImage image = new BufferedImage(size, height, BufferedImage.TYPE_INT_ARGB);
        int hair = 0xFF3B2A1E;
        int skin = 0xFFE0AC69;
        int shirt = 0xFF3AA6C8;
        int pants = 0xFF2C3E70;
        int shoe = 0xFF40342A;

        fill(image, 8, 0, 8, 8, hair);        // 头顶
        fill(image, 0, 8, 8, 8, hair);        // 头右
        fill(image, 8, 8, 8, 8, skin);        // 正脸
        fill(image, 16, 8, 8, 8, hair);       // 头左
        fill(image, 24, 8, 8, 8, hair);       // 后脑
        fill(image, 16, 0, 8, 8, hair);       // 头底

        // 正脸五官：两只眼睛 + 嘴
        fill(image, 10, 11, 2, 2, 0xFFFFFFFF);
        fill(image, 10, 11, 1, 2, 0xFF2A2AA8);
        fill(image, 13, 11, 2, 2, 0xFFFFFFFF);
        fill(image, 14, 11, 1, 2, 0xFF2A2AA8);
        fill(image, 11, 14, 3, 1, 0xFF8A5A3B);

        fill(image, 20, 20, 8, 12, shirt);    // 身体正面
        fill(image, 4, 20, 4, 12, shirt);     // 右腿上的外衣边
        fill(image, 4, 20, 4, 12, pants);     // 右腿
        fill(image, 4, 29, 4, 3, shoe);

        if (height >= 64) {
            fill(image, 44, 20, 4, 12, shirt);   // 右臂
            fill(image, 44, 29, 4, 3, skin);     // 右手
            fill(image, 20, 52, 4, 12, pants);   // 左腿
            fill(image, 20, 61, 4, 3, shoe);
            fill(image, 36, 52, 4, 12, shirt);   // 左臂
            fill(image, 36, 61, 4, 3, skin);
            fill(image, 20, 36, 8, 12, pants);   // 左腿（旧版这一片放在下半区）
            fill(image, 44, 36, 4, 12, shirt);   // 右臂补全
        }

        ImageIO.write(image, "png", out.toFile());
    }

    private static void fill(BufferedImage image, int x, int y, int w, int h, int argb) {
        for (int dy = 0; dy < h; dy++) {
            for (int dx = 0; dx < w; dx++) {
                int px = x + dx;
                int py = y + dy;
                if (px >= 0 && py >= 0 && px < image.getWidth() && py < image.getHeight()) {
                    image.setRGB(px, py, argb);
                }
            }
        }
    }

    private static void after(long millis, Runnable action) {
        PauseTransition pause = new PauseTransition(Duration.millis(millis));
        pause.setOnFinished(e -> {
            try {
                action.run();
            } catch (RuntimeException error) {
                log("步骤异常：" + error);
                error.printStackTrace();
            }
        });
        pause.play();
    }

    private static String property(String key, String fallback) {
        String value = System.getProperty(key);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static void log(String message) {
        System.out.println("[skin-preview] " + message);
    }
}
