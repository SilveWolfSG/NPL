package com.yjx.launcher.ui.view;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.loader.LoaderType;
import com.yjx.launcher.mod.ResourceCategories;
import com.yjx.launcher.mod.ResourceCategory;
import com.yjx.launcher.mod.ResourceProject;
import com.yjx.launcher.mod.ResourceType;
import com.yjx.launcher.mod.SearchQuery;
import com.yjx.launcher.ui.LaunchController;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckMenuItem;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 下载中心 ·「整合包」页：Modrinth {@code project_type=modpack} 的搜索 + 一键安装。
 *
 * <p>与 {@link ModDownloadPane} 同一套交互骨架：名称 / 版本 / 加载器 / 分类四维筛选，
 * 分页结果列表（图标 / 名称 / 简介 / 分类 / 加载器 · 下载 · 日期），底部「加载更多」。
 * 少了两样：来源选择（整合包只走 Modrinth，安装链是 .mrpack）和「安装到」
 * （整合包自己决定新建哪个版本目录，见 {@code ModpackInstaller}）。</p>
 *
 * <p>「导入已有整合包」按钮仍然保留：选本机 .mrpack 交给外层
 * （AppShell → {@link LaunchController#installModpack}）安装。</p>
 *
 * <p><b>线程</b>：搜索走 {@link LaunchController#searchResources}（后台 worker，
 * 回 JavaFX 线程回调）；安装走
 * {@link LaunchController#installModpackFromModrinth}（查版本、下载 .mrpack、安装全在
 * 后台 worker，进度走下载抽屉）。每次搜索持有 {@code searchSeq}，新搜索让旧回调作废。</p>
 */
public final class ModpackDownloadPane extends BorderPane {

    private static final int PAGE_SIZE = 20;
    private static final String ALL = "全部";
    private static final List<String> COMMON_VERSIONS =
            List.of("1.21.1", "1.20.1", "1.21.4", "1.16.5", "1.12.2");

    private final LaunchController controller;
    private final LaunchBar launchBar;

    // ===== 筛选 =====
    private final TextField nameField = new TextField();
    private final ComboBox<String> versionBox = new ComboBox<>();
    private final ComboBox<String> categoryBox = new ComboBox<>();
    private final MenuButton loadersMenu = new MenuButton("任意加载器");
    private final CheckMenuItem anyLoaderItem = new CheckMenuItem("任意");
    private final Map<LoaderType, CheckMenuItem> loaderItems = new LinkedHashMap<>();

    // ===== 结果 =====
    private final ObservableList<ResourceProject> hits = FXCollections.observableArrayList();
    private final ListView<ResourceProject> resultList = new ListView<>(hits);
    private final Button searchButton = new Button("搜索");
    private final Button resetButton = new Button("重置条件");
    private final Button importButton = new Button("导入已有整合包");
    private final Button loadMore = new Button("加载更多");
    private final Label statusLabel = new Label();
    private final Label emptyLabel = new Label();
    private final StackPane centerStack = new StackPane(resultList, emptyLabel);

    private final AtomicLong searchSeq = new AtomicLong();
    /** 本页安装过的项目 id（按 ResourceProject.id()，含 mr: 前缀），按钮显示「重新安装」。 */
    private final Set<String> installedPacks = new HashSet<>();

    private Consumer<Path> onImportModpack = path -> {
    };
    private Consumer<String> onInstalled = id -> {
    };

    /** 正在安装的项目 id；同一时间只允许一个安装任务（controller 也只有一个 busy 锁）。 */
    private String installingId;

    private List<LauncherService.InstalledVersion> installed = List.of();
    private int totalHits;
    private int nextOffset;
    private int startOffset;
    private boolean loading;
    private boolean active;
    private String defaultVersion = ALL;

    public ModpackDownloadPane(LaunchController controller, LaunchBar launchBar) {
        this.controller = controller;
        this.launchBar = launchBar;
        getStyleClass().add("mod-pane");

        setTop(buildTop());
        buildCenter();
        setBottom(buildFooter());

        showEmpty("点「搜索」浏览 Modrinth 整合包");
        resetFilters(false);
    }

    // ===== 对外接线 =====

    /** 从文件导入整合包（.mrpack）：外层负责安装。 */
    public void setOnImportModpack(Consumer<Path> action) {
        this.onImportModpack = action == null ? path -> {
        } : action;
    }

    /** 在线安装完成后通知外层（回主界面并刷新已安装列表）。 */
    public void setOnInstalled(Consumer<String> action) {
        this.onInstalled = action == null ? id -> {
        } : action;
    }

    public Button importButton() {
        return importButton;
    }

    // ===== 构建：筛选条 =====

    private VBox buildTop() {
        Label title = new Label("搜索整合包");
        title.getStyleClass().add("section-title");

        nameField.getStyleClass().add("settings-field");
        nameField.setPromptText("名称关键词，留空看热门");
        nameField.setOnAction(e -> search(false));
        HBox.setHgrow(nameField, Priority.ALWAYS);

        versionBox.getStyleClass().add("mod-version-box");
        versionBox.setEditable(true);
        versionBox.setPrefWidth(170);
        versionBox.setPromptText(ALL);
        versionBox.setTooltip(new Tooltip("可自行输入任意 MC 版本，如 1.20.1"));

        categoryBox.getStyleClass().add("mod-version-box");
        categoryBox.setPrefWidth(170);
        categoryBox.getItems().add(ALL);
        for (ResourceCategory category : ResourceCategories.of(ResourceType.MODPACK)) {
            categoryBox.getItems().add(category.label());
        }
        categoryBox.setValue(ALL);

        buildLoaderMenu();

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(6);
        ColumnConstraints labelColumn = new ColumnConstraints();
        labelColumn.setMinWidth(44);
        ColumnConstraints fieldColumn = new ColumnConstraints();
        fieldColumn.setHgrow(Priority.ALWAYS);
        ColumnConstraints labelColumn2 = new ColumnConstraints();
        labelColumn2.setMinWidth(44);
        ColumnConstraints fieldColumn2 = new ColumnConstraints();
        fieldColumn2.setHgrow(Priority.ALWAYS);
        grid.getColumnConstraints().addAll(labelColumn, fieldColumn, labelColumn2, fieldColumn2);

        grid.add(filterLabel("名称"), 0, 0);
        grid.add(nameField, 1, 0, 3, 1);
        grid.add(filterLabel("版本"), 0, 1);
        grid.add(versionBox, 1, 1);
        grid.add(filterLabel("加载器"), 2, 1);
        grid.add(loadersMenu, 3, 1);
        grid.add(filterLabel("分类"), 0, 2);
        grid.add(categoryBox, 1, 2);
        GridPane.setHgrow(versionBox, Priority.ALWAYS);
        GridPane.setHgrow(loadersMenu, Priority.ALWAYS);
        GridPane.setHgrow(categoryBox, Priority.ALWAYS);
        versionBox.setMaxWidth(Double.MAX_VALUE);
        loadersMenu.setMaxWidth(Double.MAX_VALUE);
        categoryBox.setMaxWidth(Double.MAX_VALUE);

        searchButton.getStyleClass().add("primary-button");
        searchButton.setOnAction(e -> search(false));
        resetButton.getStyleClass().add("ghost-button");
        resetButton.setOnAction(e -> resetFilters(true));
        importButton.getStyleClass().add("ghost-button");
        importButton.setTooltip(new Tooltip("选本机的 .mrpack 文件安装（不需要联网搜索）"));
        importButton.setOnAction(e -> pickModpackFile());

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox buttons = new HBox(10, searchButton, resetButton, importButton, spacer);
        buttons.setAlignment(Pos.CENTER_LEFT);

        VBox card = new VBox(10, title, grid, buttons);
        card.getStyleClass().add("mod-filter-card");

        Label hint = new Label("一键安装会自动装好对应原版和加载器、下载包内 Mod、解压配置；"
                + "进度见右侧下载面板。");
        hint.getStyleClass().add("section-hint");
        hint.setWrapText(true);

        return new VBox(12, card, hint);
    }

    private void buildLoaderMenu() {
        loadersMenu.getStyleClass().add("mod-menu-button");
        loadersMenu.setPrefWidth(170);

        anyLoaderItem.setSelected(true);
        anyLoaderItem.setOnAction(e -> {
            anyLoaderItem.setSelected(true);
            loaderItems.values().forEach(item -> item.setSelected(false));
            refreshLoaderMenuText();
        });
        loadersMenu.getItems().add(anyLoaderItem);
        loadersMenu.getItems().add(new SeparatorMenuItem());

        for (LoaderType type : List.of(LoaderType.FORGE, LoaderType.FABRIC, LoaderType.NEOFORGE)) {
            CheckMenuItem item = new CheckMenuItem(type.displayName());
            item.setOnAction(e -> {
                if (item.isSelected()) {
                    anyLoaderItem.setSelected(false);
                }
                if (loaderItems.values().stream().noneMatch(CheckMenuItem::isSelected)) {
                    anyLoaderItem.setSelected(true);
                }
                refreshLoaderMenuText();
            });
            loaderItems.put(type, item);
            loadersMenu.getItems().add(item);
        }

        MenuItem quilt = new MenuItem("Quilt");
        quilt.setDisable(true);
        loadersMenu.getItems().add(quilt);
    }

    private static Label filterLabel(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("mod-filter-label");
        return label;
    }

    private void refreshLoaderMenuText() {
        List<String> selected = new ArrayList<>();
        for (Map.Entry<LoaderType, CheckMenuItem> entry : loaderItems.entrySet()) {
            if (entry.getValue().isSelected()) {
                selected.add(entry.getKey().displayName());
            }
        }
        if (selected.isEmpty()) {
            anyLoaderItem.setSelected(true);
            loadersMenu.setText("任意加载器");
        } else {
            loadersMenu.setText(String.join(" + ", selected));
        }
    }

    // ===== 构建：结果列表 / 底部 =====

    private void buildCenter() {
        resultList.getStyleClass().add("mod-list");
        resultList.setCellFactory(view -> new PackCell());
        // 空结果列表被点击时 JavaFX 的 ListViewBehavior 会越界（size:0 的
        // clearAndSelect），吞掉空列表上的鼠标按下，避免整个启动器崩掉
        resultList.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, e -> {
            if (resultList.getItems().isEmpty()) {
                e.consume();
            }
        });
        centerStack.getStyleClass().add("mod-results");

        emptyLabel.getStyleClass().add("mod-empty");
        emptyLabel.setWrapText(true);
        emptyLabel.setMaxWidth(520);
        StackPane.setAlignment(emptyLabel, Pos.CENTER);

        VBox results = new VBox(8, centerStack);
        VBox.setVgrow(centerStack, Priority.ALWAYS);
        setCenter(results);
    }

    private HBox buildFooter() {
        statusLabel.getStyleClass().add("section-hint");

        loadMore.getStyleClass().add("ghost-button");
        loadMore.setOnAction(e -> search(true));
        loadMore.setVisible(false);
        loadMore.setManaged(false);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox footer = new HBox(10, statusLabel, spacer, loadMore);
        footer.setAlignment(Pos.CENTER_LEFT);
        footer.getStyleClass().add("mod-footer");
        return footer;
    }

    // ===== 生命周期（下载中心调用） =====

    public void onShown() {
        active = true;
        controller.loadInstalled(this::renderInstalled, this::installedFailed);
    }

    public void onHidden() {
        active = false;
        searchSeq.incrementAndGet();
        // 在途搜索的回调会因 seq 不匹配被丢弃：这里把按钮/加载态复位，否则按钮会一直灰着
        loading = false;
        searchButton.setDisable(false);
        loadMore.setDisable(false);
    }

    public void reset() {
        active = false;
        searchSeq.incrementAndGet();
        installed = List.of();
        installedPacks.clear();
        installingId = null;
        hits.clear();
        totalHits = 0;
        nextOffset = 0;
        loading = false;
        loadMore.setVisible(false);
        loadMore.setManaged(false);
        searchButton.setDisable(false);
        loadMore.setDisable(false);
        statusLabel.setText("");
        showEmpty("点「搜索」浏览 Modrinth 整合包");
        resetFilters(false);
    }

    // ===== 已安装版本 → 版本筛选项默认值 =====

    private void renderInstalled(List<LauncherService.InstalledVersion> list) {
        installed = list == null ? List.of() : list;

        List<LauncherService.InstalledVersion> sorted = new ArrayList<>(installed);
        sorted.sort((a, b) -> Boolean.compare(a.loaderType() == null, b.loaderType() == null));

        defaultVersion = sorted.isEmpty() || sorted.get(0).mcVersion() == null
                ? ALL : sorted.get(0).mcVersion();
        rebuildVersionOptions();
        if (!active) {
            return;
        }
        search(false);
    }

    private void rebuildVersionOptions() {
        Set<String> versions = new LinkedHashSet<>();
        versions.add(ALL);
        for (LauncherService.InstalledVersion version : installed) {
            String mc = version.mcVersion();
            // 整合包实例的目录名会被 parseInstalled 当成 mcVersion，那不是真的
            // MC 版本号，混进筛选项既筛不出结果也没意义
            if (mc != null && looksLikeMcVersion(mc)) {
                versions.add(mc.strip());
            }
        }
        versions.addAll(COMMON_VERSIONS);

        String current = readVersionFilter();
        versionBox.getItems().setAll(versions);
        if (current == null) {
            versionBox.setValue(ALL);
        } else {
            versionBox.setValue(current);
        }
        defaultVersion = versionBox.getValue() == null ? ALL : versionBox.getValue();
    }

    /** 像 MC 版本号：1.20.1 / 1.20.1-pre1 / 23w31a / a1.2.6。 */
    private static final java.util.regex.Pattern MC_VERSION_FORMAT =
            java.util.regex.Pattern.compile(
                    "^(\\d+\\.\\d+(\\.\\d+)?(-(pre|rc)\\d+)?|[ab]\\d+\\.\\d+(\\.\\d+)?|\\d+w\\d+[a-z])$",
                    java.util.regex.Pattern.CASE_INSENSITIVE);

    private static boolean looksLikeMcVersion(String value) {
        return value != null && MC_VERSION_FORMAT.matcher(value.strip()).matches();
    }

    private void installedFailed(String message) {
        // 读不到已安装版本只影响版本默认值，搜索本身照样能用
        versionBox.setValue(ALL);
        statusLabel.setText("读取已安装版本失败：" + message);
    }

    // ===== 条件读写 =====

    private void resetFilters(boolean searchNow) {
        nameField.clear();
        anyLoaderItem.setSelected(true);
        loaderItems.values().forEach(item -> item.setSelected(false));
        refreshLoaderMenuText();
        categoryBox.setValue(ALL);
        if (versionBox.getItems().isEmpty()) {
            versionBox.getItems().add(ALL);
        }
        versionBox.setValue(defaultVersion == null ? ALL : defaultVersion);
        if (searchNow && active) {
            search(false);
        }
    }

    /** 版本筛选：可编辑下拉里手输的内容优先；「全部」/空 → null（不筛）。 */
    private String readVersionFilter() {
        String text = versionBox.getEditor() == null ? null : versionBox.getEditor().getText();
        if (text == null || text.isBlank()) {
            text = versionBox.getValue();
        }
        if (text == null || text.isBlank() || ALL.equals(text.strip())) {
            return null;
        }
        return text.strip();
    }

    private Set<LoaderType> selectedLoaders() {
        Set<LoaderType> loaders = new LinkedHashSet<>();
        for (Map.Entry<LoaderType, CheckMenuItem> entry : loaderItems.entrySet()) {
            if (entry.getValue().isSelected()) {
                loaders.add(entry.getKey());
            }
        }
        return loaders;
    }

    private ResourceCategory currentCategory() {
        String label = categoryBox.getValue();
        if (label == null || ALL.equals(label)) {
            return null;
        }
        return ResourceCategories.byLabel(ResourceType.MODPACK, label);
    }

    private SearchQuery buildQuery(int offset) {
        return SearchQuery.builder()
                .query(nameField.getText() == null ? "" : nameField.getText().strip())
                .mcVersion(readVersionFilter())
                .loaders(selectedLoaders())
                .category(currentCategory())
                // 整合包只用 Modrinth：安装链是 .mrpack，CurseForge 的包格式不同
                .sources(false, true)
                .page(offset, PAGE_SIZE)
                .build();
    }

    // ===== 搜索（后台线程，回调回 JavaFX 线程） =====

    public void search(boolean append) {
        // 允许新搜索覆盖在途搜索（searchSeq 自增后旧回调作废）；「加载更多」进行中不重复翻页
        if (append && loading) {
            return;
        }
        int offset = append ? nextOffset : 0;
        startOffset = offset;
        SearchQuery query = buildQuery(offset);
        long seq = searchSeq.incrementAndGet();
        loading = true;
        searchButton.setDisable(true);
        loadMore.setDisable(true);
        statusLabel.setText(append ? "正在加载更多…" : "正在搜索…");
        if (!append) {
            hits.clear();
            showEmpty("正在搜索…");
        }

        controller.searchResources(ResourceType.MODPACK, query, report -> {
            if (seq != searchSeq.get()) {
                return;
            }
            loading = false;
            searchButton.setDisable(false);
            List<ResourceProject> items = report == null || report.result() == null
                    ? List.of() : report.result().items();
            if (append) {
                hits.addAll(items);
            } else {
                hits.setAll(items);
            }
            totalHits = report == null || report.result() == null ? 0 : report.result().totalHits();
            nextOffset = offset + PAGE_SIZE;
            updateFooter();
            if (hits.isEmpty()) {
                showEmpty("没有找到匹配的整合包，换个关键词或放宽筛选条件");
            } else {
                showList();
            }
        }, error -> {
            if (seq != searchSeq.get()) {
                return;
            }
            loading = false;
            searchButton.setDisable(false);
            loadMore.setDisable(false);
            statusLabel.setText("搜索失败：" + error);
            if (hits.isEmpty()) {
                showEmpty("搜索失败：" + error);
            }
        });
    }

    private void updateFooter() {
        int shown = hits.size();
        statusLabel.setText(shown == 0
                ? ""
                : "共 " + String.format(Locale.ROOT, "%,d", totalHits)
                + " 个结果，已显示 " + shown);
        boolean more = shown < totalHits;
        loadMore.setVisible(more);
        loadMore.setManaged(more);
        loadMore.setDisable(loading);
    }

    private void showList() {
        resultList.setVisible(true);
        resultList.setManaged(true);
        emptyLabel.setVisible(false);
        emptyLabel.setManaged(false);
    }

    private void showEmpty(String text) {
        emptyLabel.setText(text == null ? "" : text);
        emptyLabel.setVisible(true);
        emptyLabel.setManaged(true);
        resultList.setVisible(false);
        resultList.setManaged(false);
    }

    // ===== 安装 =====

    /** 选一个 .mrpack 文件回调给外层安装（与在线安装共用同一条安装链）。 */
    private void pickModpackFile() {
        javafx.stage.FileChooser chooser = new javafx.stage.FileChooser();
        chooser.setTitle("选择 Modrinth 整合包（.mrpack）");
        chooser.getExtensionFilters().add(
                new javafx.stage.FileChooser.ExtensionFilter("Modrinth 整合包 (*.mrpack)", "*.mrpack"));
        java.io.File file = chooser.showOpenDialog(getScene() == null ? null : getScene().getWindow());
        if (file != null) {
            onImportModpack.accept(file.toPath());
        }
    }

    /**
     * 一键安装：按当前「版本 + 加载器」筛选查该项目的最新版本，下载 .mrpack 并安装。
     * 全程在 controller 的 worker 线程里跑，这里只切按钮状态。
     */
    private void startInstall(ResourceProject project, Button button) {
        if (project == null) {
            return;
        }
        if (installingId != null) {
            statusLabel.setText("正在安装「" + project.title() + "」，请等它装完");
            return;
        }
        String projectId = modrinthProjectId(project);
        if (projectId.isBlank()) {
            statusLabel.setText("这个整合包缺少 Modrinth 项目 id，无法在线安装");
            return;
        }

        String mcVersion = readVersionFilter();
        Set<LoaderType> loaders = selectedLoaders();
        installingId = project.id();
        if (button != null) {
            button.setText("安装中…");
            button.setDisable(true);
        }
        statusLabel.setText("正在安装整合包「" + project.title() + "」"
                + (mcVersion == null ? "" : "（MC " + mcVersion + "）") + "…");

        boolean started = controller.installModpackFromModrinth(projectId, project.title(),
                mcVersion, loaders, launchBar,
                id -> {
                    installingId = null;
                    installedPacks.add(project.id());
                    resultList.refresh();
                    statusLabel.setText("整合包已安装：" + id);
                    onInstalled.accept(id);
                },
                error -> {
                    installingId = null;
                    resultList.refresh();
                    statusLabel.setText("整合包安装失败：" + error);
                });
        if (!started) {
            installingId = null;
            resultList.refresh();
            statusLabel.setText("上一次任务还没结束，等它完成后再安装");
        }
    }

    /** ResourceProject.id() 形如 {@code mr:<projectId>}；缺 id 时退回 slug。 */
    private static String modrinthProjectId(ResourceProject project) {
        String id = project.id() == null ? "" : project.id().strip();
        if (id.startsWith("mr:")) {
            id = id.substring(3);
        }
        if (id.isBlank() && project.slug() != null) {
            id = project.slug().strip();
        }
        return id;
    }

    // ===== 预览脚本 / 外部入口 =====

    public void setQuery(String query) {
        nameField.setText(query == null ? "" : query);
    }

    public void setVersionFilter(String version) {
        versionBox.setValue(version == null || version.isBlank() ? ALL : version.strip());
    }

    public void setLoaders(LoaderType... loaders) {
        loaderItems.values().forEach(item -> item.setSelected(false));
        anyLoaderItem.setSelected(loaders == null || loaders.length == 0);
        if (loaders != null) {
            for (LoaderType loader : loaders) {
                CheckMenuItem item = loaderItems.get(loader);
                if (item != null) {
                    item.setSelected(true);
                    anyLoaderItem.setSelected(false);
                }
            }
        }
        refreshLoaderMenuText();
    }

    public void setCategoryLabel(String label) {
        categoryBox.setValue(label == null || label.isBlank() ? ALL : label);
    }

    public void selectHit(int index) {
        if (index >= 0 && index < hits.size()) {
            resultList.getSelectionModel().select(index);
            resultList.scrollTo(index);
        }
    }

    /** 对指定行点「安装」（预览脚本用，等价于用户点行里的安装按钮）。 */
    public boolean installHit(int index) {
        if (index < 0 || index >= hits.size()) {
            return false;
        }
        startInstall(hits.get(index), null);
        return true;
    }

    public String filterStateText() {
        return "名称=" + nameField.getText() + ", 版本=" + readVersionFilter()
                + ", 加载器=" + loadersMenu.getText() + ", 分类=" + categoryBox.getValue();
    }

    public int hitCount() {
        return hits.size();
    }

    public int totalHits() {
        return totalHits;
    }

    public String statusText() {
        return statusLabel.getText();
    }

    public int startOffset() {
        return startOffset;
    }

    public boolean isInstalling() {
        return installingId != null;
    }

    // ===== 展示用小工具 =====

    private static final Map<String, String> CATEGORY_LABELS = buildCategoryLabels();

    private static Map<String, String> buildCategoryLabels() {
        Map<String, String> map = new LinkedHashMap<>();
        for (ResourceCategory category : ResourceCategories.of(ResourceType.MODPACK)) {
            if (category.modrinthSlug() != null) {
                map.put(category.modrinthSlug().toLowerCase(Locale.ROOT), category.label());
            }
        }
        return Map.copyOf(map);
    }

    private static String categoryLabel(List<String> categories) {
        if (categories == null || categories.isEmpty()) {
            return "未分类";
        }
        for (String raw : categories) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String mapped = CATEGORY_LABELS.get(raw.strip().toLowerCase(Locale.ROOT));
            if (mapped != null) {
                return mapped;
            }
        }
        String first = categories.get(0);
        return first == null || first.isBlank() ? "未分类" : first;
    }

    private static String loaderLabel(List<String> loaders) {
        if (loaders == null || loaders.isEmpty()) {
            return "通用";
        }
        List<String> out = new ArrayList<>();
        for (String raw : loaders) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            out.add(switch (raw.toLowerCase(Locale.ROOT)) {
                case "fabric" -> "Fabric";
                case "forge" -> "Forge";
                case "neoforge" -> "NeoForge";
                case "quilt" -> "Quilt";
                case "liteloader" -> "LiteLoader";
                case "rift" -> "Rift";
                default -> raw;
            });
            if (out.size() >= 3) {
                break;
            }
        }
        return out.isEmpty() ? "通用" : String.join(" / ", out);
    }

    private static String shortDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return "未知时间";
        }
        return raw.length() >= 10 ? raw.substring(0, 10) : raw;
    }

    /** 结果列表的一行：图标 / 名称 / 简介 / 分类 / 加载器 · 下载 · 日期 +「安装」按钮。 */
    private final class PackCell extends ListCell<ResourceProject> {

        private final StackPane iconBox = new StackPane();
        private final ImageView iconView = new ImageView();
        private final Region placeholder = new Region();
        private final Label title = new Label();
        private final Label desc = new Label();
        private final Label category = new Label();
        private final Label loaders = new Label();
        private final Label downloads = new Label();
        private final Label date = new Label();
        private final Button install = new Button("安装");
        private final HBox root;
        private String iconUrl;

        PackCell() {
            placeholder.getStyleClass().add("mod-icon-placeholder");
            iconView.setFitWidth(44);
            iconView.setFitHeight(44);
            iconView.setPreserveRatio(true);
            iconView.setSmooth(true);
            iconView.setVisible(false);
            iconBox.getStyleClass().add("mod-icon");
            iconBox.setMinSize(44, 44);
            iconBox.setPrefSize(44, 44);
            iconBox.setMaxSize(44, 44);
            iconBox.getChildren().addAll(placeholder, iconView);

            title.getStyleClass().add("mod-title");
            title.setTextOverrun(javafx.scene.control.OverrunStyle.ELLIPSIS);
            desc.getStyleClass().add("mod-desc");
            desc.setWrapText(false);
            desc.setTextOverrun(javafx.scene.control.OverrunStyle.ELLIPSIS);
            desc.setMaxWidth(Double.MAX_VALUE);

            category.getStyleClass().addAll("mod-tag");
            loaders.getStyleClass().add("mod-meta");
            downloads.getStyleClass().add("mod-meta");
            date.getStyleClass().add("mod-meta");

            HBox metaRow = new HBox(10, loaders, downloads, date);
            metaRow.setAlignment(Pos.CENTER_LEFT);

            VBox text = new VBox(3, title, desc, category, metaRow);
            text.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(text, Priority.ALWAYS);

            install.getStyleClass().add("ghost-button");
            install.setMinWidth(Region.USE_PREF_SIZE);
            install.setOnAction(e -> {
                e.consume();
                ResourceProject item = getItem();
                if (item != null) {
                    startInstall(item, install);
                }
            });

            root = new HBox(12, iconBox, text, install);
            root.setAlignment(Pos.CENTER_LEFT);
            root.getStyleClass().add("mod-cell");

            // 列表窄的时候长简介/长名字要截断，否则会顶出卡片右边
            widthProperty().addListener((obs, oldWidth, newWidth) -> {
                double available = Math.max(140, newWidth.doubleValue() - 168);
                title.setMaxWidth(available);
                desc.setMaxWidth(available);
            });
            setOnMouseClicked(e -> {
                if (getItem() != null) {
                    getListView().getSelectionModel().select(getItem());
                }
            });
        }

        @Override
        protected void updateItem(ResourceProject item, boolean empty) {
            super.updateItem(item, empty);
            if (empty || item == null) {
                setGraphic(null);
                setText(null);
                iconUrl = null;
                iconView.setImage(null);
                iconView.setVisible(false);
                return;
            }
            title.setText(item.title() == null || item.title().isBlank() ? "(未命名)" : item.title());
            desc.setText(item.description() == null ? "" : item.description());
            category.setText(categoryLabel(item.categories()));
            loaders.setText(loaderLabel(item.loaders()));
            downloads.setText("↓ " + item.downloadsText());
            date.setText("↑ " + shortDate(item.dateModified()));

            boolean installing = installingId != null && installingId.equals(item.id());
            install.setText(installing ? "安装中…" : installedPacks.contains(item.id()) ? "重新安装" : "安装");
            install.setDisable(installing);

            placeholder.setStyle("-fx-background-color: " + placeholderColor(item.title()) + ";");
            setGraphic(root);
            loadIcon(item.iconUrl());
        }

        /** 图标异步加载：后台解码，失败就保留色块占位。 */
        private void loadIcon(String url) {
            if (url == null || url.isBlank()) {
                iconUrl = null;
                iconView.setImage(null);
                iconView.setVisible(false);
                return;
            }
            if (url.equals(iconUrl) && iconView.getImage() != null) {
                return;
            }
            iconUrl = url;
            // 单元格会被复用：换图标前先清掉上一条目的旧图，避免加载期间显示别人的图标
            iconView.setImage(null);
            iconView.setVisible(false);
            try {
                Image image = new Image(url, true);
                image.progressProperty().addListener((obs, oldValue, progress) -> {
                    if (progress != null && progress.doubleValue() >= 1.0 && !image.isError()) {
                        Platform.runLater(() -> {
                            if (url.equals(iconUrl)) {
                                iconView.setImage(image);
                                iconView.setVisible(true);
                            }
                        });
                    }
                });
                if (!image.isError() && image.getProgress() >= 1.0) {
                    iconView.setImage(image);
                    iconView.setVisible(true);
                }
            } catch (RuntimeException e) {
                iconView.setImage(null);
                iconView.setVisible(false);
            }
        }

        private static String placeholderColor(String title) {
            int hash = title == null ? 0 : Math.abs(title.hashCode());
            Color color = Color.hsb(hash % 360, 0.32, 0.42);
            return String.format(Locale.ROOT, "rgba(%d, %d, %d, 0.9)",
                    (int) Math.round(color.getRed() * 255),
                    (int) Math.round(color.getGreen() * 255),
                    (int) Math.round(color.getBlue() * 255));
        }
    }
}
