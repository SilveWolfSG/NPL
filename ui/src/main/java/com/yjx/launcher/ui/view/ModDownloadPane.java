package com.yjx.launcher.ui.view;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.mod.ModrinthClient;
import com.yjx.launcher.ui.LaunchController;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Window;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 下载中心 ·「Mod」页：搜 Modrinth 并安装到「已安装版本」的 mods 目录。
 *
 * <p><b>版本对齐</b>：目标版本下拉框的数据来自 {@code installedVersionDetails()}，
 * 选中后自动取它的 {@code mcVersion} + {@code loaderType} 作为搜索过滤条件，用户不用自己填。
 * 选中原版（没有加载器）时搜索框禁用并提示；一个版本都没装时显示空状态。</p>
 *
 * <p><b>列表</b>：{@link ListView} + 自定义 {@link ModCell}，每页 20 条、底部「加载更多」按 offset 累加。
 * 图标用 {@code new Image(url, true)} 后台解码，加载失败保留占位色块，不影响列表。</p>
 *
 * <p><b>线程</b>：搜索/版本查询/下载都走 {@link LaunchController} 的 worker；
 * 每次搜索持有一个 {@code searchSeq}，切页签/新搜索会让旧回调自动作废。</p>
 */
public final class ModDownloadPane extends BorderPane {

    private static final int PAGE_SIZE = 20;

    private final LaunchController controller;
    private final LaunchBar launchBar;

    // ===== 过滤条件 =====
    private final ComboBox<LauncherService.InstalledVersion> versionBox = new ComboBox<>();
    private final Label loaderHint = new Label("正在读取已安装版本…");
    private final TextField searchField = new TextField();
    private final Button searchButton = new Button("搜索");

    // ===== 结果 =====
    private final ObservableList<ModrinthClient.ModHit> hits = FXCollections.observableArrayList();
    private final ListView<ModrinthClient.ModHit> resultList = new ListView<>(hits);
    private final Button loadMore = new Button("加载更多");
    private final Label statusLabel = new Label();
    private final Label emptyLabel = new Label();
    private final StackPane centerStack = new StackPane(resultList, emptyLabel);
    private final HBox footer;

    private final AtomicLong searchSeq = new AtomicLong();
    private List<LauncherService.InstalledVersion> installed = List.of();
    private LauncherService.InstalledVersion selected;
    private int totalHits;
    private boolean loading;
    private boolean active;
    private ModDetailDialog detail;

    public ModDownloadPane(LaunchController controller, LaunchBar launchBar) {
        this.controller = controller;
        this.launchBar = launchBar;
        getStyleClass().add("mod-pane");

        setTop(buildToolbar());
        buildCenter();
        footer = buildFooter();
        setBottom(footer);

        showEmpty("正在读取已安装版本…");
        versionBox.setDisable(true);
        searchField.setDisable(true);
        searchButton.setDisable(true);
    }

    // ===== 构建 =====

    private VBox buildToolbar() {
        Label versionTitle = new Label("目标版本");
        versionTitle.getStyleClass().add("section-hint");

        versionBox.getStyleClass().add("mod-version-box");
        versionBox.setPrefWidth(320);
        versionBox.setPromptText("选择要把模组装到哪个已安装版本");
        versionBox.setCellFactory(view -> new ListCell<>() {
            @Override
            protected void updateItem(LauncherService.InstalledVersion item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.displayName());
            }
        });
        versionBox.setButtonCell(new ListCell<>() {
            @Override
            protected void updateItem(LauncherService.InstalledVersion item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.displayName());
            }
        });
        versionBox.valueProperty().addListener((obs, oldValue, value) -> onVersionChosen(value));

        HBox versionRow = new HBox(10, versionTitle, versionBox);
        versionRow.setAlignment(Pos.CENTER_LEFT);

        loaderHint.getStyleClass().add("section-hint");
        loaderHint.setWrapText(true);

        searchField.getStyleClass().add("settings-field");
        searchField.setPromptText("搜索模组…（留空看热门）");
        searchField.setOnAction(e -> search(false));
        HBox.setHgrow(searchField, Priority.ALWAYS);

        searchButton.getStyleClass().add("ghost-button");
        searchButton.setOnAction(e -> search(false));

        HBox searchRow = new HBox(10, searchField, searchButton);
        searchRow.setAlignment(Pos.CENTER_LEFT);

        VBox toolbar = new VBox(10, versionRow, loaderHint, searchRow);
        toolbar.getStyleClass().add("mod-toolbar");
        return toolbar;
    }

    private void buildCenter() {
        resultList.getStyleClass().add("mod-list");
        resultList.setCellFactory(view -> new ModCell());
        resultList.setOnMouseClicked(e -> {
            ModrinthClient.ModHit hit = resultList.getSelectionModel().getSelectedItem();
            if (hit != null) {
                openDetail(hit);
            }
        });

        emptyLabel.getStyleClass().add("mod-empty");
        emptyLabel.setWrapText(true);
        emptyLabel.setMaxWidth(420);
        StackPane.setAlignment(emptyLabel, Pos.CENTER);

        centerStack.getStyleClass().add("mod-results");
        setCenter(centerStack);
    }

    private HBox buildFooter() {
        loadMore.getStyleClass().add("ghost-button");
        loadMore.setOnAction(e -> search(true));
        loadMore.setVisible(false);
        loadMore.setManaged(false);

        statusLabel.getStyleClass().add("section-hint");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox box = new HBox(10, statusLabel, spacer, loadMore);
        box.setAlignment(Pos.CENTER_LEFT);
        box.getStyleClass().add("mod-footer");
        return box;
    }

    // ===== 生命周期（由下载中心调用） =====

    /** 切到本页签：重新读已安装版本（模组只能装到已装版本里）。 */
    public void onShown() {
        active = true;
        controller.loadInstalled(this::renderInstalled, this::installedFailed);
    }

    /** 切走本页签：作废在途搜索结果并关掉详情对话框。 */
    public void onHidden() {
        active = false;
        searchSeq.incrementAndGet();
        closeDetail();
    }

    /** 切换游戏目录：清空一切。 */
    public void reset() {
        active = false;
        searchSeq.incrementAndGet();
        closeDetail();
        installed = List.of();
        selected = null;
        versionBox.getItems().clear();
        versionBox.setDisable(true);
        hits.clear();
        totalHits = 0;
        loading = false;
        loadMore.setVisible(false);
        loadMore.setManaged(false);
        statusLabel.setText("");
        loaderHint.setText("正在读取已安装版本…");
        searchField.setDisable(true);
        searchButton.setDisable(true);
        showEmpty("正在读取已安装版本…");
    }

    // ===== 版本下拉 =====

    private void renderInstalled(List<LauncherService.InstalledVersion> list) {
        installed = list == null ? List.of() : list;
        String keepId = selected == null ? null : selected.id();

        List<LauncherService.InstalledVersion> sorted = new ArrayList<>(installed);
        // 有加载器的版本排前面，方便默认选中「能装模组」的那个
        sorted.sort(Comparator.comparing(v -> v.loaderType() == null));

        versionBox.getItems().setAll(sorted);
        versionBox.setDisable(sorted.isEmpty());

        if (sorted.isEmpty()) {
            selected = null;
            loaderHint.setText("先去原版游戏里装一个带 Fabric 的版本");
            searchField.setDisable(true);
            searchButton.setDisable(true);
            showEmpty("先去原版游戏里装一个带 Fabric 的版本");
            return;
        }

        LauncherService.InstalledVersion target = null;
        if (keepId != null) {
            for (LauncherService.InstalledVersion version : sorted) {
                if (version.id().equals(keepId)) {
                    target = version;
                    break;
                }
            }
        }
        if (target == null) {
            target = sorted.get(0);
        }
        versionBox.setValue(target);
        if (target == selected) {
            // 值没变时监听器不会触发，手动同步一次状态
            onVersionChosen(target);
        }
    }

    private void installedFailed(String message) {
        versionBox.setDisable(true);
        loaderHint.setText("读取已安装版本失败：" + message);
        showEmpty("读取已安装版本失败：" + message);
    }

    private void onVersionChosen(LauncherService.InstalledVersion version) {
        selected = version;
        hits.clear();
        totalHits = 0;
        statusLabel.setText("");
        loadMore.setVisible(false);
        loadMore.setManaged(false);

        boolean noVersion = version == null;
        boolean vanilla = !noVersion && version.loaderType() == null;

        if (noVersion) {
            loaderHint.setText("还没有选择版本");
            searchField.setDisable(true);
            searchButton.setDisable(true);
            showEmpty("先去原版游戏里装一个带 Fabric 的版本");
            return;
        }
        if (vanilla) {
            loaderHint.setText("该版本没有模组加载器，无法安装模组");
            searchField.setDisable(true);
            searchButton.setDisable(true);
            showEmpty("该版本是原版，没有模组加载器；装上 Fabric / Forge 之后再来这里");
            return;
        }

        String loaderName = version.loaderType().displayName()
                + (version.loaderVersion() == null || version.loaderVersion().isBlank()
                ? "" : " " + version.loaderVersion());
        loaderHint.setText("加载器自动识别：" + loaderName + " · MC " + version.mcVersion());
        searchField.setDisable(false);
        searchButton.setDisable(false);

        if (active) {
            // 默认空关键词搜一次（Modrinth 返回热门模组）
            search(false);
        } else {
            showEmpty("点「搜索」查看这个版本可用的模组");
        }
    }

    // ===== 搜索 / 分页 =====

    /** 触发搜索：append=false 从头搜，true 追加下一页。 */
    private void search(boolean append) {
        LauncherService.InstalledVersion version = selected;
        if (version == null || version.loaderType() == null) {
            return;
        }
        String query = searchField.getText() == null ? "" : searchField.getText().strip();
        int offset = append ? hits.size() : 0;

        long seq = searchSeq.incrementAndGet();
        loading = true;
        searchField.setDisable(true);
        searchButton.setDisable(true);
        loadMore.setDisable(true);
        statusLabel.setText(append ? "正在加载更多…" : "正在搜索…");
        if (!append) {
            showEmpty(query.isEmpty() ? "正在拉取热门模组…" : "正在搜索「" + query + "」…");
        }

        controller.searchMods(query, version.mcVersion(), version.loaderType(), offset, PAGE_SIZE,
                result -> {
                    if (seq != searchSeq.get()) {
                        return;
                    }
                    loading = false;
                    searchField.setDisable(false);
                    searchButton.setDisable(false);
                    List<ModrinthClient.ModHit> list = result == null ? List.of() : result.hits();
                    if (append) {
                        hits.addAll(list);
                    } else {
                        hits.setAll(list);
                    }
                    totalHits = result == null ? 0 : result.totalHits();
                    updateFooter();
                    if (hits.isEmpty()) {
                        showEmpty("没有找到匹配的模组，换个关键词试试");
                    } else {
                        showList();
                    }
                },
                error -> {
                    if (seq != searchSeq.get()) {
                        return;
                    }
                    loading = false;
                    searchField.setDisable(false);
                    searchButton.setDisable(false);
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
                : "共 " + String.format(Locale.ROOT, "%,d", totalHits) + " 个结果，已显示 " + shown);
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

    // ===== 详情 =====

    private void openDetail(ModrinthClient.ModHit hit) {
        if (selected == null || selected.loaderType() == null) {
            return;
        }
        closeDetail();
        detail = new ModDetailDialog(window(), controller, launchBar, selected, hit, () -> {
            // 下载完成后刷新一次「已安装」判断（下次打开详情可见）
            if (active) {
                statusLabel.setText("已安装 " + hit.title() + " 到 " + selected.id() + "/mods");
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

    // ===== 给预览脚本 / 外部用的入口 =====

    public void selectVersion(String versionId) {
        if (versionId == null) {
            return;
        }
        for (LauncherService.InstalledVersion version : versionBox.getItems()) {
            if (version.id().equals(versionId)) {
                versionBox.setValue(version);
                return;
            }
        }
    }

    /** 设关键词并立即搜（预览脚本 / 测试用）。 */
    public void searchFor(String query) {
        searchField.setText(query == null ? "" : query);
        search(false);
    }

    public int installedCount() {
        return installed.size();
    }

    public int hitCount() {
        return hits.size();
    }

    public String statusText() {
        return statusLabel.getText();
    }

    /** 加载器识别提示（预览脚本断言用）。 */
    public String loaderHintText() {
        return loaderHint.getText();
    }

    /** 搜索框当前是否禁用（原版/无版本时为 true）。 */
    public boolean isSearchDisabled() {
        return searchField.isDisable();
    }

    public String selectedVersionName() {
        return selected == null ? null : selected.displayName();
    }

    public ModDetailDialog openFirstHit() {
        if (hits.isEmpty()) {
            return null;
        }
        ModrinthClient.ModHit hit = hits.get(0);
        resultList.getSelectionModel().select(0);
        openDetail(hit);
        return detail;
    }

    public ModDetailDialog detailDialog() {
        return detail;
    }

    /** 当前目标版本的 mods 目录（预览脚本核对落盘用）。 */
    public Path modsDirPath() {
        return selected == null ? null : controller.modsDir(selected.id());
    }

    /** 当前 mods 目录里的文件（名字 + 字节数），预览脚本核对用。 */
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

    private static long size(Path path) {
        try {
            return Files.size(path);
        } catch (Exception e) {
            return -1;
        }
    }

    private static Window windowOf(javafx.scene.Node node) {
        return node.getScene() == null ? null : node.getScene().getWindow();
    }

    private Window window() {
        return windowOf(this);
    }

    /** 结果列表的一行：图标 + 标题 + 作者/下载量 + 简介 + 箭头。 */
    private static final class ModCell extends ListCell<ModrinthClient.ModHit> {

        private final StackPane iconBox = new StackPane();
        private final ImageView iconView = new ImageView();
        private final Region placeholder = new Region();
        private final Label title = new Label();
        private final Label meta = new Label();
        private final Label desc = new Label();
        private final HBox root;
        private String iconUrl;

        ModCell() {
            placeholder.getStyleClass().add("mod-icon-placeholder");
            iconView.setFitWidth(40);
            iconView.setFitHeight(40);
            iconView.setPreserveRatio(true);
            iconView.setSmooth(true);
            iconView.setVisible(false);
            iconBox.getStyleClass().add("mod-icon");
            iconBox.setMinSize(40, 40);
            iconBox.setPrefSize(40, 40);
            iconBox.setMaxSize(40, 40);
            iconBox.getChildren().addAll(placeholder, iconView);

            title.getStyleClass().add("mod-title");
            meta.getStyleClass().add("mod-meta");
            desc.getStyleClass().add("mod-desc");
            desc.setWrapText(true);
            Label arrow = new Label("▸");
            arrow.getStyleClass().add("mod-arrow");

            VBox text = new VBox(3, title, meta, desc);
            HBox.setHgrow(text, Priority.ALWAYS);
            root = new HBox(12, iconBox, text, arrow);
            root.setAlignment(Pos.CENTER_LEFT);
            root.getStyleClass().add("mod-cell");
            setOnMouseClicked(e -> {
                if (getItem() != null) {
                    getListView().getSelectionModel().select(getItem());
                }
            });
        }

        @Override
        protected void updateItem(ModrinthClient.ModHit item, boolean empty) {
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
            meta.setText(buildMeta(item));
            desc.setText(item.description() == null ? "" : item.description());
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
                image.errorProperty().addListener((obs, oldValue, failed) -> {
                    if (Boolean.TRUE.equals(failed) && url.equals(iconUrl)) {
                        Platform.runLater(() -> {
                            if (url.equals(iconUrl)) {
                                iconView.setImage(null);
                                iconView.setVisible(false);
                            }
                        });
                    }
                });
                if (!image.isError() && image.getProgress() >= 1.0) {
                    iconView.setImage(image);
                    iconView.setVisible(true);
                }
            } catch (RuntimeException e) {
                // 非法 URL 之类：保持占位色块
                iconView.setImage(null);
                iconView.setVisible(false);
            }
        }

        private static String buildMeta(ModrinthClient.ModHit hit) {
            String author = hit.author() == null || hit.author().isBlank() ? "未知作者" : hit.author();
            return author + " · " + String.format(Locale.ROOT, "%,d", hit.downloads()) + " 次下载"
                    + (hit.categories() == null || hit.categories().isEmpty()
                    ? "" : " · " + String.join(", ", hit.categories()));
        }

        private static String placeholderColor(String title) {
            int hash = title == null ? 0 : Math.abs(title.hashCode());
            double hue = hash % 360;
            Color color = Color.hsb(hue, 0.32, 0.42);
            return String.format(Locale.ROOT, "rgba(%d, %d, %d, 0.9)",
                    (int) Math.round(color.getRed() * 255),
                    (int) Math.round(color.getGreen() * 255),
                    (int) Math.round(color.getBlue() * 255));
        }
    }
}
