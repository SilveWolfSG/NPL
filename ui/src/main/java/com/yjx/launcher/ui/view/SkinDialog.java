package com.yjx.launcher.ui.view;

import com.yjx.launcher.LauncherPaths;
import com.yjx.launcher.LauncherService;
import com.yjx.launcher.mod.ResourceProject;
import com.yjx.launcher.mod.ResourceSearcher;
import com.yjx.launcher.mod.ResourceType;
import com.yjx.launcher.mod.SearchQuery;
import com.yjx.launcher.net.Http;
import com.yjx.launcher.skin.SkinApplier;
import com.yjx.launcher.skin.SkinInfo;
import com.yjx.launcher.skin.SkinResult;
import com.yjx.launcher.skin.SkinStore;
import com.yjx.launcher.ui.LaunchController;
import com.yjx.launcher.ui.config.UiTheme;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;
import javafx.util.StringConverter;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 「离线皮肤」对话框：选版本 → 选皮肤 → 应用。
 *
 * <p>两条完全不同的落地方式（判定与写盘都在 core 的
 * {@link com.yjx.launcher.skin.SkinApplier} 里，这里只负责显示和调用）：</p>
 * <ul>
 *   <li><b>1.19.2 及以前</b>：生成资源包 {@code resourcepacks/NPL-Skin.zip} 覆盖内置默认皮肤，
 *       并写进 {@code options.txt} 的 {@code resourcePacks}；</li>
 *   <li><b>1.19.3 及以上</b>：1.19.3 皮肤系统重构后资源包覆盖不可靠，必须装 CustomSkinLoader。
 *       没装时这里只提示，不静默下载；点「自动安装」才去 Modrinth / CurseForge 搜并下到 mods。</li>
 * </ul>
 *
 * <p>无边框卡片、拖拽移动、ESC 关闭，和 {@link RenameDialog} / {@link OfflineHistoryDialog}
 * 一致；配色全部走 {@code -np-*} 变量，浅色 / 深色主题都会跟着 {@link UiTheme} 广播变。</p>
 */
public final class SkinDialog {

    /** 预览区边长（64 的整数倍放大，最近邻取样，像素不会糊）。 */
    private static final double PREVIEW_SIZE = 160;
    private static final double PREVIEW_IMAGE = 148;
    /** 列表区高度。 */
    private static final double LIST_HEIGHT = 210;

    /** 模型下拉的两条文案（也是 {@link #modelKey()} 的判定依据，别再写散落的字符串）。 */
    private static final String MODEL_LABEL_WIDE = "宽臂 Steve";
    private static final String MODEL_LABEL_SLIM = "细臂 Alex";

    /** 皮肤库（~/.nullpointer/skins）。 */
    private final SkinStore store = new SkinStore();
    private final LaunchController controller;
    private final Supplier<List<LauncherService.InstalledVersion>> installedSupplier;

    private final Stage stage = new Stage();
    private final ComboBox<LauncherService.InstalledVersion> versionBox = new ComboBox<>();
    private final ComboBox<String> modelBox = new ComboBox<>();
    private final ImageView preview = new ImageView();
    private final Label previewName = new Label("未选择皮肤");
    private final Label previewMeta = new Label("导入或点左侧列表里的皮肤");
    private final VBox skinList = new VBox(6);
    private final ScrollPane listScroll = new ScrollPane(skinList);
    private final Label routeLabel = new Label();
    private final Label statusLabel = new Label(" ");
    private final Label emptyLabel = new Label("皮肤库还是空的，点「导入皮肤…」选一个 PNG");
    private final Button importButton = new Button("导入皮肤…");
    private final Button deleteButton = new Button("删除");
    private final Button installCslButton = new Button("自动安装 CustomSkinLoader");
    private final Button applyButton = new Button("应用");
    private final Button closeButton = new Button("关闭");

    /** 名字 → 列表行（预览脚本点真实行用）。 */
    private final Map<String, Node> rows = new LinkedHashMap<>();
    private SkinInfo selectedSkin;
    /** 删除要按两次：第一次变「确认删除」，换个选中就复位。 */
    private boolean deleteArmed;
    private boolean installing;
    /** 正在后台应用皮肤（写资源包 / options.txt / CustomSkinLoader 配置）：防重复点击。 */
    private boolean applying;
    private double dragX;
    private double dragY;

    public SkinDialog(Window owner, LaunchController controller,
                      Supplier<List<LauncherService.InstalledVersion>> installedSupplier) {
        this.controller = controller;
        this.installedSupplier = installedSupplier == null ? List::of : installedSupplier;

        StackPane root = buildRoot();
        Scene scene = new Scene(root, 660, 636);
        String css = UiTheme.stylesheet();
        if (css != null) {
            scene.getStylesheets().add(css);
        }
        UiTheme.decorate(root);

        stage.initOwner(owner);
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.initStyle(StageStyle.UNDECORATED);
        stage.setTitle("离线皮肤");
        stage.setResizable(false);
        stage.setScene(scene);

        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                close();
            }
        });

        root.setOnMousePressed(e -> {
            dragX = e.getScreenX() - stage.getX();
            dragY = e.getScreenY() - stage.getY();
        });
        root.setOnMouseDragged(e -> {
            stage.setX(e.getScreenX() - dragX);
            stage.setY(e.getScreenY() - dragY);
        });

        store.ensureDir();
        refreshVersions();
        refreshList();
        refreshSelection();
        refreshControls();
    }

    // ===== 构建 =====

    private StackPane buildRoot() {
        Label title = new Label("离线皮肤");
        title.getStyleClass().add("dialog-title");

        Label hint = new Label("皮肤存在本机皮肤库（" + store.dir() + "），可以给任意已安装版本应用。");
        hint.getStyleClass().add("dialog-hint");
        hint.setWrapText(true);
        hint.setPrefWidth(600);
        hint.setMaxWidth(600);

        // ===== 目标版本 =====
        Label versionLabel = new Label("目标版本");
        versionLabel.getStyleClass().add("mod-filter-label");
        versionBox.getStyleClass().add("mod-version-box");
        versionBox.setPrefWidth(340);
        versionBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(LauncherService.InstalledVersion value) {
                return value == null ? "未选择" : value.displayName();
            }

            @Override
            public LauncherService.InstalledVersion fromString(String text) {
                return null;
            }
        });
        versionBox.valueProperty().addListener((obs, oldValue, value) -> {
            refreshRoute();
            refreshControls();
        });
        Region versionSpacer = new Region();
        HBox.setHgrow(versionSpacer, Priority.ALWAYS);
        HBox versionRow = new HBox(10, versionLabel, versionBox, versionSpacer);
        versionRow.setAlignment(Pos.CENTER_LEFT);

        // ===== 左：预览 + 模型 =====
        StackPane previewBox = new StackPane(preview);
        previewBox.getStyleClass().add("skin-preview-box");
        previewBox.setMinSize(PREVIEW_SIZE, PREVIEW_SIZE);
        previewBox.setPrefSize(PREVIEW_SIZE, PREVIEW_SIZE);
        previewBox.setMaxSize(PREVIEW_SIZE, PREVIEW_SIZE);
        preview.setFitWidth(PREVIEW_IMAGE);
        preview.setFitHeight(PREVIEW_IMAGE);
        preview.setPreserveRatio(true);
        // 最近邻放大：64px 的皮肤图放大到 148px，保持像素块而不是糊成一片
        preview.setSmooth(false);

        previewName.getStyleClass().add("skin-name");
        previewName.setMaxWidth(PREVIEW_SIZE);
        previewMeta.getStyleClass().add("skin-meta");
        previewMeta.setWrapText(true);
        previewMeta.setPrefWidth(PREVIEW_SIZE);
        previewMeta.setMaxWidth(PREVIEW_SIZE);
        previewMeta.setMinHeight(Region.USE_PREF_SIZE);

        Label modelLabel = new Label("模型");
        modelLabel.getStyleClass().add("mod-filter-label");
        modelBox.getStyleClass().add("mod-version-box");
        modelBox.getItems().setAll(modelLabel(SkinApplier.MODEL_WIDE), modelLabel(SkinApplier.MODEL_SLIM));
        modelBox.setValue(modelLabel(SkinApplier.MODEL_WIDE));
        modelBox.setPrefWidth(PREVIEW_SIZE);
        modelBox.setMaxWidth(PREVIEW_SIZE);
        modelBox.setTooltip(new Tooltip("宽臂 Steve / 细臂 Alex：离线玩家没有正版皮肤档案，"
                + "模型只能由启动器指定"));
        modelBox.valueProperty().addListener((obs, oldValue, value) -> refreshPreviewMeta());
        // 左栏只有 160 宽，标签放上面竖向排（横排放不下会把「模型」二字挤成省略号）
        VBox modelRow = new VBox(4, modelLabel, modelBox);
        modelRow.setAlignment(Pos.CENTER_LEFT);

        VBox left = new VBox(8, previewBox, previewName, previewMeta, modelRow);
        left.setMinWidth(PREVIEW_SIZE + 4);
        left.setPrefWidth(PREVIEW_SIZE + 4);
        left.setMaxWidth(PREVIEW_SIZE + 4);

        // ===== 右：皮肤库列表 =====
        Label listTitle = new Label("皮肤库");
        listTitle.getStyleClass().add("dialog-section-title");
        Label listHint = new Label("点击选中，右侧「删除」从库里移除");
        listHint.getStyleClass().add("dialog-hint");
        Region listSpacer = new Region();
        HBox.setHgrow(listSpacer, Priority.ALWAYS);
        HBox listHeader = new HBox(8, listTitle, listSpacer, listHint);
        listHeader.setAlignment(Pos.CENTER_LEFT);

        emptyLabel.getStyleClass().add("skin-empty");
        emptyLabel.setWrapText(true);
        emptyLabel.setMaxWidth(Double.MAX_VALUE);

        skinList.getStyleClass().add("skin-list");
        listScroll.getStyleClass().add("skin-scroll");
        listScroll.setFitToWidth(true);
        listScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        listScroll.setContent(skinList);
        listScroll.setPrefHeight(LIST_HEIGHT);
        listScroll.setMinHeight(LIST_HEIGHT);
        VBox.setVgrow(listScroll, Priority.ALWAYS);

        importButton.getStyleClass().add("ghost-button");
        importButton.setOnAction(e -> importSkin());
        deleteButton.getStyleClass().add("skin-delete");
        deleteButton.setOnAction(e -> requestDelete());
        deleteButton.setDisable(true);

        Region importSpacer = new Region();
        HBox.setHgrow(importSpacer, Priority.ALWAYS);
        HBox listButtons = new HBox(8, importButton, importSpacer, deleteButton);
        listButtons.setAlignment(Pos.CENTER_LEFT);

        VBox right = new VBox(8, listHeader, listScroll, listButtons);
        HBox.setHgrow(right, Priority.ALWAYS);

        HBox center = new HBox(16, left, right);
        center.setAlignment(Pos.TOP_LEFT);

        // ===== 应用路径提示 =====
        routeLabel.getStyleClass().add("skin-route");
        routeLabel.setWrapText(true);
        routeLabel.setPrefWidth(430);
        routeLabel.setMaxWidth(430);
        routeLabel.setMinHeight(Region.USE_PREF_SIZE);

        installCslButton.getStyleClass().add("ghost-button");
        installCslButton.setVisible(false);
        installCslButton.setManaged(false);
        installCslButton.setOnAction(e -> installCustomSkinLoader());

        HBox routeRow = new HBox(10, routeLabel, installCslButton);
        routeRow.setAlignment(Pos.CENTER_LEFT);
        routeRow.getStyleClass().add("skin-route-row");

        statusLabel.getStyleClass().add("dialog-hint");
        statusLabel.setWrapText(true);
        statusLabel.setPrefWidth(600);
        statusLabel.setMaxWidth(600);
        statusLabel.setMinHeight(Region.USE_PREF_SIZE);

        // ===== 声明（用户明确要求的一段话） =====
        Label disclaimer = new Label(DISCLAIMER);
        disclaimer.getStyleClass().add("dialog-warn");
        disclaimer.setWrapText(true);
        disclaimer.setPrefWidth(600);
        disclaimer.setMaxWidth(600);
        disclaimer.setMinHeight(Region.USE_PREF_SIZE);

        closeButton.getStyleClass().add("ghost-button");
        closeButton.setOnAction(e -> close());
        applyButton.getStyleClass().add("primary-button");
        applyButton.setDefaultButton(true);
        applyButton.setOnAction(e -> applySkin());
        Region buttonsSpacer = new Region();
        HBox.setHgrow(buttonsSpacer, Priority.ALWAYS);
        HBox buttons = new HBox(10, buttonsSpacer, closeButton, applyButton);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        VBox card = new VBox(12, title, hint, versionRow, center, routeRow, statusLabel,
                disclaimer, buttons);
        card.getStyleClass().add("dialog-card");
        card.setPadding(new Insets(22, 24, 18, 24));

        StackPane root = new StackPane(card);
        root.getStyleClass().add("dialog-root");
        root.setPickOnBounds(true);
        return root;
    }

    // ===== 版本 / 路径提示 =====

    private void refreshVersions() {
        List<LauncherService.InstalledVersion> list = new ArrayList<>(installedSupplier.get());
        LauncherService.InstalledVersion keep = versionBox.getValue();
        versionBox.getItems().setAll(list);
        if (keep != null && list.contains(keep)) {
            versionBox.setValue(keep);
        } else if (!list.isEmpty()) {
            versionBox.setValue(list.get(0));
        } else {
            versionBox.setValue(null);
        }
    }

    /** 选中版本的 MC 版本号：优先版本 JSON 的 clientVersion（加载器版本合并后也有）。 */
    private String mcVersionOf(LauncherService.InstalledVersion version) {
        if (version == null) {
            return null;
        }
        Path json = new LauncherPaths(controller.gameDir()).versionJson(version.id());
        String fromJson = SkinApplier.clientVersionOf(json);
        return fromJson == null || fromJson.isBlank() ? version.mcVersion() : fromJson;
    }

    private SkinApplier applierFor(LauncherService.InstalledVersion version) {
        Path mods = controller.modsDir(version.id());
        Path gameDir = mods.getParent() == null ? controller.gameDir() : mods.getParent();
        return new SkinApplier(gameDir, mods, version.id(), mcVersionOf(version));
    }

    /** 根据选中版本刷新「这次会怎么改」的一行说明 + 自动安装按钮。 */
    private void refreshRoute() {
        LauncherService.InstalledVersion version = versionBox.getValue();
        installCslButton.setVisible(false);
        installCslButton.setManaged(false);
        routeLabel.getStyleClass().setAll("skin-route");

        if (version == null) {
            routeLabel.setText("还没有已安装的版本，请先在下载中心装一个");
            return;
        }
        SkinApplier applier = applierFor(version);
        if (!applier.needsCustomSkinLoader()) {
            routeLabel.setText("将通过资源包覆盖默认皮肤（仅 1.19.2 及以前有效）");
            return;
        }
        boolean hasCsl = applier.hasCustomSkinLoader();
        if (hasCsl) {
            routeLabel.setText("将写入 CustomSkinLoader 配置（已检测到 "
                    + applier.customSkinLoaderJars().get(0).getFileName() + "）");
        } else {
            routeLabel.getStyleClass().setAll("skin-route", "skin-route-warn");
            routeLabel.setText(version.loaderType() == null
                    ? "需要先安装 CustomSkinLoader；但该版本是原版，原版加载不了 mod —— "
                    + "请改用 Fabric / Forge / NeoForge 版本，或改用 1.19.2 及以前的版本"
                    : "需要先安装 CustomSkinLoader（1.19.3 起改离线皮肤必须有它）");
            if (version.loaderType() != null) {
                installCslButton.setVisible(true);
                installCslButton.setManaged(true);
            }
        }
    }

    // ===== 皮肤库 =====

    private void refreshList() {
        rows.clear();
        skinList.getChildren().clear();
        List<SkinInfo> skins = store.list();
        if (skins.isEmpty()) {
            emptyLabel.setText("皮肤库还是空的，点「导入皮肤…」选一个 PNG（64×64 或 64×32）");
            skinList.getChildren().add(emptyLabel);
        } else {
            for (SkinInfo info : skins) {
                Node row = buildRow(info);
                rows.put(info.name(), row);
                skinList.getChildren().add(row);
            }
        }
        if (selectedSkin != null) {
            SkinInfo fresh = store.read(selectedSkin.name());
            selectedSkin = fresh;
        }
        refreshSelection();
    }

    private Node buildRow(SkinInfo info) {
        boolean active = selectedSkin != null && selectedSkin.name().equals(info.name());

        Label name = new Label(info.name());
        name.getStyleClass().add("skin-row-name");
        if (active) {
            name.getStyleClass().add("skin-row-name-active");
        }

        Label meta = new Label(info.shapeLabel() + " · " + info.sizeLabel());
        meta.getStyleClass().add("skin-row-meta");

        VBox text = new VBox(2, name, meta);
        HBox.setHgrow(text, Priority.ALWAYS);

        Label check = new Label(active ? "✓" : "");
        check.getStyleClass().add("skin-row-check");
        check.setMinWidth(14);

        HBox row = new HBox(8, check, text);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("skin-row");
        if (active) {
            row.getStyleClass().add("skin-row-active");
        }
        Tooltip.install(row, new Tooltip(info.file().toString()));
        row.setOnMouseClicked(e -> selectSkin(info.name()));
        return row;
    }

    private void refreshSelection() {
        boolean has = selectedSkin != null;
        if (has) {
            Image image = new Image(selectedSkin.file().toUri().toString(), false);
            preview.setImage(image.isError() ? null : image);
        } else {
            preview.setImage(null);
        }
        previewName.setText(has ? selectedSkin.name() : "未选择皮肤");
        refreshPreviewMeta();
        deleteButton.setDisable(!has);
        // 旧版 64×32 没有细臂形态（Alex 模型是 1.8 才有的），模型下拉锁成宽臂
        boolean legacy = has && selectedSkin.legacy();
        modelBox.setDisable(!has || legacy);
        if (legacy) {
            modelBox.setValue(modelLabel(SkinApplier.MODEL_WIDE));
        }
        refreshControls();
    }

    private void refreshPreviewMeta() {
        if (selectedSkin == null) {
            previewMeta.setText("导入或点左侧列表里的皮肤");
            return;
        }
        previewMeta.setText(selectedSkin.shapeLabel() + " · " + modelLabelText(modelKey())
                + (selectedSkin.legacy() ? "（旧版皮肤没有细臂形态）" : ""));
    }

    /** 选中皮肤：重建列表（打勾跟着换）+ 刷新预览。 */
    public void selectSkin(String name) {
        SkinInfo info = store.read(name);
        if (info == null) {
            status("皮肤「" + name + "」读不出来（可能被删了或不是合法 PNG）", false);
            refreshList();
            return;
        }
        if (selectedSkin == null || !selectedSkin.name().equals(info.name())) {
            deleteArmed = false;
            deleteButton.setText("删除");
        }
        selectedSkin = info;
        refreshList();
    }

    private void importSkin() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("选择皮肤 PNG（64×64 或 64×32）");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("PNG 图片", "*.png"));
        java.io.File file = chooser.showOpenDialog(stage);
        if (file == null) {
            return;
        }
        SkinResult result = store.importSkin(file.toPath());
        status(result.message(), result.ok());
        if (result.ok() && result.artifact() != null) {
            refreshList();
            selectSkin(SkinStore.sanitizeName(result.artifact().getFileName().toString()));
        } else {
            refreshList();
        }
    }

    /** 删除两步走：第一次只是把按钮变成「确认删除」，避免误删。 */
    private void requestDelete() {
        if (selectedSkin == null) {
            return;
        }
        if (!deleteArmed) {
            deleteArmed = true;
            deleteButton.setText("确认删除");
            status("再点一次「确认删除」就会把「" + selectedSkin.name() + "」从皮肤库移除（只删库文件）", true);
            return;
        }
        String name = selectedSkin.name();
        SkinResult result = store.delete(name);
        if (result.ok()) {
            selectedSkin = null;
            deleteArmed = false;
            deleteButton.setText("删除");
        }
        status(result.message(), result.ok());
        refreshList();
    }

    // ===== 应用 =====

    private void applySkin() {
        if (applying || installing) {
            return;
        }
        LauncherService.InstalledVersion version = versionBox.getValue();
        if (version == null) {
            status("请先选择目标版本", false);
            return;
        }
        SkinInfo skin = selectedSkin;
        if (skin == null) {
            status("请先在皮肤库里选一个皮肤（没有就点「导入皮肤…」）", false);
            return;
        }
        SkinApplier applier = applierFor(version);
        String model = modelKey();
        String username = controller.username();
        applying = true;
        refreshControls();
        status("正在应用皮肤…", true);
        // 写 zip / options.txt / 复制皮肤文件都是磁盘 IO，放后台线程；结果回 FX 线程显示
        Thread worker = new Thread(() -> {
            try {
                SkinResult result = applier.apply(skin.file(), model, username);
                Platform.runLater(() -> {
                    applying = false;
                    status(result.message(), result.ok());
                    // 刚写入后路径提示要跟着变（CSL 检测结果可能变）
                    refreshRoute();
                    refreshControls();
                });
            } catch (Throwable t) {
                String message = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                Platform.runLater(() -> {
                    applying = false;
                    status("应用失败：" + message, false);
                    refreshControls();
                });
            }
        }, "npl-skin-apply");
        worker.setDaemon(true);
        worker.start();
    }

    /** 同步应用（仅预览脚本的 {@link #applyNow()} 用，保持「点完立刻返回提示」的语义）。 */
    private void applySkinSync() {
        LauncherService.InstalledVersion version = versionBox.getValue();
        if (version == null) {
            status("请先选择目标版本", false);
            return;
        }
        if (selectedSkin == null) {
            status("请先在皮肤库里选一个皮肤（没有就点「导入皮肤…」）", false);
            return;
        }
        SkinApplier applier = applierFor(version);
        SkinResult result = applier.apply(selectedSkin.file(), modelKey(), controller.username());
        status(result.message(), result.ok());
        refreshRoute();
        refreshControls();
    }

    // ===== 自动安装 CustomSkinLoader =====

    private void installCustomSkinLoader() {
        if (installing || applying) {
            return;
        }
        LauncherService.InstalledVersion version = versionBox.getValue();
        if (version == null) {
            status("请先选择目标版本", false);
            return;
        }
        if (version.loaderType() == null) {
            status("原版加载不了 mod：请先给该版本装 Fabric / Forge / NeoForge，或改用 1.19.2 及以前版本", false);
            return;
        }
        String mcVersion = mcVersionOf(version);
        Path modsDir = controller.modsDir(version.id());
        installing = true;
        refreshControls();
        status("正在搜索 CustomSkinLoader（" + mcVersion + " · " + version.loaderType().displayName()
                + "）…", true);

        Thread worker = new Thread(() -> {
            try {
                ResourceSearcher searcher = new ResourceSearcher(new Http());
                SearchQuery query = SearchQuery.builder()
                        .query("CustomSkinLoader")
                        .mcVersion(mcVersion)
                        .loaders(Set.of(version.loaderType()))
                        .sources(true, true)
                        .page(0, 20)
                        .build();
                ResourceSearcher.SearchResult found = searcher.search(ResourceType.MOD, query);
                ResourceProject project = pickCustomSkinLoader(found.items());
                if (project == null) {
                    throw new IllegalStateException("CurseForge 和 Modrinth 都没搜到 CustomSkinLoader");
                }
                List<ResourceSearcher.ResourceVersion> versions =
                        searcher.versions(project, mcVersion, Set.of(version.loaderType()));
                if (versions.isEmpty()) {
                    throw new IllegalStateException("CustomSkinLoader 没有适配 " + mcVersion + " · "
                            + version.loaderType().displayName() + " 的文件");
                }
                ResourceSearcher.ResourceVersion chosen = versions.get(0);
                Path saved = searcher.download(chosen, modsDir, (done, total, current) -> {
                    // 单文件下载没有字节级进度，界面保持「正在安装」即可
                });
                Platform.runLater(() -> {
                    installing = false;
                    status("已安装 " + saved.getFileName() + " 到 " + modsDir + "，现在可以应用皮肤了", true);
                    refreshRoute();
                    refreshControls();
                });
            } catch (Throwable t) {
                String message = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                Platform.runLater(() -> {
                    installing = false;
                    status("自动安装失败：" + message, false);
                    refreshControls();
                });
            }
        }, "npl-csl-install");
        worker.setDaemon(true);
        worker.start();
    }

    /** 优先挑名字里带 customskinloader 的项目；同名优先 Modrinth（CSL 官方发布地）。 */
    private static ResourceProject pickCustomSkinLoader(List<ResourceProject> items) {
        if (items == null || items.isEmpty()) {
            return null;
        }
        ResourceProject fallback = null;
        for (ResourceProject item : items) {
            String title = item.title() == null ? "" : item.title().toLowerCase(java.util.Locale.ROOT);
            String slug = item.slug() == null ? "" : item.slug().toLowerCase(java.util.Locale.ROOT);
            boolean match = title.contains("customskinloader") || slug.contains("customskinloader");
            if (!match) {
                continue;
            }
            if ("modrinth".equals(item.source())) {
                return item;
            }
            if (fallback == null) {
                fallback = item;
            }
        }
        return fallback != null ? fallback : items.get(0);
    }

    // ===== 状态 / 开关 =====

    private void refreshControls() {
        boolean hasVersion = versionBox.getValue() != null;
        boolean hasSkin = selectedSkin != null;
        boolean busy = installing || applying;
        applyButton.setDisable(!hasVersion || !hasSkin || busy);
        importButton.setDisable(busy);
        deleteButton.setDisable(!hasSkin || busy);
        installCslButton.setDisable(busy);
        modelBox.setDisable(!hasSkin || busy
                || (selectedSkin != null && selectedSkin.legacy()));
        if (installing) {
            installCslButton.setText("正在安装…");
        } else {
            installCslButton.setText("自动安装 CustomSkinLoader");
        }
    }

    private void status(String message, boolean ok) {
        statusLabel.setText(message == null || message.isBlank() ? " " : message);
        statusLabel.getStyleClass().setAll("dialog-hint");
        statusLabel.getStyleClass().add(ok ? "skin-status-ok" : "dialog-error");
    }

    // ===== 模型：界面文案 ↔ Minecraft / CustomSkinLoader 的 model 值 =====

    private static String modelLabel(String model) {
        return SkinApplier.MODEL_SLIM.equalsIgnoreCase(model) ? MODEL_LABEL_SLIM : MODEL_LABEL_WIDE;
    }

    private static String modelLabelText(String model) {
        return SkinApplier.MODEL_SLIM.equalsIgnoreCase(model) ? "细臂 Alex" : "宽臂 Steve";
    }

    private String modelKey() {
        String value = modelBox.getValue();
        return MODEL_LABEL_SLIM.equals(value) ? SkinApplier.MODEL_SLIM : SkinApplier.MODEL_WIDE;
    }

    // ===== 显示 / 关闭 =====

    public void show() {
        refreshVersions();
        refreshList();
        refreshRoute();
        refreshControls();
        stage.show();
    }

    public void close() {
        stage.close();
    }

    public Stage stage() {
        return stage;
    }

    /** 用户明确要求的那段声明，原样显示在对话框底部。 */
    public static final String DISCLAIMER =
            "离线皮肤通过修改游戏资源包 / 安装 mod 实现。前者仅对 1.19.2 及以前有效；"
                    + "后者需要 CustomSkinLoader。在部分服务器可能被判为修改客户端，请自行判断风险。";

    public String disclaimerText() {
        return DISCLAIMER;
    }

    // ===== 预览脚本用的接线 =====

    public void selectVersionById(String versionId) {
        for (LauncherService.InstalledVersion version : versionBox.getItems()) {
            if (version.id().equals(versionId)) {
                versionBox.setValue(version);
                return;
            }
        }
    }

    public void setModel(String model) {
        modelBox.setValue(modelLabel(model));
    }

    public String modelValue() {
        return modelKey();
    }

    public int rowCount() {
        return rows.size();
    }

    public List<String> rowTexts() {
        List<String> out = new ArrayList<>();
        for (SkinInfo info : store.list()) {
            out.add(info.name() + " | " + info.shapeLabel() + " | " + info.sizeLabel());
        }
        return out;
    }

    /** 预览脚本点「应用」：返回这次显示给用户的提示。 */
    public String applyNow() {
        applySkinSync();
        return statusText();
    }

    public String statusText() {
        return statusLabel.getText() == null ? "" : statusLabel.getText().strip();
    }

    public String routeText() {
        return routeLabel.getText() == null ? "" : routeLabel.getText().strip();
    }

    public boolean routeIsWarning() {
        return routeLabel.getStyleClass().contains("skin-route-warn");
    }

    public boolean isInstallButtonVisible() {
        return installCslButton.isVisible();
    }

    public boolean isApplyDisabled() {
        return applyButton.isDisable();
    }

    /** 供预览脚本等外部代码读皮肤库。 */
    public SkinStore store() {
        return store;
    }

    /** 没安装任何版本时的空状态文案（也用于预览断言）。 */
    public String versionEmptyText() {
        return "还没有已安装的版本，请先在下载中心装一个";
    }
}
