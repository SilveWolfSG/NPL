package com.yjx.launcher.ui;

import com.yjx.launcher.ui.background.BackgroundManager;
import com.yjx.launcher.ui.config.LauncherConfig;
import com.yjx.launcher.ui.config.UiTheme;
import com.yjx.launcher.ui.preview.PreviewCapture;
import com.yjx.launcher.ui.view.AccountPane;
import com.yjx.launcher.ui.view.FirstRunDialog;
import com.yjx.launcher.ui.view.TitleBar;
import com.yjx.launcher.ui.view.WindowResize;
import javafx.application.Application;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.effect.DropShadow;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.stage.Stage;
import javafx.stage.StageStyle;

import java.nio.file.Path;

/**
 * NullPointer Launcher 主界面入口：无边框窗口（自绘标题栏 + 圆角 + 投影），
 * 里面仍是「左栏账号/启动区 + 右侧背景图 + 下载中心 + 设置浮层」的旧布局。
 *
 * <p>窗口外壳：{@code StageStyle.TRANSPARENT} → 场景根 {@code window-root} 外面留
 * {@link #SHADOW} 像素透明边距画阴影，里面是带圆角/细边框的 {@code window-frame}
 * （标题栏 + AppShell）。透明窗口没有系统边缘缩放，所以 {@link WindowResize} 在
 * 外边距上自己处理拖拽缩放；关闭按钮走 {@code stage.close()}，{@code onHidden}
 * 里照旧释放 {@link LaunchController}。</p>
 */
public class LauncherApp extends Application {

    /** 窗口外透明边距（也是缩放手柄的宽度）。 */
    private static final double SHADOW = 12;

    private LaunchController controller;
    private AppShell shell;

    @Override
    public void start(Stage stage) {
        // 无边框：标题栏自绘，窗口圆角/阴影需要透明背景
        stage.initStyle(StageStyle.TRANSPARENT);

        // 首次运行：游戏目录按「启动器所在的盘」自动定（放在 D 盘就收纳到 D:\NPL），
        // 不再默认塞 C 盘用户目录；离线名字等用户自己起
        boolean firstRun = LauncherConfig.isFirstRun();
        Path gameDir = firstRun ? LauncherConfig.suggestedGameDir() : LauncherConfig.resolveGameDir();
        int memoryMb = LauncherConfig.savedMemoryMb(LaunchController.DEFAULT_MEMORY_MB);
        // 离线用户名：优先 launcher.properties 的 offlineUsername，没有才回退 user.name
        String offlineName = LauncherConfig.offlineUsername();
        if (offlineName == null || offlineName.isBlank()) {
            offlineName = System.getProperty("user.name", "Player");
        }
        controller = new LaunchController(gameDir, offlineName, memoryMb);

        AccountPane account = new AccountPane();
        account.setOfflineUser(controller.username());
        account.setGameDir(gameDir.toString());

        shell = new AppShell(controller, account);

        // ===== 窗口外壳：自绘标题栏 + 圆角边框 =====
        TitleBar titleBar = new TitleBar(stage, "NullPointer Launcher");
        VBox frame = new VBox(titleBar, shell);
        frame.getStyleClass().add("window-frame");
        VBox.setVgrow(shell, Priority.ALWAYS);

        Rectangle frameClip = new Rectangle();
        frameClip.widthProperty().bind(frame.widthProperty());
        frameClip.heightProperty().bind(frame.heightProperty());
        frameClip.setArcWidth(24);
        frameClip.setArcHeight(24);
        frame.setClip(frameClip);

        DropShadow shadow = new DropShadow(20, 0, 8, Color.rgb(0, 0, 0, 0.62));
        StackPane frameWrapper = new StackPane(frame);
        frameWrapper.setEffect(shadow);

        StackPane root = new StackPane(frameWrapper);
        root.getStyleClass().add("window-root");
        root.setPadding(new Insets(SHADOW));
        root.setPickOnBounds(true);
        // 主题变量挂到场景根：整棵子树（标题栏 / 左栏 / 右侧页面 / 浮层）共用一套 -np-* 变量
        UiTheme.decorate(root);

        WindowResize.install(stage, root, SHADOW);

        // 最大化时去掉外边距/圆角/阴影，让内容真正铺满
        stage.maximizedProperty().addListener((obs, wasMaximized, maximized) -> {
            root.setPadding(maximized ? Insets.EMPTY : new Insets(SHADOW));
            frameClip.setArcWidth(maximized ? 0 : 24);
            frameClip.setArcHeight(maximized ? 0 : 24);
            frameWrapper.setEffect(maximized ? null : shadow);
        });

        // 背景图铺在 AppShell 的右侧区域里（左栏是独立纯色），这里只负责加载/更换
        BackgroundManager backgroundManager = new BackgroundManager(shell.backgroundView(), account::setHint,
                shell.backgroundAreaSize());
        shell.bindBackgroundManager(backgroundManager);

        // 背景设置从左侧栏搬进了设置面板，逻辑仍然是 BackgroundManager
        shell.settingsOverlay().setOnChangeBackground(() -> backgroundManager.change(stage));
        shell.settingsOverlay().setOnResetBackground(backgroundManager::reset);
        backgroundManager.loadInitial();

        Scene scene = new Scene(root, 1180 + 2 * SHADOW, 720 + 2 * SHADOW);
        scene.setFill(Color.TRANSPARENT);
        var css = LauncherApp.class.getResource("/com/yjx/launcher/ui/launcher.css");
        if (css != null) {
            scene.getStylesheets().add(css.toExternalForm());
        }

        stage.setTitle("NullPointer Launcher");
        stage.setMinWidth(1000);
        stage.setMinHeight(660);
        stage.setScene(scene);
        // 关闭窗口时释放后台线程（core 的下载线程本身是 daemon，不会拖住 JVM）
        stage.setOnHidden(e -> {
            // 「隐藏启动器」模式下窗口只是藏起来，后台线程还要留着给游戏退出后还原界面
            if (shell != null && shell.isHiddenForGame()) {
                if (PreviewCapture.enabled()) {
                    System.out.println("[preview] 启动器被隐藏（启动游戏中），跳过 controller.close()");
                }
                return;
            }
            if (controller != null) {
                controller.close();
            }
            if (PreviewCapture.enabled()) {
                System.out.println("[preview] 窗口关闭 onHidden 触发，controller.close() 已调用");
            }
        });
        stage.show();

        shell.start();

        // 首次运行（全新安装）：目录已经按安装盘自动定好，只让用户自己起个离线名。
        // 不再默认用 Windows 用户名当离线账号
        if (firstRun) {
            FirstRunDialog guide = new FirstRunDialog(stage, gameDir);
            guide.showAndWait();
            LauncherConfig.saveGameDir(gameDir);
            if (guide.chosenName() != null && !guide.chosenName().isBlank()) {
                controller.setOfflineUsername(guide.chosenName());
                LauncherConfig.saveOfflineUsername(guide.chosenName());
                account.setOfflineUser(guide.chosenName());
                account.setHint("欢迎，离线名字：" + guide.chosenName());
            }
        }

        if (PreviewCapture.offlineHistoryEnabled()) {
            PreviewCapture.runOfflineHistoryPreview(stage, shell, PreviewCapture.outputDir());
        } else if (PreviewCapture.settingsExtEnabled()) {
            PreviewCapture.runSettingsExtPreview(stage, shell, PreviewCapture.outputDir());
        } else if (PreviewCapture.switchEnabled()) {
            PreviewCapture.runSwitch(stage, shell, PreviewCapture.outputDir());
        } else if (PreviewCapture.popupEnabled()) {
            PreviewCapture.runPopupTest(stage, shell, PreviewCapture.outputDir());
        } else if (PreviewCapture.resetThemeEnabled()) {
            PreviewCapture.runThemeReset(stage, shell, PreviewCapture.outputDir());
        } else if (PreviewCapture.modSearchEnabled()) {
            PreviewCapture.runModSearchPreview(stage, shell, PreviewCapture.outputDir());
        } else if (PreviewCapture.loginEnabled()) {
            PreviewCapture.runLoginPreview(stage, shell, PreviewCapture.outputDir());
        } else if (PreviewCapture.themeEnabled()) {
            PreviewCapture.runThemePreview(stage, shell, PreviewCapture.outputDir());
        } else if (PreviewCapture.chromeEnabled()) {
            PreviewCapture.runChromePreview(stage, shell, PreviewCapture.outputDir());
        } else if (PreviewCapture.enabled()) {
            PreviewCapture.run(stage, shell, PreviewCapture.outputDir());
        }
    }

    public static void main(String[] args) {
        launch(args);
    }
}
