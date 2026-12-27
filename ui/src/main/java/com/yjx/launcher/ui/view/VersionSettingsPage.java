package com.yjx.launcher.ui.view;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.mod.ModScanner;
import com.yjx.launcher.ui.LaunchController;
import com.yjx.launcher.ui.config.LaunchSettings;
import com.yjx.launcher.ui.config.MemoryPlanner;
import com.yjx.launcher.ui.config.VersionSettings;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.awt.Desktop;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

/**
 * 版本设置页（整页覆盖右侧内容区）：顶部「‹ 返回」+ 标题，左侧窄导航，右侧卡片。
 *
 * <p>「概览」展示版本 ID / MC 版本 / 加载器 / Java 需求 / 游戏目录；「设置」是<b>版本级
 * 启动参数</b>：默认跟随全局，勾选「使用独立设置」后整份快照写入
 * {@code ~/.nullpointer/version-settings/<版本 ID>.properties}，之后全局怎么改都不影响
 * 这个版本（整合包固定用一个版本，参数通常和原版不同）。</p>
 *
 * <p>快捷方式卡打开版本、存档、Mod 目录（目录不存在时按钮禁用并给出提示）；高级管理
 * 卡先占位「重新下载 / 补全文件」。</p>
 */
public final class VersionSettingsPage extends VBox {

    private final LaunchController controller;

    private final Button backButton = new Button("‹ 返回");
    private final Label title = new Label("版本设置");

    private final Button overviewNav = new Button("概览");
    private final Button optionsNav = new Button("设置");
    private final Button modsNav = new Button("Mod 管理");

    private final StackPane content = new StackPane();

    private final Label versionIdValue = new Label();
    private final Label mcVersionValue = new Label();
    private final Label loaderValue = new Label();
    private final Label javaValue = new Label("检测中…");
    private final Label gameDirValue = new Label();
    private final Label folderHint = new Label();

    private final Button versionFolderButton = new Button("打开版本文件夹");
    private final Button savesFolderButton = new Button("打开存档文件夹");
    private final Button modsFolderButton = new Button("打开 Mod 文件夹");
    private final Button screenshotsFolderButton = new Button("打开截图文件夹");
    // 版本描述 / 收藏
    private final Label descriptionValue = new Label("（无）");
    private final Button editDescriptionButton = new Button("修改描述");
    private final Button favoriteButton = new Button("加入收藏");
    // 版本图标（存 versions/<id>/icon.png）
    private final javafx.scene.image.ImageView versionIconView = new javafx.scene.image.ImageView();
    private final Button editIconButton = new Button("修改图标");
    // 版本管理（重命名 / 删除 / 导出启动脚本 / 补全文件）
    private final VBox versionActionBox = new VBox(8);
    private final Label versionActionHint = new Label();
    private final Button exportScriptButton = new Button("导出启动脚本");
    private final Button repairButton = new Button("补全文件");

    // ===== 版本级启动参数控件 =====
    private final CheckBox overrideCheck = new CheckBox("此版本使用独立设置（取消勾选则跟随全局）");
    private final RadioButton ramAuto = new RadioButton("自动配置");
    private final RadioButton ramCustom = new RadioButton("自定义");
    private final TextField memoryField = new TextField();
    private final Label memoryHint = new Label();
    private final ComboBox<LaunchSettings.GcMode> gcModeBox = new ComboBox<>();
    private final TextArea jvmArgsArea = new TextArea();
    private final TextField gameArgsField = new TextField();
    private final ComboBox<LaunchSettings.WindowType> windowTypeBox = new ComboBox<>();
    private final TextField windowWidthField = new TextField();
    private final TextField windowHeightField = new TextField();
    private final CheckBox gpuCheck = new CheckBox("使用高性能显卡（Windows 图形设置）");
    private final ComboBox<LaunchSettings.Priority> priorityBox = new ComboBox<>();
    private final Label optionsHint = new Label();

    private final VBox overviewPane;
    private final VBox optionsPane;
    private final VBox modsPane;
    private final VBox modRows = new VBox(6);
    private final Label modsHint = new Label();

    // ===== Mod 管理：可更新筛选 =====
    /** 检测结果状态文字。 */
    private static final String STATUS_CHECKING = "检测中…";
    private static final String STATUS_LATEST = "已是最新";
    private static final String STATUS_UNKNOWN = "无法检测";

    private final Button modsAllFilter = new Button("全部");
    private final Button modsUpdatableFilter = new Button("可更新");
    /** 检测结果缓存：key = 版本 id + modId + 本地版本 + 文件名（换版本 / 换 jar 自动失效）。 */
    private final java.util.Map<String, String> modUpdateCache =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** 行索引，检测结果回来时只改对应那一行，不重扫也不重排。 */
    private final java.util.Map<String, HBox> modRowNodes = new java.util.HashMap<>();
    private final java.util.Map<String, Label> modRowStatus = new java.util.HashMap<>();
    /** 小并发池（4 线程）：每个 Mod 一次 Modrinth 请求，只在「可更新」筛选时用。 */
    private final java.util.concurrent.ExecutorService updateWorkers =
            java.util.concurrent.Executors.newFixedThreadPool(4, r -> {
                Thread t = new Thread(r, "npl-mod-update-check");
                t.setDaemon(true);
                return t;
            });
    private List<ModScanner.ModInfo> currentMods = List.of();
    private boolean updatableOnly;
    /** mods 扫描序号：刷新/切页/切版本后，旧扫描线程的回调作废（只在 FX 线程读写）。 */
    private long modsScanSeq;
    /** 正在后台执行的文件类操作保护位（只在 FX 线程读写）：避免重复点击重复执行。 */
    private boolean installingMod;
    private boolean iconBusy;
    private final java.util.Set<String> deletingIds = new java.util.HashSet<>();

    private Runnable onBack = () -> {
    };
    private Consumer<LaunchSettings.Values> onOptionsChanged = values -> {
    };
    /** 版本重命名（oldId, newId）；外层负责把 selectedVersion 一并改掉。 */
    private java.util.function.BiConsumer<String, String> onVersionRenamed = (oldId, newId) -> {
    };
    /** 版本删除（id）；外层负责清理选中状态。 */
    private Consumer<String> onVersionDeleted = id -> {
    };
    /** 请求删除版本（外层弹确认遮罩，确认后调 performDelete）。 */
    private Consumer<String> onDeleteRequested = id -> {
    };
    /** 「下载新 Mod」入口（外层切到下载中心的 Mod 页签）。 */
    private Runnable onOpenModDownload = () -> {
    };
    /** 「更新」某个 Mod（外层查 Modrinth 最新版并下载替换）。 */
    private Consumer<ModScanner.ModInfo> onUpdateMod = info -> {
    };
    /** 「导出启动脚本」：外层生成命令行 → 写 launch.bat → 回填提示。 */
    private Runnable onExportLaunchScript = () -> {
    };
    /** 「补全文件」（版本 id）：外层走现有安装流程校验 SHA1 并补下缺失文件。 */
    private Consumer<String> onRepairFiles = id -> {
    };
    private LauncherService.InstalledVersion version;
    private Path versionDir;
    private boolean syncingOptions;
    /** 文本类启动参数的保存防抖：逐键 fsync 写盘会卡输入，停顿后再落盘；失焦/切页/切版本立即刷盘。 */
    private final javafx.animation.PauseTransition optionsSaveDelay =
            new javafx.animation.PauseTransition(javafx.util.Duration.millis(300));
    private boolean optionsSavePending;

    public VersionSettingsPage(LaunchController controller) {
        this.controller = controller;
        optionsSaveDelay.setOnFinished(e -> flushOptionsSave());
        getStyleClass().add("version-settings-page");

        backButton.getStyleClass().add("back-button");
        backButton.setOnAction(e -> onBack.run());
        // 标题/返回由外层 RightDrawer 提供（这里不再画 header，避免重复）

        // ===== 左侧导航 =====
        overviewNav.getStyleClass().addAll("page-nav-button", "page-nav-button-active");
        overviewNav.setOnAction(e -> selectNav(overviewNav));
        optionsNav.getStyleClass().add("page-nav-button");
        optionsNav.setOnAction(e -> selectNav(optionsNav));
        modsNav.getStyleClass().add("page-nav-button");
        modsNav.setOnAction(e -> selectNav(modsNav));
        for (Button nav : new Button[]{overviewNav, optionsNav, modsNav}) {
            nav.setMaxWidth(Double.MAX_VALUE);
            nav.setAlignment(Pos.CENTER_LEFT);
        }
        VBox nav = new VBox(4, overviewNav, optionsNav, modsNav);
        nav.getStyleClass().add("page-nav");
        nav.setMinWidth(150);
        nav.setPrefWidth(150);
        nav.setMaxWidth(150);

        // ===== 右侧卡片 =====
        overviewPane = buildOverviewPane();
        optionsPane = buildOptionsPane();
        modsPane = buildModsPane();

        ScrollPane overviewScroll = new ScrollPane(overviewPane);
        overviewScroll.getStyleClass().add("page-scroll");
        overviewScroll.setFitToWidth(true);
        overviewScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(overviewScroll, Priority.ALWAYS);

        ScrollPane optionsScroll = new ScrollPane(optionsPane);
        optionsScroll.getStyleClass().add("page-scroll");
        optionsScroll.setFitToWidth(true);
        optionsScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(optionsScroll, Priority.ALWAYS);
        optionsScroll.setVisible(false);
        optionsScroll.setManaged(false);

        ScrollPane modsScroll = new ScrollPane(modsPane);
        modsScroll.getStyleClass().add("page-scroll");
        modsScroll.setFitToWidth(true);
        modsScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(modsScroll, Priority.ALWAYS);
        modsScroll.setVisible(false);
        modsScroll.setManaged(false);

        content.getChildren().addAll(overviewScroll, optionsScroll, modsScroll);
        HBox.setHgrow(content, Priority.ALWAYS);

        HBox body = new HBox(18, nav, content);
        body.getStyleClass().add("page-body");
        VBox.setVgrow(body, Priority.ALWAYS);

        getChildren().addAll(body);
    }

    // ===== 构建：概览 =====

    private VBox buildOverviewPane() {
        GridPane overviewGrid = new GridPane();
        overviewGrid.setHgap(20);
        overviewGrid.setVgap(9);
        overviewGrid.getStyleClass().add("info-grid");
        int row = 0;
        row = addRow(overviewGrid, row, "版本 ID", versionIdValue);
        row = addRow(overviewGrid, row, "MC 版本", mcVersionValue);
        row = addRow(overviewGrid, row, "加载器", loaderValue);
        row = addRow(overviewGrid, row, "需要 Java", javaValue);
        addRow(overviewGrid, row, "游戏目录", gameDirValue);

        // 版本图标 + 修改按钮
        versionIconView.setFitWidth(40);
        versionIconView.setFitHeight(40);
        versionIconView.setPreserveRatio(true);
        editIconButton.getStyleClass().add("ghost-button");
        styleAction(editIconButton, "修改版本图标", this::startEditIcon);
        HBox iconRow = new HBox(10, versionIconView, editIconButton);
        iconRow.setAlignment(Pos.CENTER_LEFT);

        // 版本描述：可编辑（存 versions/<id>/npl.description）
        descriptionValue.getStyleClass().add("settings-value");
        descriptionValue.setWrapText(true);
        descriptionValue.setMaxWidth(420);
        editDescriptionButton.getStyleClass().add("ghost-button");
        styleAction(editDescriptionButton, "修改版本描述", this::startEditDescription);
        HBox descriptionRow = new HBox(10, descriptionValue, editDescriptionButton);
        descriptionRow.setAlignment(Pos.CENTER_LEFT);

        VBox overviewCard = card("概览", iconRow, overviewGrid, descriptionRow);

        // 快捷方式：版本 / 存档 / Mod / 截图（不存在的目录按钮禁用）
        javafx.scene.layout.FlowPane folderRow = new javafx.scene.layout.FlowPane(10, 8);
        folderRow.getChildren().addAll(versionFolderButton, savesFolderButton, modsFolderButton,
                screenshotsFolderButton);
        styleAction(versionFolderButton, "打开版本文件夹", this::openVersionFolder);
        styleAction(savesFolderButton, "打开存档文件夹", () -> openFolder("存档文件夹", instancePath("saves")));
        styleAction(modsFolderButton, "打开 Mod 文件夹", () -> openFolder("Mod 文件夹", instancePath("mods")));
        styleAction(screenshotsFolderButton, "打开截图文件夹",
                () -> openFolder("截图文件夹", instancePath("screenshots")));

        folderHint.getStyleClass().add("settings-hint");
        folderHint.setWrapText(true);
        folderHint.setMaxWidth(460);

        VBox shortcutsCard = card("快捷方式", folderRow, folderHint);

        Button rename = new Button("重命名版本");
        rename.getStyleClass().add("ghost-button");
        rename.setOnAction(e -> startRename());

        Button delete = new Button("删除版本");
        delete.getStyleClass().add("ghost-button");
        delete.setOnAction(e -> startDelete());

        favoriteButton.getStyleClass().add("ghost-button");
        favoriteButton.setOnAction(e -> toggleFavorite());

        // 导出启动脚本 / 补全文件（PCL 同款入口）：和重命名 / 删除同一行
        styleAction(exportScriptButton, "导出启动脚本", this::startExportLaunchScript);
        styleAction(repairButton, "补全文件", this::startRepairFiles);

        // 5 个按钮用 FlowPane 自动换行，窄窗口下不会把按钮压成「...」
        javafx.scene.layout.FlowPane manageRow = new javafx.scene.layout.FlowPane(10, 8);
        manageRow.getChildren().addAll(rename, delete, favoriteButton,
                exportScriptButton, repairButton);

        versionActionHint.getStyleClass().add("settings-hint");
        versionActionHint.setWrapText(true);
        versionActionHint.setMaxWidth(520);

        versionActionBox.setSpacing(8);
        versionActionBox.setVisible(false);
        versionActionBox.setManaged(false);

        Label manageHint = new Label("重命名会同时改 versions 下的目录名；删除会连存档和 Mod 一起删。"
                + "「导出启动脚本」在版本目录里生成 launch.bat（只记录版本与身份模式，运行时由启动器解析账号并组装真实启动参数，不写令牌）；"
                + "「补全文件」按 SHA1 重新校验并补下缺失 / 损坏的文件。");
        manageHint.getStyleClass().add("settings-hint");
        manageHint.setWrapText(true);
        manageHint.setMaxWidth(520);

        VBox manageCard = card("版本管理", manageRow, versionActionHint, versionActionBox, manageHint);

        VBox pane = new VBox(14, overviewCard, shortcutsCard, manageCard);
        pane.getStyleClass().add("page-cards");
        return pane;
    }

    // ===== 版本描述 / 收藏 / Mod 文件安装 =====

    /** 读取版本图标（versions/<id>/icon.png）。 */
    private void refreshVersionIcon() {
        if (versionDir == null) {
            versionIconView.setImage(null);
            return;
        }
        Path iconFile = versionDir.resolve("icon.png");
        try {
            if (Files.isRegularFile(iconFile)) {
                versionIconView.setImage(new javafx.scene.image.Image(
                        iconFile.toUri().toString(), 64, 64, true, true));
            } else {
                versionIconView.setImage(null);
            }
        } catch (RuntimeException e) {
            versionIconView.setImage(null);
        }
    }

    /** 修改版本图标：选一张图片复制成 versions/<id>/icon.png。 */
    private void startEditIcon() {
        if (versionDir == null || iconBusy) {
            return;
        }
        javafx.stage.FileChooser chooser = new javafx.stage.FileChooser();
        chooser.setTitle("选择版本图标");
        chooser.getExtensionFilters().add(
                new javafx.stage.FileChooser.ExtensionFilter("图片 (*.png, *.jpg)", "*.png", "*.jpg", "*.jpeg"));
        File file = chooser.showOpenDialog(getScene() == null ? null : getScene().getWindow());
        if (file == null) {
            return;
        }
        Path source = file.toPath();
        Path target = versionDir.resolve("icon.png");
        iconBusy = true;
        versionActionHint.setText("正在更新图标…");
        // 大图复制是磁盘 IO，放后台线程；完成后回 FX 线程刷新图标与提示
        Thread worker = new Thread(() -> {
            try {
                Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                javafx.application.Platform.runLater(() -> {
                    iconBusy = false;
                    refreshVersionIcon();
                    versionActionHint.setText("图标已更新");
                });
            } catch (Exception e) {
                String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                javafx.application.Platform.runLater(() -> {
                    iconBusy = false;
                    versionActionHint.setText("设置图标失败：" + message);
                });
            }
        }, "npl-copy-version-icon");
        worker.setDaemon(true);
        worker.start();
    }

    /** Mod 图标（jar 内 icon 字节 → Image）；没有返回 null。 */
    private static javafx.scene.image.Image modIcon(ModScanner.ModInfo info) {
        byte[] bytes = info.icon();
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        try {
            javafx.scene.image.Image image = new javafx.scene.image.Image(
                    new java.io.ByteArrayInputStream(bytes), 64, 64, true, true);
            return image.isError() ? null : image;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 版本描述（存 versions/<id>/npl.description）。 */
    private void refreshDescription() {
        if (versionDir == null) {
            descriptionValue.setText("（无）");
            return;
        }
        Path file = versionDir.resolve("npl.description");
        try {
            String text = Files.isRegularFile(file) ? Files.readString(file).strip() : "";
            descriptionValue.setText(text.isEmpty() ? "（无）" : text);
        } catch (Exception e) {
            descriptionValue.setText("（读取失败）");
        }
    }

    private void startEditDescription() {
        if (version == null || versionDir == null) {
            return;
        }
        versionActionHint.setText("");
        String current = descriptionValue.getText();
        TextField field = new TextField("（无）".equals(current) ? "" : current);
        field.getStyleClass().add("settings-field");
        field.setPrefWidth(420);

        Label label = new Label("版本描述（留空表示无描述）：");
        label.getStyleClass().add("settings-value");

        Button ok = new Button("保存");
        ok.getStyleClass().add("ghost-button");
        Button cancel = new Button("取消");
        cancel.getStyleClass().add("ghost-button");

        ok.setOnAction(e -> saveDescription(field.getText() == null ? "" : field.getText().strip()));
        cancel.setOnAction(e -> hideActionBox());
        field.setOnAction(e -> saveDescription(field.getText() == null ? "" : field.getText().strip()));

        versionActionBox.getChildren().setAll(label, field, new HBox(10, ok, cancel));
        showActionBox();
        field.requestFocus();
    }

    private void saveDescription(String text) {
        if (versionDir == null) {
            return;
        }
        Path file = versionDir.resolve("npl.description");
        try {
            if (text.isEmpty()) {
                Files.deleteIfExists(file);
            } else {
                com.yjx.launcher.util.AtomicFile.writeString(file, text);
            }
            descriptionValue.setText(text.isEmpty() ? "（无）" : text);
            hideActionBox();
            versionActionHint.setText("描述已保存");
        } catch (Exception e) {
            versionActionHint.setText("保存失败：" + e.getMessage());
        }
    }

    private void refreshFavoriteButton() {
        boolean fav = version != null
                && com.yjx.launcher.ui.config.LauncherConfig.isFavorite(version.id());
        favoriteButton.setText(fav ? "取消收藏" : "加入收藏");
    }

    private void toggleFavorite() {
        if (version == null) {
            return;
        }
        boolean fav = com.yjx.launcher.ui.config.LauncherConfig.toggleFavorite(version.id());
        favoriteButton.setText(fav ? "取消收藏" : "加入收藏");
        versionActionHint.setText(fav ? "已加入收藏" : "已取消收藏");
    }

    /**
     * 「导出启动脚本」：只把请求交给外层（AppShell 负责生成命令行 + 写 launch.bat）。
     *
     * <p>必须放到外层后台线程：生成命令要扫本机 JRE，本机缺 Java 时甚至会触发自动下载。</p>
     */
    private void startExportLaunchScript() {
        if (version == null) {
            return;
        }
        versionActionHint.setText("正在生成启动脚本…");
        onExportLaunchScript.run();
    }

    /** 「补全文件」：对外层发起一次安装流程（按 SHA1 校验、补下缺失 / 损坏的文件）。 */
    private void startRepairFiles() {
        if (version == null) {
            return;
        }
        versionActionHint.setText("正在校验并补全文件…（进度见右侧下载抽屉）");
        onRepairFiles.accept(version.id());
    }

    /** 从文件安装 Mod：选一个 .jar 复制进 mods 目录。 */
    private void installModFromFile() {
        if (installingMod) {
            return;
        }
        Path mods = modsDir();
        if (mods == null) {
            return;
        }
        javafx.stage.FileChooser chooser = new javafx.stage.FileChooser();
        chooser.setTitle("选择要安装的 Mod 文件");
        chooser.getExtensionFilters().add(
                new javafx.stage.FileChooser.ExtensionFilter("Mod 文件 (*.jar)", "*.jar"));
        File file = chooser.showOpenDialog(getScene() == null ? null : getScene().getWindow());
        if (file == null) {
            return;
        }
        Path source = file.toPath();
        Path target = mods.resolve(file.getName());
        installingMod = true;
        modsHint.setText("正在复制 " + file.getName() + " …");
        // jar 可能有几十上百 MB：复制放后台线程，完成后再回 FX 线程重扫列表
        Thread worker = new Thread(() -> {
            try {
                Files.createDirectories(mods);
                Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                javafx.application.Platform.runLater(() -> {
                    installingMod = false;
                    refreshMods();
                });
            } catch (Exception e) {
                String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                javafx.application.Platform.runLater(() -> {
                    installingMod = false;
                    modsHint.setText("安装失败：" + message);
                });
            }
        }, "npl-install-mod-file");
        worker.setDaemon(true);
        worker.start();
    }

    // ===== 版本管理：重命名 / 删除 =====

    private void startRename() {
        if (version == null) {
            return;
        }
        versionActionHint.setText("");
        TextField field = new TextField(version.id());
        field.getStyleClass().add("settings-field");
        field.setPrefWidth(320);

        Label label = new Label("新版本名（同时改 versions 下的目录名）：");
        label.getStyleClass().add("settings-value");

        Label error = new Label();
        error.getStyleClass().add("dialog-error");
        error.setWrapText(true);

        Button ok = new Button("确定");
        ok.getStyleClass().add("ghost-button");
        Button cancel = new Button("取消");
        cancel.getStyleClass().add("ghost-button");

        ok.setOnAction(e -> doRename(field.getText() == null ? "" : field.getText().strip(), error));
        cancel.setOnAction(e -> hideActionBox());
        field.setOnAction(e -> doRename(field.getText() == null ? "" : field.getText().strip(), error));

        versionActionBox.getChildren().setAll(label, field, new HBox(10, ok, cancel), error);
        showActionBox();
        field.requestFocus();
        field.selectAll();
    }

    private void doRename(String newId, Label error) {
        if (version == null) {
            return;
        }
        String oldId = version.id();
        if (newId.equals(oldId)) {
            error.setText("名字没有变化");
            return;
        }
        if (newId.isEmpty()) {
            error.setText("名字不能为空");
            return;
        }
        if (newId.matches(".*[<>:\"/\\\\|?*].*")) {
            error.setText("名字不能包含 < > : \" / \\ | ? * 这些字符");
            return;
        }
        Path versionsDir = controller.gameDir().resolve("versions");
        Path target = versionsDir.resolve(newId);
        if (Files.exists(target)) {
            error.setText("已经有一个叫「" + newId + "」的版本了");
            return;
        }
        try {
            Files.move(versionDir, target);
            versionDir = target;
            hideActionBox();
            versionActionHint.setText("已重命名为「" + newId + "」，点「‹ 返回」回到主界面即可看到新名字。");
            onVersionRenamed.accept(oldId, newId);
        } catch (Exception e) {
            error.setText("重命名失败：" + e.getMessage());
        }
    }

    private void startDelete() {
        if (version == null) {
            return;
        }
        // 确认弹层由 AppShell 统一提供（叠在主窗口上的遮罩，不是独立窗口）
        onDeleteRequested.accept(version.id());
    }

    /** 执行删除（AppShell 在用户于遮罩层确认后调用）。 */
    public void performDelete(String id) {
        if (id == null || id.isBlank()) {
            return;
        }
        if (!deletingIds.add(id)) {
            versionActionHint.setText("正在删除版本「" + id + "」，请稍候…");
            return;
        }
        Path dir = controller.gameDir().resolve("versions").resolve(id);
        versionActionHint.setText("正在删除版本「" + id + "」…");
        // 版本目录里可能有几千个存档/Mod 文件：递归删除放后台线程，不能占 JavaFX 线程
        Thread worker = new Thread(() -> {
            try {
                deleteRecursively(dir);
                javafx.application.Platform.runLater(() -> {
                    deletingIds.remove(id);
                    versionActionHint.setText("已删除版本「" + id + "」，点「‹ 返回」回到主界面。");
                    onVersionDeleted.accept(id);
                });
            } catch (Exception e) {
                String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                javafx.application.Platform.runLater(() -> {
                    deletingIds.remove(id);
                    versionActionHint.setText("删除失败：" + message);
                });
            }
        }, "npl-delete-version");
        worker.setDaemon(true);
        worker.start();
    }

    private void doDelete() {
        if (version == null) {
            return;
        }
        String id = version.id();
        try {
            deleteRecursively(versionDir);
            hideActionBox();
            versionActionHint.setText("已删除版本「" + id + "」，点「‹ 返回」回到主界面。");
            onVersionDeleted.accept(id);
        } catch (Exception e) {
            versionActionHint.setText("删除失败：" + e.getMessage());
        }
    }

    private void showActionBox() {
        versionActionBox.setVisible(true);
        versionActionBox.setManaged(true);
    }

    private void hideActionBox() {
        versionActionBox.getChildren().clear();
        versionActionBox.setVisible(false);
        versionActionBox.setManaged(false);
    }

    private static void deleteRecursively(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.delete(path);
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
        } catch (java.io.UncheckedIOException e) {
            throw e.getCause();
        }
    }

    // ===== 构建：版本级启动参数 =====

    private VBox buildOptionsPane() {
        overrideCheck.getStyleClass().add("settings-check");
        overrideCheck.setOnAction(e -> {
            if (syncingOptions) {
                return;
            }
            optionsSaveDelay.stop();
            optionsSavePending = false;
            setOptionsEnabled(overrideCheck.isSelected());
            if (overrideCheck.isSelected()) {
                // 以当前控件值（含全局继承值）为起点落一份完整快照
                VersionSettings.setGlobalOnly(version == null ? null : version.id(), false);
                VersionSettings.save(version == null ? null : version.id(), currentOptions());
            } else {
                // 取消勾选 = 删除快照 + 记「跟随全局」标记，回到跟随全局。
                // 注意：这里不能再走 refreshOptions()——它发现无快照会自动补一份，
                // 导致「取消勾选」看起来无效。
                VersionSettings.clear(version == null ? null : version.id());
                VersionSettings.setGlobalOnly(version == null ? null : version.id(), true);
                syncingOptions = true;
                try {
                    applyOptions(LaunchSettings.load(), false);
                } finally {
                    syncingOptions = false;
                }
            }
            updateOptionsHint();
            notifyOptionsChanged();
        });

        VBox overrideCard = card("版本级启动参数",
                overrideCheck,
                hint("勾选后本版本的内存 / GC / JVM / 游戏参数 / 窗口 / 显卡 / 优先级全部独立保存，"
                        + "之后改动全局设置不会影响它。存档 / Mod 数据不受影响。"));

        Label memoryTitle = sectionTitle("内存");
        ToggleGroup ramGroup = new ToggleGroup();
        ramAuto.setToggleGroup(ramGroup);
        ramCustom.setToggleGroup(ramGroup);
        ramCustom.setSelected(true);
        ramAuto.setOnAction(e -> {
            refreshMemoryHint();
            saveIfOverridden();
        });
        ramCustom.setOnAction(e -> {
            refreshMemoryHint();
            saveIfOverridden();
        });
        HBox ramRow = new HBox(14, ramAuto, ramCustom);
        ramRow.setAlignment(Pos.CENTER_LEFT);

        memoryField.getStyleClass().add("settings-field");
        memoryField.setPrefWidth(110);
        memoryField.textProperty().addListener((obs, oldValue, value) -> {
            refreshMemoryHint();
            scheduleOptionsSave();
        });
        memoryField.focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                flushOptionsSave();
            }
        });
        memoryHint.getStyleClass().add("settings-hint");
        memoryHint.setWrapText(true);
        HBox memoryRow = new HBox(8, memoryField, new Label("MB"), memoryHint);
        memoryRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(memoryHint, Priority.ALWAYS);

        VBox memoryCard = card("内存", ramRow, memoryRow);

        Label gcTitle = sectionTitle("GC 档位");
        gcModeBox.getItems().setAll(LaunchSettings.GcMode.values());
        gcModeBox.getStyleClass().add("settings-combo");
        gcModeBox.setPrefWidth(268);
        gcModeBox.setOnAction(e -> saveIfOverridden());
        VBox gcCard = card("GC 档位", gcModeBox,
                hint("注入前会清掉 JVM 参数里手写的 GC 参数，再按这里重写。"));

        jvmArgsArea.getStyleClass().add("settings-textarea");
        jvmArgsArea.setPrefRowCount(4);
        jvmArgsArea.setWrapText(true);
        jvmArgsArea.setPrefWidth(430);
        jvmArgsArea.textProperty().addListener((obs, oldValue, value) -> scheduleOptionsSave());
        jvmArgsArea.focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                flushOptionsSave();
            }
        });
        VBox jvmCard = card("JVM 参数", jvmArgsArea,
                hint("默认留空。填你针对这个整合包 / 设备调过的参数，注入在 -Xmx 之后。"));

        gameArgsField.getStyleClass().add("settings-field");
        gameArgsField.setPrefWidth(430);
        gameArgsField.setPromptText("例如 --demo，或 ${game_directory}");
        gameArgsField.textProperty().addListener((obs, oldValue, value) -> scheduleOptionsSave());
        gameArgsField.focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                flushOptionsSave();
            }
        });
        VBox gameArgsCard = card("游戏参数", gameArgsField,
                hint("追加到游戏参数末尾，支持 ${game_directory} 等变量。"));

        windowTypeBox.getItems().setAll(LaunchSettings.WindowType.values());
        windowTypeBox.getStyleClass().add("settings-combo");
        windowTypeBox.setPrefWidth(268);
        windowTypeBox.setOnAction(e -> {
            refreshWindowControls();
            saveIfOverridden();
        });
        windowWidthField.getStyleClass().add("settings-field");
        windowWidthField.setPrefWidth(80);
        windowHeightField.getStyleClass().add("settings-field");
        windowHeightField.setPrefWidth(80);
        windowWidthField.textProperty().addListener((obs, oldValue, value) -> scheduleOptionsSave());
        windowHeightField.textProperty().addListener((obs, oldValue, value) -> scheduleOptionsSave());
        javafx.beans.value.ChangeListener<Boolean> windowSizeBlur = (obs, was, focused) -> {
            if (!focused) {
                flushOptionsSave();
            }
        };
        windowWidthField.focusedProperty().addListener(windowSizeBlur);
        windowHeightField.focusedProperty().addListener(windowSizeBlur);
        HBox windowSizeRow = new HBox(8, windowTypeBox, new Label("宽"), windowWidthField,
                new Label("高"), windowHeightField);
        windowSizeRow.setAlignment(Pos.CENTER_LEFT);
        VBox windowCard = card("窗口大小", windowSizeRow,
                hint("自定义宽高下限 100；全屏时忽略宽高。"));

        gpuCheck.getStyleClass().add("settings-check");
        gpuCheck.setOnAction(e -> saveIfOverridden());
        VBox gpuCard = card("显卡", gpuCheck,
                hint("启动前写 HKCU\\Software\\Microsoft\\DirectX\\UserGpuPreferences，失败静默。"));

        priorityBox.getItems().setAll(LaunchSettings.Priority.values());
        priorityBox.getStyleClass().add("settings-combo");
        priorityBox.setPrefWidth(268);
        priorityBox.setOnAction(e -> saveIfOverridden());
        VBox priorityCard = card("进程优先级", priorityBox,
                hint("游戏进程启动后设置；「中」是系统默认优先级。"));

        optionsHint.getStyleClass().add("settings-hint");
        optionsHint.setWrapText(true);
        optionsHint.setMaxWidth(520);

        VBox pane = new VBox(14, overrideCard, memoryCard, gcCard, jvmCard, gameArgsCard,
                windowCard, gpuCard, priorityCard, optionsHint);
        pane.getStyleClass().add("page-cards");
        return pane;
    }

    // ===== 构建：Mod 管理 =====

    private VBox buildModsPane() {
        modsHint.getStyleClass().add("settings-hint");
        modsHint.setWrapText(true);
        modsHint.setMaxWidth(520);

        Button refresh = new Button("刷新");
        refresh.getStyleClass().add("ghost-button");
        refresh.setOnAction(e -> refreshMods());

        Button openMods = new Button("打开 Mod 文件夹");
        openMods.getStyleClass().add("ghost-button");
        openMods.setOnAction(e -> openFolder("Mod 文件夹", modsDir()));

        Button installMod = new Button("从文件安装");
        installMod.getStyleClass().add("ghost-button");
        installMod.setOnAction(e -> installModFromFile());

        Button downloadMod = new Button("下载新 Mod");
        downloadMod.getStyleClass().add("ghost-button");
        downloadMod.setOnAction(e -> onOpenModDownload.run());

        // 筛选：全部 / 可更新（「可更新」要调 Modrinth，只在选中时才联网）
        modsAllFilter.getStyleClass().add("ghost-button");
        modsAllFilter.setOnAction(e -> setUpdatableOnly(false));
        modsUpdatableFilter.getStyleClass().add("ghost-button");
        modsUpdatableFilter.setOnAction(e -> setUpdatableOnly(true));
        refreshModFilterStyle();

        javafx.scene.layout.FlowPane actions = new javafx.scene.layout.FlowPane(10, 8);
        actions.getChildren().addAll(refresh, openMods, installMod, downloadMod,
                modsAllFilter, modsUpdatableFilter);

        ScrollPane scroll = new ScrollPane(modRows);
        scroll.getStyleClass().add("mod-detail-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setPrefViewportHeight(420);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        VBox pane = new VBox(14, card("已安装的 Mod", modsHint, actions, scroll));
        pane.getStyleClass().add("page-cards");
        return pane;
    }

    private Path modsDir() {
        return version == null ? null : controller.modsDir(version.id());
    }

    /** 重新扫描 mods 目录并重绘列表（「更新」完成后外层也会调它）。 */
    public void refreshMods() {
        // 缓存命中时（同一会话重复打开）秒开；目录 mtime/文件数变化才重扫
        Path dir = modsDir();
        String targetId = version == null ? null : version.id();
        long seq = ++modsScanSeq;
        modsHint.setText("正在扫描 mods 目录…");
        modRows.getChildren().clear();
        Thread thread = new Thread(() -> {
            List<ModScanner.ModInfo> scanned = ModScanner.scanCached(dir);
            // 图标解码也在后台线程做完（整合包几百个 Mod，Logos 有的几百像素，逐张在 FX 线程解码会卡顿）
            java.util.Map<java.nio.file.Path, javafx.scene.image.Image> icons = new java.util.HashMap<>();
            if (scanned != null) {
                for (ModScanner.ModInfo info : scanned) {
                    javafx.scene.image.Image icon = modIcon(info);
                    if (icon != null) {
                        icons.put(info.path(), icon);
                    }
                }
            }
            javafx.application.Platform.runLater(() -> {
                // 只有「最后一次扫描」且仍是同一个版本时才渲染；旧版本/旧扫描的结果直接丢弃
                if (seq == modsScanSeq && version != null && targetId != null
                        && targetId.equals(version.id())) {
                    renderMods(scanned, icons);
                }
            });
        }, "npl-scan-mods");
        thread.setDaemon(true);
        thread.start();
    }

    private void renderMods(List<ModScanner.ModInfo> mods,
                            java.util.Map<java.nio.file.Path, javafx.scene.image.Image> icons) {
        currentMods = mods == null ? List.of() : mods;
        modRows.getChildren().clear();
        modRowNodes.clear();
        modRowStatus.clear();
        if (currentMods.isEmpty()) {
            Label empty = new Label("这个版本的 mods 文件夹是空的（或目录还不存在）。装一个 Mod 后这里会列出来。");
            empty.getStyleClass().add("settings-hint");
            empty.setWrapText(true);
            modRows.getChildren().add(empty);
            updateModsHint();
            return;
        }
        for (ModScanner.ModInfo info : currentMods) {
            HBox row = buildModRow(info, icons == null ? null : icons.get(info.path()));
            modRowNodes.put(modCacheKey(info), row);
            modRows.getChildren().add(row);
        }
        applyModFilter();
        // 已经在「可更新」筛选里：重扫后把没查过的补查一遍（已缓存的直接复用）
        if (updatableOnly) {
            startUpdateCheck();
        }
    }

    private HBox buildModRow(ModScanner.ModInfo info, javafx.scene.image.Image iconImage) {
        javafx.scene.image.ImageView iconView = new javafx.scene.image.ImageView();
        iconView.setFitWidth(36);
        iconView.setFitHeight(36);
        iconView.setPreserveRatio(true);
        if (iconImage != null) {
            iconView.setImage(iconImage);
        }

        Label name = new Label(info.displayName());
        name.getStyleClass().add("mod-detail-version");
        name.setWrapText(true);
        name.setMaxWidth(Double.MAX_VALUE);

        Label meta = new Label(modMetaText(info));
        meta.getStyleClass().add("mod-meta");
        meta.setWrapText(true);
        meta.setMaxWidth(Double.MAX_VALUE);

        VBox text = new VBox(2, name, meta);
        // 长文件名会把文本撑得很宽，HBox 挤掉后面按钮（按钮被压成「...」）：
        // 文本允许收缩，按钮禁止收缩到 pref 以下
        text.setMinWidth(0);
        HBox.setHgrow(text, Priority.ALWAYS);

        // 可更新筛选的检测结果（没查过时是空的，不占视觉噪声）
        Label status = new Label(modUpdateCache.getOrDefault(modCacheKey(info), ""));
        status.getStyleClass().add("mod-meta");
        status.setMinWidth(Region.USE_PREF_SIZE);
        modRowStatus.put(modCacheKey(info), status);

        Button update = new Button("更新");
        update.getStyleClass().add("ghost-button");
        update.setMinWidth(Region.USE_PREF_SIZE);
        update.setOnAction(e -> {
            update.setDisable(true);
            update.setText("更新中…");
            onUpdateMod.accept(info);
        });

        Button toggle = new Button(info.enabled() ? "禁用" : "启用");
        toggle.getStyleClass().add("ghost-button");
        toggle.setMinWidth(Region.USE_PREF_SIZE);
        toggle.setOnAction(e -> toggleMod(info));

        Button delete = new Button("删除");
        delete.getStyleClass().add("ghost-button");
        delete.setMinWidth(Region.USE_PREF_SIZE);
        delete.setOnAction(e -> deleteMod(info, delete));

        HBox row = new HBox(10, iconView, text, status, update, toggle, delete);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("mod-detail-row");
        return row;
    }

    // ===== Mod 管理：可更新筛选 =====

    /** 检测缓存 / 行索引的 key：版本 + modId + 本地版本 + 文件名。 */
    private String modCacheKey(ModScanner.ModInfo info) {
        return (version == null ? "" : version.id()) + "|" + info.modId() + "|"
                + info.version() + "|" + info.fileName();
    }

    private void setUpdatableOnly(boolean only) {
        if (updatableOnly == only) {
            return;
        }
        updatableOnly = only;
        refreshModFilterStyle();
        if (only) {
            startUpdateCheck();
        }
        applyModFilter();
    }

    /** 选中态用 ghost-button-active（launcher.css）。 */
    private void refreshModFilterStyle() {
        modsAllFilter.getStyleClass().remove("ghost-button-active");
        modsUpdatableFilter.getStyleClass().remove("ghost-button-active");
        (updatableOnly ? modsUpdatableFilter : modsAllFilter)
                .getStyleClass().add("ghost-button-active");
    }

    /** 按当前筛选重算每行显隐。 */
    private void applyModFilter() {
        for (java.util.Map.Entry<String, HBox> entry : modRowNodes.entrySet()) {
            boolean visible = modRowVisible(entry.getKey());
            entry.getValue().setVisible(visible);
            entry.getValue().setManaged(visible);
        }
        updateModsHint();
    }

    /**
     * 「可更新」筛选下只隐藏<b>确定已是最新</b>的；
     * 检测中 / 无法检测（没有 modId、Modrinth 未收录、网络不通）都留着并标出原因，
     * 否则用户会以为那些 Mod「消失了」。
     */
    private boolean modRowVisible(String key) {
        if (!updatableOnly) {
            return true;
        }
        String status = modUpdateCache.get(key);
        return status == null || !STATUS_LATEST.equals(status);
    }

    /**
     * 并发（4 线程）查每个 Mod 在 Modrinth 上的最新版本，结果写进 modUpdateCache。
     *
     * <p>只在「可更新」筛选下调用：每个 Mod 一次请求，已经查过的（同一版本 + 同一个 jar）
     * 直接用缓存，不重复联网。任何失败都只显示「无法检测」，不弹错误。</p>
     */
    private void startUpdateCheck() {
        if (version == null || currentMods.isEmpty()) {
            return;
        }
        String mc = version.mcVersion();
        java.util.Set<com.yjx.launcher.loader.LoaderType> loaders = version.loaderType() == null
                ? java.util.Set.of()
                : java.util.Set.of(version.loaderType());
        for (ModScanner.ModInfo info : currentMods) {
            String key = modCacheKey(info);
            if (modUpdateCache.containsKey(key)) {
                continue;
            }
            String modId = info.modId();
            String localVersion = info.version();
            if (modId == null || modId.isBlank() || localVersion == null) {
                // 读不到 modId / 版本号（坏 jar、非标准结构）：没有可比对的依据
                modUpdateCache.put(key, STATUS_UNKNOWN);
                Label label = modRowStatus.get(key);
                if (label != null) {
                    label.setText(STATUS_UNKNOWN);
                }
                continue;
            }
            modUpdateCache.put(key, STATUS_CHECKING);
            Label checking = modRowStatus.get(key);
            if (checking != null) {
                checking.setText(STATUS_CHECKING);
            }
            updateWorkers.execute(() -> {
                String latest = controller.latestModVersion(modId, mc, loaders);
                String status = latest == null
                        ? STATUS_UNKNOWN
                        : (sameVersion(latest, localVersion) ? STATUS_LATEST : "可更新 → " + latest);
                modUpdateCache.put(key, status);
                javafx.application.Platform.runLater(() -> applyUpdateResult(key));
            });
        }
        updateModsHint();
    }

    /** 某个 Mod 的检测结果回来了：只改这一行的文字与显隐（不重扫、不重排）。 */
    private void applyUpdateResult(String key) {
        HBox row = modRowNodes.get(key);
        if (version == null || row == null) {
            // 已经切到别的版本 / 列表重扫过：结果作废（缓存保留，下次同版本直接用）
            return;
        }
        Label status = modRowStatus.get(key);
        if (status != null) {
            status.setText(modUpdateCache.getOrDefault(key, ""));
        }
        boolean visible = modRowVisible(key);
        row.setVisible(visible);
        row.setManaged(visible);
        updateModsHint();
    }

    /**
     * 版本号比对（启发式）：归一化后相等，或短的那个是长的子串就算同一个版本。
     *
     * <p>本地 jar 里的版本号常见 {@code 0.5.11+mc1.20.1} / {@code 1.20.1-0.5.11}，
     * Modrinth 的 version_number 可能只是 {@code 0.5.11}；直接字符串比较会误报「可更新」。</p>
     */
    private static boolean sameVersion(String a, String b) {
        String x = normalizeVersion(a);
        String y = normalizeVersion(b);
        if (x.isEmpty() || y.isEmpty()) {
            return false;
        }
        if (x.equals(y)) {
            return true;
        }
        String longer = x.length() >= y.length() ? x : y;
        String shorter = x.length() >= y.length() ? y : x;
        return shorter.length() >= 3 && longer.contains(shorter);
    }

    private static String normalizeVersion(String version) {
        if (version == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (char c : version.toLowerCase().toCharArray()) {
            if (Character.isLetterOrDigit(c) || c == '.') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private void updateModsHint() {
        if (currentMods.isEmpty()) {
            modsHint.setText("没有已安装的 Mod");
            return;
        }
        long enabled = currentMods.stream().filter(ModScanner.ModInfo::enabled).count();
        StringBuilder text = new StringBuilder("共 ").append(currentMods.size())
                .append(" 个，启用 ").append(enabled).append(" 个");
        if (updatableOnly) {
            int checking = 0;
            int updatable = 0;
            int unknown = 0;
            int latest = 0;
            for (ModScanner.ModInfo info : currentMods) {
                String status = modUpdateCache.get(modCacheKey(info));
                if (status == null || STATUS_CHECKING.equals(status)) {
                    checking++;
                } else if (STATUS_LATEST.equals(status)) {
                    latest++;
                } else if (status.startsWith("可更新")) {
                    updatable++;
                } else {
                    unknown++;
                }
            }
            text.append(" · 可更新筛选：可更新 ").append(updatable)
                    .append(" 个，已是最新 ").append(latest)
                    .append(" 个（已隐藏），检测中 ").append(checking)
                    .append(" 个，无法检测 ").append(unknown).append(" 个");
        } else {
            text.append("；禁用只是把扩展名改成 .jar.disabled，文件还在，随时能启用回来。");
        }
        modsHint.setText(text.toString());
    }

    private static String modMetaText(ModScanner.ModInfo info) {
        List<String> parts = new ArrayList<>();
        if (info.modId() != null) {
            parts.add(info.modId());
        }
        if (info.version() != null) {
            parts.add("v" + info.version());
        }
        if (info.loader() != null) {
            parts.add(info.loader());
        }
        parts.add(info.fileName());
        return String.join(" · ", parts) + (info.enabled() ? "" : " · 已禁用");
    }

    private void toggleMod(ModScanner.ModInfo info) {
        try {
            if (info.enabled()) {
                ModScanner.disable(info.path());
            } else {
                ModScanner.enable(info.path());
            }
            refreshMods();
        } catch (IOException e) {
            modsHint.setText("操作失败：" + e.getMessage());
        }
    }

    private void deleteMod(ModScanner.ModInfo info, Button button) {
        // 两段式确认：点第一下变「确认删除」，再点才真删（避免误删）
        if (!"确认删除".equals(button.getText())) {
            button.setText("确认删除");
            return;
        }
        try {
            ModScanner.delete(info.path());
            refreshMods();
        } catch (IOException e) {
            modsHint.setText("删除失败：" + e.getMessage());
        }
    }

    // ===== 页面切换 =====

    private void showPage(int index) {
        javafx.scene.Node[] nodes = content.getChildren().toArray(javafx.scene.Node[]::new);
        for (int i = 0; i < nodes.length; i++) {
            boolean active = i == index;
            nodes[i].setVisible(active);
            nodes[i].setManaged(active);
        }
        if (index == 1) {
            refreshOptions();
        } else if (index == 2) {
            refreshMods();
        }
    }

    private void selectNav(Button active) {
        for (Button nav : new Button[]{overviewNav, optionsNav, modsNav}) {
            nav.getStyleClass().remove("page-nav-button-active");
        }
        active.getStyleClass().add("page-nav-button-active");
        if (active == overviewNav) {
            showPage(0);
        } else if (active == optionsNav) {
            showPage(1);
        } else if (active == modsNav) {
            showPage(2);
        }
    }

    // ===== 版本级启动参数：读写 =====

    /** 从配置加载该版本当前生效的设置（版本快照优先，缺键继承全局）。 */
    private void refreshOptions() {
        if (version == null) {
            return;
        }
        // 进入本页前若还有防抖中的文本改动，先落盘再读，避免刚输入的内容被旧快照盖掉
        flushOptionsSave();
        String id = version.id();
        syncingOptions = true;
        try {
            LaunchSettings.Values effective = VersionSettings.resolve(id, LaunchSettings.load());
            boolean overridden = VersionSettings.hasOverrides(id);
            if (!overridden && !VersionSettings.isGlobalOnly(id)) {
                // 默认开启版本级独立设置：第一次打开版本设置时以全局值为基准落一份快照。
                // 用户手动取消过（isGlobalOnly）就不再自动补。
                VersionSettings.save(id, effective);
                overridden = true;
            }
            applyOptions(effective, overridden);
        } finally {
            syncingOptions = false;
        }
        updateOptionsHint();
    }

    /** 把设置值套到控件上（不落盘、不自动开快照）。 */
    private void applyOptions(LaunchSettings.Values effective, boolean overridden) {
        overrideCheck.setSelected(overridden);
        ramAuto.setSelected(effective.ramMode() == LaunchSettings.RamMode.AUTO);
        ramCustom.setSelected(effective.ramMode() != LaunchSettings.RamMode.AUTO);
        memoryField.setText(String.valueOf(effective.memoryMb()));
        gcModeBox.setValue(effective.gcMode());
        jvmArgsArea.setText(effective.jvmArgs() == null ? "" : effective.jvmArgs());
        gameArgsField.setText(effective.gameArgs() == null ? "" : effective.gameArgs());
        windowTypeBox.setValue(effective.windowType());
        windowWidthField.setText(String.valueOf(effective.windowWidth()));
        windowHeightField.setText(String.valueOf(effective.windowHeight()));
        gpuCheck.setSelected(effective.highPerformanceGpu());
        priorityBox.setValue(effective.processPriority());
        setOptionsEnabled(overridden);
        refreshMemoryHint();
        refreshWindowControls();
    }

    private LaunchSettings.Values currentOptions() {
        LaunchSettings.Values global = LaunchSettings.load();
        int width = parseInt(windowWidthField.getText(), global.effectiveWidth());
        int height = parseInt(windowHeightField.getText(), global.effectiveHeight());
        int memory = parseInt(memoryField.getText(), global.memoryMb());
        return new LaunchSettings.Values(
                ramAuto.isSelected() ? LaunchSettings.RamMode.AUTO : LaunchSettings.RamMode.CUSTOM,
                memory,
                gcModeBox.getValue() == null ? LaunchSettings.GcMode.G1_TUNED : gcModeBox.getValue(),
                jvmArgsArea.getText() == null ? "" : jvmArgsArea.getText().strip(),
                gameArgsField.getText() == null ? "" : gameArgsField.getText().strip(),
                gpuCheck.isSelected(),
                priorityBox.getValue() == null ? LaunchSettings.Priority.NORMAL : priorityBox.getValue(),
                windowTypeBox.getValue() == null ? LaunchSettings.WindowType.DEFAULT : windowTypeBox.getValue(),
                LaunchSettings.clampSize(width),
                LaunchSettings.clampSize(height),
                global.launcherVisible());
    }

    /** 控件被改动：只有启用了「独立设置」才落盘。 */
    private void scheduleOptionsSave() {
        if (syncingOptions || version == null || !overrideCheck.isSelected()) {
            return;
        }
        optionsSavePending = true;
        optionsSaveDelay.playFromStart();
    }

    /** 立即提交防抖中的文本改动（失焦 / 切页 / 切版本时调用）。 */
    private void flushOptionsSave() {
        optionsSaveDelay.stop();
        if (!optionsSavePending) {
            return;
        }
        optionsSavePending = false;
        saveIfOverridden();
    }

    private void saveIfOverridden() {
        optionsSaveDelay.stop();
        optionsSavePending = false;
        if (syncingOptions || version == null || !overrideCheck.isSelected()) {
            return;
        }
        VersionSettings.save(version.id(), currentOptions());
        updateOptionsHint();
        notifyOptionsChanged();
    }

    private void notifyOptionsChanged() {
        if (version != null) {
            onOptionsChanged.accept(VersionSettings.resolve(version.id(), LaunchSettings.load()));
        }
    }

    private void setOptionsEnabled(boolean enabled) {
        for (javafx.scene.Node node : new javafx.scene.Node[]{
                ramAuto, ramCustom, memoryField, gcModeBox, jvmArgsArea, gameArgsField,
                windowTypeBox, windowWidthField, windowHeightField, gpuCheck, priorityBox}) {
            node.setDisable(!enabled);
        }
        refreshWindowControls();
    }

    private void refreshMemoryHint() {
        int mods = MemoryPlanner.countMods(controller.gameDir(), version == null ? null : version.id());
        long total = MemoryPlanner.totalMemoryMb();
        int auto = MemoryPlanner.suggestMb(total, mods);
        if (ramAuto.isSelected()) {
            memoryHint.setText("本机 " + MemoryPlanner.gb((int) total) + " · 已装 " + mods
                    + " 个 Mod → 建议 " + MemoryPlanner.gb(auto) + "（按物理内存和 Mod 数现算）");
        } else {
            int memory = parseInt(memoryField.getText(), 0);
            memoryHint.setText("本机 " + MemoryPlanner.gb((int) total) + " · 已装 " + mods
                    + " 个 Mod（自动档建议 " + MemoryPlanner.gb(auto) + "）"
                    + (memory > 0 ? " · 单位 MB（-Xmx）" : ""));
        }
    }

    private void refreshWindowControls() {
        LaunchSettings.WindowType type = windowTypeBox.getValue();
        boolean custom = type == LaunchSettings.WindowType.CUSTOM;
        windowWidthField.setDisable(!overrideCheck.isSelected() || !custom);
        windowHeightField.setDisable(!overrideCheck.isSelected() || !custom);
        if (type == LaunchSettings.WindowType.FULLSCREEN) {
            windowWidthField.setDisable(true);
            windowHeightField.setDisable(true);
        }
    }

    private void updateOptionsHint() {
        if (version == null) {
            return;
        }
        if (overrideCheck.isSelected()) {
            optionsHint.setText("独立设置已启用：改动立即写入 " + VersionSettings.fileFor(version.id())
                    + "，只对这个版本生效。");
        } else {
            optionsHint.setText("跟随全局设置：要单独调这个版本，勾选上方开关。");
        }
    }

    // ===== 导航 =====

    private VBox card(String titleText, javafx.scene.Node... children) {
        Label cardTitle = new Label(titleText);
        cardTitle.getStyleClass().add("card-title");
        VBox box = new VBox(10);
        box.getStyleClass().add("page-card");
        box.getChildren().add(cardTitle);
        box.getChildren().addAll(children);
        return box;
    }

    private static Label sectionTitle(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("settings-section-title");
        return label;
    }

    private static Label hint(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("settings-hint");
        label.setWrapText(true);
        label.setMaxWidth(520);
        return label;
    }

    private static int addRow(GridPane grid, int row, String key, Label value) {
        Label keyLabel = new Label(key);
        keyLabel.getStyleClass().add("info-key");
        value.getStyleClass().add("info-value");
        value.setWrapText(true);
        value.setMaxWidth(460);
        grid.addRow(row, keyLabel, value);
        return row + 1;
    }

    private void styleAction(Button button, String text, Runnable action) {
        button.setText(text);
        button.getStyleClass().add("ghost-button");
        button.setOnAction(e -> action.run());
    }

    private static int parseInt(String text, int fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            int value = Integer.parseInt(text.strip());
            return value > 0 ? value : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    // ===== 对外 =====

    public void setOnBack(Runnable action) {
        this.onBack = action == null ? () -> {
        } : action;
    }

    /** 版本级设置变化（AppShell 用来更新左栏提示）。 */
    public void setOnOptionsChanged(Consumer<LaunchSettings.Values> action) {
        this.onOptionsChanged = action == null ? values -> {
        } : action;
    }

    /** 版本重命名完成（外层把 selectedVersion 改到新 id 并刷新列表）。 */
    public void setOnVersionRenamed(java.util.function.BiConsumer<String, String> action) {
        this.onVersionRenamed = action == null ? (oldId, newId) -> {
        } : action;
    }

    /** 版本删除完成（外层清理选中状态并刷新列表）。 */
    public void setOnVersionDeleted(Consumer<String> action) {
        this.onVersionDeleted = action == null ? id -> {
        } : action;
    }

    /** 点「删除版本」时请求外层弹确认遮罩。 */
    public void setOnDeleteRequested(Consumer<String> action) {
        this.onDeleteRequested = action == null ? id -> {
        } : action;
    }

    /** 「下载新 Mod」：切到下载中心的 Mod 页签。 */
    public void setOnOpenModDownload(Runnable action) {
        this.onOpenModDownload = action == null ? () -> {
        } : action;
    }

    /** 「更新」按钮：外层负责查 Modrinth 最新版并下载替换。 */
    public void setOnUpdateMod(Consumer<ModScanner.ModInfo> action) {
        this.onUpdateMod = action == null ? info -> {
        } : action;
    }

    /** 「导出启动脚本」：外层生成命令行、写 launch.bat，并把结果写回 {@link #setActionHint}。 */
    public void setOnExportLaunchScript(Runnable action) {
        this.onExportLaunchScript = action == null ? () -> {
        } : action;
    }

    /** 「补全文件」（参数是版本 id）：外层走现有安装流程校验 SHA1 并补下缺失文件。 */
    public void setOnRepairFiles(Consumer<String> action) {
        this.onRepairFiles = action == null ? id -> {
        } : action;
    }

    /** 安装 / 下载 / 启动期间禁用会读写版本文件的入口（补全文件、导出启动脚本）。 */
    public void setBusy(boolean busy) {
        repairButton.setDisable(busy);
        exportScriptButton.setDisable(busy);
    }

    /** 往「版本管理」卡片的提示行写一句话（导出 / 补全的结果）。 */
    public void setActionHint(String text) {
        versionActionHint.setText(text == null ? "" : text);
    }

    public LauncherService.InstalledVersion version() {
        return version;
    }

    /** 打开该版本的设置页（预览脚本也会调用）。 */
    public void show(LauncherService.InstalledVersion target) {
        if (target == null) {
            return;
        }
        // 切版本前先把上一版本还在防抖等待的文本改动落盘，避免写错版本或丢失
        flushOptionsSave();
        this.version = target;
        title.setText("版本设置 - " + target.displayName());

        versionIdValue.setText(target.id());
        mcVersionValue.setText(target.mcVersion());
        loaderValue.setText(target.isVanilla()
                ? "原版"
                : target.loaderType().displayName() + " " + target.loaderVersion());
        gameDirValue.setText(controller.gameDir().toString());

        Path root = controller.gameDir();
        versionDir = root.resolve("versions").resolve(target.id());
        boolean modded = target.loaderType() != null;
        boolean instance = modded
                || Files.isRegularFile(versionDir.resolve("options.txt"))
                || Files.isDirectory(versionDir.resolve("saves"))
                || Files.isDirectory(versionDir.resolve("mods"))
                || Files.isDirectory(versionDir.resolve("config"));
        Path instanceDir = instance ? versionDir : root;

        updateFolderButton(versionFolderButton, versionDir, "版本文件夹");
        updateFolderButton(savesFolderButton, instanceDir.resolve("saves"), "存档文件夹");
        updateFolderButton(modsFolderButton, instanceDir.resolve("mods"), "Mod 文件夹");
        folderHint.setText("存档 / Mod 文件夹不存在时为禁用状态（先启动一次游戏，或手动创建对应目录）");

        javaValue.setText("检测中…");
        controller.loadRequiredJava(target.id(),
                required -> javaValue.setText(required > 0 ? "Java " + required + " 或更高" : "未声明"),
                error -> javaValue.setText("未知"));

        refreshOptions();
        refreshDescription();
        refreshFavoriteButton();
        refreshVersionIcon();
        selectNav(overviewNav);
        showPage(0);
    }

    private void updateFolderButton(Button button, Path dir, String label) {
        boolean exists = dir != null && Files.isDirectory(dir);
        button.setDisable(!exists);
        button.setTooltip(new Tooltip(exists ? dir.toString() : label + "不存在：" + dir));
    }

    private Path instancePath(String child) {
        if (versionDir == null || version == null) {
            return null;
        }
        Path root = controller.gameDir();
        boolean modded = version.loaderType() != null;
        boolean instance = modded
                || Files.isRegularFile(versionDir.resolve("options.txt"))
                || Files.isDirectory(versionDir.resolve("saves"))
                || Files.isDirectory(versionDir.resolve("mods"))
                || Files.isDirectory(versionDir.resolve("config"));
        return (instance ? versionDir : root).resolve(child);
    }

    private void openVersionFolder() {
        openFolder("版本文件夹", versionDir);
    }

    private void openFolder(String label, Path dir) {
        if (dir == null || !Files.isDirectory(dir)) {
            folderHint.setText(label + "不存在：" + dir);
            return;
        }
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(dir.toFile());
                return;
            }
        } catch (Exception ignored) {
            // 回退到 explorer
        }
        try {
            new ProcessBuilder("explorer.exe", dir.toFile().getAbsolutePath()).start();
        } catch (Exception e) {
            folderHint.setText("打开失败：" + dir + "（" + e.getMessage() + "）");
        }
    }
}
