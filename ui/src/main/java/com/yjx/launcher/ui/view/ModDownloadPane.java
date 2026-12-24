package com.yjx.launcher.ui.view;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.loader.LoaderType;
import com.yjx.launcher.mod.ResourceCategories;
import com.yjx.launcher.mod.ResourceCategory;
import com.yjx.launcher.mod.ResourceProject;
import com.yjx.launcher.mod.ResourceSearcher;
import com.yjx.launcher.mod.ResourceType;
import com.yjx.launcher.mod.SearchQuery;
import com.yjx.launcher.ui.LaunchController;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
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
import javafx.scene.shape.Rectangle;
import javafx.stage.Window;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 下载中心 ·「Mod」页：PCL 那种五维筛选 + 双源（CurseForge / Modrinth）。
 *
 * <p><b>筛选</b>：名称（关键词）、版本（可编辑下拉，默认取已安装版本的 mcVersion）、
 * 加载器（多选，任意 = 空集合）、类型（{@link ResourceCategories#of(ResourceType)}）、
 * 来源（全部 / CurseForge / Modrinth）。「安装到」是独立一行——筛选版本只决定筛什么，
 * 文件落到哪个版本的 mods 目录由「安装到」决定。</p>
 *
 * <p><b>结果</b>：{@link ListView} + 自定义 cell，每行 图标 / 名称 / 简介 / 分类标签 /
 * 加载器 · 下载量 · 更新时间 · 来源；顶部黄色条显示 {@code SearchReport.warning()}
 * （某个源降级时）。每页 20 条，底部「加载更多」累加 offset。</p>
 *
 * <p><b>线程</b>：搜索/查版本/下载都走 {@link LaunchController} 的 worker；每次搜索
 * 持有 {@code searchSeq}，切页签或新搜索会让旧回调作废。</p>
 */
public final class ModDownloadPane extends BorderPane {

    private static final int PAGE_SIZE = 20;
    private static final String ALL = "全部";
    private static final String SOURCE_CURSEFORGE = "CurseForge";
    private static final String SOURCE_MODRINTH = "Modrinth";
    private static final List<String> COMMON_VERSIONS =
            List.of("1.20.1", "1.21.1", "1.21.4", "1.16.5", "1.12.2");

    private final LaunchController controller;
    private final LaunchBar launchBar;

    // ===== 五维筛选 =====
    private final TextField nameField = new TextField();
    private final ComboBox<String> versionBox = new ComboBox<>();
    private final ComboBox<String> sourceBox = new ComboBox<>();
    private final ComboBox<String> categoryBox = new ComboBox<>();
    private final MenuButton loadersMenu = new MenuButton("任意 Mod 加载器");
    private final CheckMenuItem anyLoaderItem = new CheckMenuItem("任意");
    private final Map<LoaderType, CheckMenuItem> loaderItems = new LinkedHashMap<>();

    // ===== 安装目标 =====
    private final ComboBox<LauncherService.InstalledVersion> installBox = new ComboBox<>();
    private final Label installHint = new Label();

    // ===== 结果 =====
    private final ObservableList<ResourceProject> hits = FXCollections.observableArrayList();
    private final ListView<ResourceProject> resultList = new ListView<>(hits);
    private final Button searchButton = new Button("搜索");
    private final Button resetButton = new Button("重置条件");
    private final Button loadMore = new Button("加载更多");
    private final Label statusLabel = new Label();
    private final Label warningLabel = new Label();
    private final Label emptyLabel = new Label();
    private final StackPane centerStack = new StackPane(resultList, emptyLabel);

    private final AtomicLong searchSeq = new AtomicLong();
    private List<LauncherService.InstalledVersion> installed = List.of();
    private int totalHits;
    private int nextOffset;
    private int startOffset;
    private boolean loading;
    private boolean active;
    private String defaultVersion = ALL;
    private ModDetailDialog detail;

    public ModDownloadPane(LaunchController controller, LaunchBar launchBar) {
        this.controller = controller;
        this.launchBar = launchBar;
        getStyleClass().add("mod-pane");

        setTop(buildTop());
        buildCenter();
        setBottom(buildFooter());

        showEmpty("正在读取已安装版本…");
        resetFilters(false);
    }

    // ===== 构建：筛选条 =====

    private VBox buildTop() {
        Label title = new Label("搜索 Mod");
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

        sourceBox.getStyleClass().add("mod-version-box");
        sourceBox.setPrefWidth(150);
        sourceBox.getItems().setAll(ALL, SOURCE_CURSEFORGE, SOURCE_MODRINTH);
        sourceBox.setValue(ALL);

        categoryBox.getStyleClass().add("mod-version-box");
        categoryBox.setPrefWidth(170);
        categoryBox.getItems().add(ALL);
        for (ResourceCategory category : ResourceCategories.of(ResourceType.MOD)) {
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
        grid.add(filterLabel("来源"), 2, 1);
        grid.add(sourceBox, 3, 1);
        grid.add(filterLabel("加载器"), 0, 2);
        grid.add(loadersMenu, 1, 2);
        grid.add(filterLabel("类型"), 2, 2);
        grid.add(categoryBox, 3, 2);
        GridPane.setHgrow(versionBox, Priority.ALWAYS);
        GridPane.setHgrow(sourceBox, Priority.ALWAYS);
        GridPane.setHgrow(loadersMenu, Priority.ALWAYS);
        GridPane.setHgrow(categoryBox, Priority.ALWAYS);
        versionBox.setMaxWidth(Double.MAX_VALUE);
        sourceBox.setMaxWidth(Double.MAX_VALUE);
        loadersMenu.setMaxWidth(Double.MAX_VALUE);
        categoryBox.setMaxWidth(Double.MAX_VALUE);

        searchButton.getStyleClass().add("primary-button");
        searchButton.setOnAction(e -> search(false));
        resetButton.getStyleClass().add("ghost-button");
        resetButton.setOnAction(e -> resetFilters(true));

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox buttons = new HBox(10, searchButton, resetButton, spacer);
        buttons.setAlignment(Pos.CENTER_LEFT);

        VBox card = new VBox(10, title, grid, buttons);
        card.getStyleClass().add("mod-filter-card");

        installBox.getStyleClass().add("mod-version-box");
        installBox.setPrefWidth(260);
        installBox.setCellFactory(view -> installedCell());
        installBox.setButtonCell(installedCell());
        installBox.valueProperty().addListener((obs, oldValue, value) -> updateInstallHint(value));

        installHint.getStyleClass().add("section-hint");
        installHint.setWrapText(true);

        Label installTitle = new Label("安装到");
        installTitle.getStyleClass().add("section-hint");
        installTitle.setMinWidth(Region.USE_PREF_SIZE);
        HBox installRow = new HBox(10, installTitle, installBox, installHint);
        installRow.setAlignment(Pos.CENTER_LEFT);
        installRow.getStyleClass().add("mod-install-row");

        return new VBox(12, card, installRow);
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

    private static ListCell<LauncherService.InstalledVersion> installedCell() {
        return new ListCell<>() {
            @Override
            protected void updateItem(LauncherService.InstalledVersion item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.displayName());
            }
        };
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
            loadersMenu.setText("任意 Mod 加载器");
        } else {
            loadersMenu.setText(String.join(" + ", selected));
        }
    }

    // ===== 构建：结果列表 / 底部 =====

    private void buildCenter() {
        warningLabel.getStyleClass().add("mod-warning");
        warningLabel.setWrapText(true);
        warningLabel.setMaxWidth(Double.MAX_VALUE);
        warningLabel.setVisible(false);
        warningLabel.setManaged(false);

        resultList.getStyleClass().add("mod-list");
        resultList.setCellFactory(view -> new ModCell());
        // 空结果列表被点击时 JavaFX 的 ListViewBehavior 会越界（size:0 的
        // clearAndSelect），吞掉空列表上的鼠标按下，避免整个启动器崩掉
        resultList.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, e -> {
            if (resultList.getItems().isEmpty()) {
                e.consume();
            }
        });
        resultList.setOnMouseClicked(e -> {
            ResourceProject project = resultList.getSelectionModel().getSelectedItem();
            if (project != null) {
                openDetail(project);
            }
        });
        centerStack.getStyleClass().add("mod-results");

        emptyLabel.getStyleClass().add("mod-empty");
        emptyLabel.setWrapText(true);
        emptyLabel.setMaxWidth(520);
        StackPane.setAlignment(emptyLabel, Pos.CENTER);

        VBox results = new VBox(8, warningLabel, centerStack);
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
        closeDetail();
    }

    public void reset() {
        active = false;
        searchSeq.incrementAndGet();
        closeDetail();
        installed = List.of();
        installBox.getItems().clear();
        installBox.setValue(null);
        installBox.setDisable(true);
        hits.clear();
        totalHits = 0;
        nextOffset = 0;
        loading = false;
        loadMore.setVisible(false);
        loadMore.setManaged(false);
        searchButton.setDisable(false);
        loadMore.setDisable(false);
        statusLabel.setText("");
        setWarning(null);
        showEmpty("正在读取已安装版本…");
        resetFilters(false);
    }

    // ===== 已安装版本 → 筛选项 / 安装目标 =====

    private void renderInstalled(List<LauncherService.InstalledVersion> list) {
        installed = list == null ? List.of() : list;

        List<LauncherService.InstalledVersion> sorted = new ArrayList<>(installed);
        sorted.sort((a, b) -> Boolean.compare(a.loaderType() == null, b.loaderType() == null));

        installBox.getItems().setAll(sorted);
        if (sorted.isEmpty()) {
            installBox.setValue(null);
            installBox.setDisable(true);
            installHint.setText("没有已安装版本；先去「原版游戏」装一个带 Fabric 的版本");
        } else {
            installBox.setDisable(false);
            LauncherService.InstalledVersion keep = installBox.getValue();
            if (keep == null || sorted.stream().noneMatch(v -> v.id().equals(keep.id()))) {
                installBox.setValue(sorted.get(0));
            }
            updateInstallHint(installBox.getValue());
        }

        defaultVersion = sorted.isEmpty() || sorted.get(0).mcVersion() == null
                ? ALL : sorted.get(0).mcVersion();
        rebuildVersionOptions();
        if (!active) {
            showEmpty("准备好条件后点「搜索」");
            return;
        }
        search(false);
    }

    private void rebuildVersionOptions() {
        Set<String> versions = new LinkedHashSet<>();
        versions.add(ALL);
        for (LauncherService.InstalledVersion version : installed) {
            String mc = version.mcVersion();
            // 整合包实例的目录名会被 parseInstalled 当成 mcVersion（如 "Zombie Invade 100 Days"），
            // 那不是真的 MC 版本号，混进筛选项既筛不出结果也没意义。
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

    private void updateInstallHint(LauncherService.InstalledVersion version) {
        if (version == null) {
            installHint.setText("没有已安装版本，无法安装 Mod");
            return;
        }
        installHint.setText("下载目录：" + controller.modsDir(version.id()));
    }

    private void installedFailed(String message) {
        installBox.setDisable(true);
        installLabelError("读取已安装版本失败：" + message);
        showEmpty("读取已安装版本失败：" + message);
    }

    private void installLabelError(String text) {
        installHint.setText(text);
    }

    // ===== 条件读写 =====

    private void resetFilters(boolean searchNow) {
        nameField.clear();
        anyLoaderItem.setSelected(true);
        loaderItems.values().forEach(item -> item.setSelected(false));
        refreshLoaderMenuText();
        categoryBox.setValue(ALL);
        sourceBox.setValue(ALL);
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
        return ResourceCategories.byLabel(ResourceType.MOD, label);
    }

    private SearchQuery buildQuery(int offset) {
        String source = sourceBox.getValue() == null ? ALL : sourceBox.getValue();
        boolean curseForge = !SOURCE_MODRINTH.equals(source);
        boolean modrinth = !SOURCE_CURSEFORGE.equals(source);
        return SearchQuery.builder()
                .query(nameField.getText() == null ? "" : nameField.getText().strip())
                .mcVersion(readVersionFilter())
                .loaders(selectedLoaders())
                .category(currentCategory())
                .sources(curseForge, modrinth)
                .page(offset, PAGE_SIZE)
                .build();
    }

    // ===== 搜索 =====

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
            setWarning(null);
            showEmpty("正在搜索…");
        }

        controller.searchResources(ResourceType.MOD, query, report -> {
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
            setWarning(report == null ? null : report.warning());
            updateFooter();
            if (hits.isEmpty()) {
                showEmpty("没有找到匹配的 Mod，换个关键词或放宽筛选条件");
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

    private void setWarning(String text) {
        boolean show = text != null && !text.isBlank();
        warningLabel.setText(show ? text : "");
        warningLabel.setVisible(show);
        warningLabel.setManaged(show);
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

    // ===== 详情 =====

    private void openDetail(ResourceProject project) {
        closeDetail();
        LauncherService.InstalledVersion target = installBox.getValue();
        detail = new ModDetailDialog(window(), controller, launchBar, project,
                readVersionFilter(), selectedLoaders(), target,
                () -> {
                    if (active) {
                        statusLabel.setText("已安装 " + project.title()
                                + (target == null ? "" : " 到 " + target.id() + "/mods"));
                    }
                });
        detail.show();
    }

    private void closeDetail() {
        if (detail != null) {
            detail.close();
            detail = null;
        }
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

    public void setSource(String source) {
        sourceBox.setValue(source == null || source.isBlank() ? ALL : source);
    }

    public void selectInstallVersion(String versionId) {
        for (LauncherService.InstalledVersion version : installBox.getItems()) {
            if (version.id().equals(versionId)) {
                installBox.setValue(version);
                return;
            }
        }
    }

    public ModDetailDialog openHit(int index) {
        if (index < 0 || index >= hits.size()) {
            return null;
        }
        ResourceProject project = hits.get(index);
        resultList.getSelectionModel().select(index);
        openDetail(project);
        return detail;
    }

    public ModDetailDialog detailDialog() {
        return detail;
    }

    /** 列表里第一个非 CurseForge 结果的索引；-1 表示没有。 */
    public int firstModrinthIndex() {
        for (int i = 0; i < hits.size(); i++) {
            if (!hits.get(i).isCurseForge()) {
                return i;
            }
        }
        return -1;
    }

    /** 把结果列表滚到指定行（预览截图想让两源标记同框）。 */
    public void scrollToRow(int index) {
        if (index >= 0 && index < hits.size()) {
            resultList.scrollTo(index);
        }
    }

    /** 当前筛选条状态（预览日志核对用）。 */
    public String filterStateText() {
        return "名称=" + nameField.getText() + ", 版本=" + readVersionFilter()
                + ", 加载器=" + loadersMenu.getText() + ", 类型=" + categoryBox.getValue()
                + ", 来源=" + sourceBox.getValue();
    }

    public int hitCount() {
        return hits.size();
    }

    public int totalHits() {
        return totalHits;
    }

    public int installedCount() {
        return installed.size();
    }

    public String statusText() {
        return statusLabel.getText();
    }

    public String warningText() {
        return warningLabel.isVisible() ? warningLabel.getText() : "";
    }

    public String installHintText() {
        return installHint.getText();
    }

    public String selectedInstallName() {
        return installBox.getValue() == null ? null : installBox.getValue().displayName();
    }

    /** 当前结果里某一源的条数（预览脚本核对"两个源都出现了"）。 */
    public int countBySource(boolean curseForge) {
        int count = 0;
        for (ResourceProject project : hits) {
            if (project.isCurseForge() == curseForge) {
                count++;
            }
        }
        return count;
    }

    /** 当前条件下请求的第一页 offset（预览日志用）。 */
    public int startOffset() {
        return startOffset;
    }

    public Path modsDirPath() {
        LauncherService.InstalledVersion target = installBox.getValue();
        return target == null ? null : controller.modsDir(target.id());
    }

    public List<String> listModFiles() {
        Path dir = modsDirPath();
        List<String> out = new ArrayList<>();
        if (dir == null || !Files.isDirectory(dir)) {
            return out;
        }
        try (var stream = Files.list(dir)) {
            stream.sorted().forEach(path -> out.add(path.getFileName() + " (" + size(path) + " bytes)"));
        } catch (Exception ignored) {
            // 列目录失败就当空
        }
        return out;
    }

    /** 预览截图用：把版本/加载器/类型三个下拉都展开。 */
    public void showFilterPopups() {
        try {
            versionBox.show();
        } catch (RuntimeException ignored) {
            // 有的弹层在无鼠标时打不开，忽略
        }
        try {
            loadersMenu.show();
        } catch (RuntimeException ignored) {
            // 同上
        }
        try {
            categoryBox.show();
        } catch (RuntimeException ignored) {
            // 同上
        }
    }

    public void hideFilterPopups() {
        try {
            versionBox.hide();
            loadersMenu.hide();
            categoryBox.hide();
        } catch (RuntimeException ignored) {
            // 关闭失败不影响
        }
    }

    private static long size(Path path) {
        try {
            return Files.size(path);
        } catch (Exception e) {
            return -1;
        }
    }

    private Window window() {
        return getScene() == null ? null : getScene().getWindow();
    }

    // ===== 分类 / 加载器显示 =====

    private static final Map<String, String> CATEGORY_LABELS = buildCategoryLabels();

    private static Map<String, String> buildCategoryLabels() {
        Map<String, String> map = new HashMap<>();
        for (ResourceCategory category : ResourceCategories.of(ResourceType.MOD)) {
            if (category.modrinthSlug() != null) {
                map.put(category.modrinthSlug().toLowerCase(Locale.ROOT), category.label());
            }
        }
        // CurseForge 返回英文分类名，常见项顺手对上中文；对不上就按原样显示
        map.put("optimization", "性能优化");
        map.put("technology", "科技");
        map.put("adventure", "冒险");
        map.put("magic", "魔法");
        map.put("decoration", "装饰");
        map.put("storage", "仓储");
        map.put("utility", "实用");
        map.put("equipment", "装备与工具");
        map.put("worldgen", "世界元素");
        map.put("world gen", "世界元素");
        map.put("mobs", "生物");
        map.put("library", "支持库");
        map.put("api and library", "支持库");
        map.put("server", "服务器");
        map.put("food", "食物与烹饪");
        map.put("game mechanics", "游戏机制");
        map.put("transportation", "运输");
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

    /** 结果列表的一行：图标 / 名称 / 简介 / 分类 / 加载器 · 下载 · 日期 · 来源。 */
    private static final class ModCell extends ListCell<ResourceProject> {

        private final StackPane iconBox = new StackPane();
        private final ImageView iconView = new ImageView();
        private final Region placeholder = new Region();
        private final Label title = new Label();
        private final Label desc = new Label();
        private final Label category = new Label();
        private final Label loaders = new Label();
        private final Label downloads = new Label();
        private final Label date = new Label();
        private final Label source = new Label();
        private final HBox root;
        private String iconUrl;

        ModCell() {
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
            source.getStyleClass().add("mod-meta");

            HBox metaRow = new HBox(10, loaders, downloads, date, source);
            metaRow.setAlignment(Pos.CENTER_LEFT);

            VBox text = new VBox(3, title, desc, category, metaRow);
            text.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(text, Priority.ALWAYS);

            root = new HBox(12, iconBox, text);
            root.setAlignment(Pos.CENTER_LEFT);
            root.getStyleClass().add("mod-cell");

            // 列表窄的时候长简介/长名字要截断，否则会顶出卡片右边
            widthProperty().addListener((obs, oldWidth, newWidth) -> {
                double available = Math.max(140, newWidth.doubleValue() - 96);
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
            source.setText("🌐 " + item.sourceLabel());
            source.getStyleClass().removeAll("mod-source-cf", "mod-source-mr");
            source.getStyleClass().add(item.isCurseForge() ? "mod-source-cf" : "mod-source-mr");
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
