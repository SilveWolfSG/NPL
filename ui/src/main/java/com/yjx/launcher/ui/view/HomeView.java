package com.yjx.launcher.ui.view;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.ui.LaunchController;
import javafx.collections.FXCollections;
import javafx.geometry.Bounds;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Popup;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 启动页：主按钮区（启动游戏 + 当前版本 + 版本选择 / 版本设置）+ 已安装版本折叠列表。
 *
 * <p>数据源只有 {@code installedVersionDetails()}，按 {@code mcVersion} 折叠成组，
 * 组里每一行是「原版」或「Fabric 0.15.11」这样的具体版本。下载入口在右上角，
 * 点进去整页切换到下载中心（不在启动页塞官方清单）。</p>
 */
public final class HomeView extends VBox {

    private final LaunchController controller;
    private final LaunchBar launchBar;

    private final Label hint = new Label("点「版本选择」切换要启动的版本");
    private final Button downloadButton = new Button("下载");
    private final Button launchButton = new Button("启动游戏");
    private final Label selectedName = new Label("未选择版本");
    private final Button pickVersionButton = new Button("版本选择");
    private final Button versionSettingsButton = new Button("版本设置");

    private final VBox groupBox = new VBox(10);
    private final ScrollPane scroll = new ScrollPane(groupBox);
    private final VBox emptyState = new VBox(14);
    private final StackPane body = new StackPane();

    private final Map<String, HBox> rowNodes = new HashMap<>();
    private final Map<String, Button> rowButtons = new HashMap<>();
    private final Set<String> expandedGroups = new LinkedHashSet<>();

    private List<LauncherService.InstalledVersion> installed = List.of();
    private LauncherService.InstalledVersion selected;
    private String pendingSelectId;
    private Runnable onOpenDownload = () -> {
    };
    private Consumer<LauncherService.InstalledVersion> onSelectionChanged = v -> {
    };

    public HomeView(LaunchController controller, LaunchBar launchBar) {
        this.controller = controller;
        this.launchBar = launchBar;
        getStyleClass().add("home-pane");
        setSpacing(16);

        // ===== 顶栏：标题 + 下载入口 =====
        Label title = new Label("已安装版本");
        title.getStyleClass().add("section-title");
        hint.getStyleClass().add("section-hint");
        VBox titles = new VBox(3, title, hint);

        Region headerSpacer = new Region();
        HBox.setHgrow(headerSpacer, Priority.ALWAYS);

        downloadButton.getStyleClass().add("download-entry");
        downloadButton.setTooltip(new Tooltip("打开下载中心（原版游戏 / 模组加载器）"));
        downloadButton.setOnAction(e -> onOpenDownload.run());

        HBox header = new HBox(14, titles, headerSpacer, downloadButton);
        header.setAlignment(Pos.CENTER_LEFT);

        // ===== 启动面板 =====
        launchButton.getStyleClass().add("launch-main-button");
        launchButton.setMinWidth(320);
        launchButton.setPrefWidth(320);
        launchButton.setMinHeight(58);
        launchButton.setOnAction(e -> launchSelected());

        selectedName.getStyleClass().add("selected-version-name");

        pickVersionButton.getStyleClass().add("ghost-button");
        pickVersionButton.setOnAction(e -> openVersionPicker());
        versionSettingsButton.getStyleClass().add("ghost-button");
        versionSettingsButton.setOnAction(e -> openVersionInfo());

        HBox actions = new HBox(10, pickVersionButton, versionSettingsButton);
        actions.setAlignment(Pos.CENTER);

        VBox panel = new VBox(10, launchButton, selectedName, actions);
        panel.getStyleClass().add("launch-card");
        panel.setAlignment(Pos.CENTER);

        // ===== 空状态 =====
        Label emptyText = new Label("还没有安装任何版本，去下载中心装一个吧");
        emptyText.getStyleClass().add("empty-text");
        emptyText.setWrapText(true);
        emptyText.setMaxWidth(420);
        Button goDownload = new Button("去下载中心");
        goDownload.getStyleClass().add("primary-button");
        goDownload.setOnAction(e -> onOpenDownload.run());
        emptyState.getChildren().addAll(emptyText, goDownload);
        emptyState.setAlignment(Pos.CENTER);
        emptyState.getStyleClass().add("empty-state");
        emptyState.setVisible(false);
        emptyState.setManaged(false);

        // ===== 折叠列表 =====
        groupBox.getStyleClass().add("installed-groups");
        scroll.getStyleClass().add("home-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setContent(groupBox);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        body.getChildren().addAll(scroll, emptyState);
        VBox.setVgrow(body, Priority.ALWAYS);

        getChildren().addAll(header, panel, body);

        launchBar.busyProperty().addListener((obs, oldValue, busy) -> {
            refreshButtonStates();
            applyBusyToRows();
        });
        refreshButtonStates();
        updateSelection(null);
    }

    // ===== 外部接线 =====

    public void setOnOpenDownload(Runnable action) {
        this.onOpenDownload = action == null ? () -> {
        } : action;
    }

    /** 版本选择变化时通知外部（底部状态条等处）。 */
    public void setOnSelectionChanged(Consumer<LauncherService.InstalledVersion> action) {
        this.onSelectionChanged = action == null ? v -> {
        } : action;
    }

    public LauncherService.InstalledVersion selectedVersion() {
        return selected;
    }

    public boolean hasSelection() {
        return selected != null;
    }

    /** 切到空状态并清空数据（切换游戏目录时用）。 */
    public void reset() {
        installed = List.of();
        selected = null;
        rowNodes.clear();
        rowButtons.clear();
        expandedGroups.clear();
        groupBox.getChildren().clear();
        hint.setText("正在读取本地已安装版本…");
        showEmptyState(false);
        updateSelection(null);
    }

    /** 后台读取本地已安装版本并重建折叠列表。 */
    public void reload() {
        hint.setText("正在读取本地已安装版本…");
        controller.loadInstalled(this::render, this::showError);
    }

    /** 重新加载并在列表刷新后选中指定版本（安装完成后用）。 */
    public void reloadThenSelect(String versionId) {
        pendingSelectId = versionId;
        reload();
    }

    // ===== 渲染 =====

    private void render(List<LauncherService.InstalledVersion> list) {
        installed = list == null ? List.of() : list;
        String keepId = selected == null ? null : selected.id();
        selected = null;
        rowNodes.clear();
        rowButtons.clear();
        groupBox.getChildren().clear();

        if (installed.isEmpty()) {
            hint.setText("本地没有已安装版本");
            showEmptyState(true);
            updateSelection(null);
            return;
        }
        showEmptyState(false);
        hint.setText("共 " + installed.size() + " 个已安装版本 · 组内可分别启动");

        String wantedId = pendingSelectId != null ? pendingSelectId : keepId;
        pendingSelectId = null;
        if (wantedId != null) {
            for (LauncherService.InstalledVersion v : installed) {
                if (v.id().equals(wantedId)) {
                    selected = v;
                    // 新装的版本要展开它所在的分组，否则用户看不到
                    expandedGroups.add(v.mcVersion());
                    break;
                }
            }
        }
        if (selected == null) {
            selected = installed.get(0);
        }

        // 按 mcVersion 折叠；保持 core 给出的顺序（id 倒序，最近的在前）
        LinkedHashMap<String, List<LauncherService.InstalledVersion>> groups = new LinkedHashMap<>();
        for (LauncherService.InstalledVersion v : installed) {
            groups.computeIfAbsent(v.mcVersion(), k -> new ArrayList<>()).add(v);
        }

        boolean first = true;
        for (Map.Entry<String, List<LauncherService.InstalledVersion>> entry : groups.entrySet()) {
            String mcVersion = entry.getKey();
            List<LauncherService.InstalledVersion> versions = entry.getValue();
            CollapsibleGroup group = new CollapsibleGroup(mcVersion, versions.size() + " 个");
            group.setContentSupplier(() -> buildRows(versions));
            group.setOnToggle(open -> {
                if (open) {
                    expandedGroups.add(mcVersion);
                } else {
                    expandedGroups.remove(mcVersion);
                }
            });
            boolean expand = expandedGroups.contains(mcVersion)
                    || (expandedGroups.isEmpty() && first);
            group.setExpanded(expand);
            groupBox.getChildren().add(group);
            first = false;
        }

        updateSelection(selected);
    }

    private List<Node> buildRows(List<LauncherService.InstalledVersion> versions) {
        List<Node> rows = new ArrayList<>();
        for (LauncherService.InstalledVersion v : versions) {
            HBox row = buildRow(v);
            rowNodes.put(v.id(), row);
            rowButtons.put(v.id(), (Button) row.getChildren().get(row.getChildren().size() - 1));
            rows.add(row);
        }
        return rows;
    }

    private HBox buildRow(LauncherService.InstalledVersion v) {
        HBox row = new HBox(12);
        row.getStyleClass().add("installed-row");
        row.setAlignment(Pos.CENTER_LEFT);

        Label name = new Label(v.isVanilla() ? "原版" : v.loaderType().displayName() + " " + v.loaderVersion());
        name.getStyleClass().add("installed-row-name");

        Label id = new Label(v.id());
        id.getStyleClass().add("installed-row-id");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button start = new Button("启动");
        start.getStyleClass().add("mini-button");
        start.setDisable(launchBar.isBusy());
        start.setOnAction(e -> launch(v));

        row.getChildren().addAll(name, id, spacer, start);
        row.setOnMouseClicked(e -> select(v));
        return row;
    }

    // ===== 选择 / 启动 =====

    private void select(LauncherService.InstalledVersion version) {
        if (version == null) {
            return;
        }
        updateSelection(version);
    }

    private void updateSelection(LauncherService.InstalledVersion version) {
        selected = version;
        selectedName.setText(version == null ? "还没有安装任何版本" : version.displayName());
        applyHighlight();
        refreshButtonStates();
        onSelectionChanged.accept(version);
    }

    private void applyHighlight() {
        String id = selected == null ? null : selected.id();
        for (Map.Entry<String, HBox> entry : rowNodes.entrySet()) {
            boolean active = id != null && id.equals(entry.getKey());
            entry.getValue().getStyleClass().remove("installed-row-selected");
            if (active) {
                entry.getValue().getStyleClass().add("installed-row-selected");
            }
        }
    }

    private void refreshButtonStates() {
        boolean busy = launchBar.isBusy();
        boolean hasVersion = selected != null;
        launchButton.setDisable(busy || !hasVersion);
        pickVersionButton.setDisable(busy || installed.isEmpty());
        versionSettingsButton.setDisable(busy || !hasVersion);
    }

    /** 启动当前选中版本（大按钮、下载中心安装完成或测试脚本都会走这里）。 */
    public void launchSelected() {
        LauncherService.InstalledVersion version = selected;
        if (version == null || launchBar.isBusy()) {
            return;
        }
        launch(version);
    }

    private void launch(LauncherService.InstalledVersion version) {
        if (version == null || launchBar.isBusy()) {
            return;
        }
        select(version);
        launchBar.begin("正在准备启动 " + version.displayName() + " …");
        controller.launch(version.id(), launchBar);
    }

    // ===== 版本选择 / 版本设置 =====

    /** 打开「版本选择」浮层（预览脚本也会调用）。 */
    public void openVersionPicker() {
        if (installed.isEmpty()) {
            return;
        }
        VBox card = new VBox(10);
        card.getStyleClass().add("popup-card");

        Label title = new Label("选择要启动的版本");
        title.getStyleClass().add("popup-title");

        Popup[] popupHolder = new Popup[1];
        ListView<LauncherService.InstalledVersion> list =
                new ListView<>(FXCollections.observableArrayList(installed));
        list.getStyleClass().add("popup-list");
        list.setPrefSize(340, Math.min(300, 52 * Math.min(installed.size(), 6) + 10));
        list.setCellFactory(view -> new ListCell<>() {
            @Override
            protected void updateItem(LauncherService.InstalledVersion item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setGraphic(null);
                    setText(null);
                    return;
                }
                setText(null);
                Label name = new Label(item.displayName());
                name.getStyleClass().add("popup-item-name");
                Label id = new Label(item.id());
                id.getStyleClass().add("popup-item-id");
                setGraphic(new VBox(2, name, id));
            }
        });
        list.getSelectionModel().select(selected);
        list.setOnMouseClicked(e -> {
            LauncherService.InstalledVersion picked = list.getSelectionModel().getSelectedItem();
            if (picked != null) {
                select(picked);
                hidePopup(popupHolder[0]);
            }
        });

        card.getChildren().addAll(title, list);
        popupHolder[0] = showPopup(card, pickVersionButton, 8);
    }

    /** 打开「版本设置」信息浮层（预览脚本也会调用）。 */
    public void openVersionInfo() {
        LauncherService.InstalledVersion version = selected;
        if (version == null) {
            return;
        }
        VBox card = new VBox(12);
        card.getStyleClass().add("popup-card");

        Label title = new Label("版本信息");
        title.getStyleClass().add("popup-title");

        Label javaValue = new Label("检测中…");
        javaValue.getStyleClass().add("popup-item-id");

        GridPane grid = new GridPane();
        grid.setHgap(18);
        grid.setVgap(8);
        grid.getStyleClass().add("info-grid");
        int row = 0;
        addInfoRow(grid, row++, "版本 ID", version.id());
        addInfoRow(grid, row++, "MC 版本", version.mcVersion());
        addInfoRow(grid, row++, "加载器", version.isVanilla()
                ? "原版"
                : version.loaderType().displayName() + " " + version.loaderVersion());
        addInfoRow(grid, row++, "Java 需求", javaValue);
        addInfoRow(grid, row, "游戏目录", controller.gameDir().toString());

        card.getChildren().addAll(title, grid);

        controller.loadRequiredJava(version.id(),
                required -> javaValue.setText(required > 0 ? "Java " + required + " 或更高" : "未声明"),
                error -> javaValue.setText("未知"));

        showPopup(card, versionSettingsButton, 8);
    }

    private static void addInfoRow(GridPane grid, int row, String key, String value) {
        Label keyLabel = new Label(key);
        keyLabel.getStyleClass().add("info-key");
        Label valueLabel = new Label(value);
        valueLabel.getStyleClass().add("info-value");
        valueLabel.setWrapText(true);
        valueLabel.setMaxWidth(320);
        grid.addRow(row, keyLabel, valueLabel);
    }

    private static void addInfoRow(GridPane grid, int row, String key, Label valueLabel) {
        Label keyLabel = new Label(key);
        keyLabel.getStyleClass().add("info-key");
        valueLabel.getStyleClass().add("info-value");
        grid.addRow(row, keyLabel, valueLabel);
    }

    private Popup showPopup(javafx.scene.Parent content, Node anchor, double gap) {
        Popup popup = new Popup();
        popup.setAutoHide(true);
        popup.setHideOnEscape(true);
        popup.getContent().add(content);
        if (getScene() != null) {
            content.getStylesheets().setAll(getScene().getStylesheets());
        }
        Bounds bounds = anchor.localToScreen(anchor.getBoundsInLocal());
        if (bounds == null) {
            return popup;
        }
        popup.show(anchor, bounds.getMinX(), bounds.getMaxY() + gap);
        return popup;
    }

    private static void hidePopup(Popup popup) {
        if (popup != null) {
            popup.hide();
        }
    }

    // ===== 状态 =====

    /** 任务开始时禁用所有行内「启动」按钮（不用 bind，避免每次刷新累积监听器）。 */
    private void applyBusyToRows() {
        boolean busy = launchBar.isBusy();
        for (Button button : rowButtons.values()) {
            button.setDisable(busy);
        }
    }
    private void showEmptyState(boolean visible) {
        emptyState.setVisible(visible);
        emptyState.setManaged(visible);
        scroll.setVisible(!visible);
        scroll.setManaged(!visible);
    }

    private void showError(String message) {
        hint.setText("读取本地版本失败：" + message);
        if (groupBox.getChildren().isEmpty()) {
            showEmptyState(true);
        }
    }
}
