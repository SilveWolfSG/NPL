package com.yjx.launcher.ui.view;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.loader.LoaderType;
import com.yjx.launcher.ui.LaunchController;
import javafx.beans.binding.Bindings;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.value.ObservableValue;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 下载中心 ·「原版游戏」：两级流程。
 *
 * <p><b>第一级</b>：最新版本卡片（最新正式版 / 最新快照）+ 按版本类型折叠的版本组
 * （正式版 / 预览版 / 远古版 / 愚人节版，默认只展开正式版那组）。点任意一项进入第二级。</p>
 *
 * <p><b>第二级</b>：选定 MC 版本后的配置页——顶部返回 + 版本号，中间是加载器选择
 * （Forge / NeoForge / Fabric / OptiFine），底部「开始下载」。加载器列表只在选定
 * MC 版本后才去请求，「不选 MC 版本就选加载器」在这套结构里不可能发生。</p>
 */
public final class VanillaDownloadPane extends StackPane {

    /**
     * 是否自动探测 Forge / NeoForge 的加载器版本。
     *
     * <p>core 的 {@code installLoader} 对这两个加载器还会抛「自动安装尚未实现」，探测出来也装不了；
     * 而它们的元数据接口（promotions_slim.json / maven-metadata.xml）在部分网络下要几十秒甚至超时，
     * 会把单线程 worker 占住、拖慢后面的 Fabric 安装。所以当前关闭：第二级只探测 Fabric，
     * Forge / NeoForge 显示「暂不支持自动安装」。core 实现后把这里改成 true 即可恢复探测。</p>
     */
    private static final boolean PROBE_UNSUPPORTED_LOADERS = false;

    /** 版本分组：对应 PCL 的正式版 / 预览版 / 远古版 / 愚人节版。 */
    private enum Category {
        RELEASE("正式版"),
        SNAPSHOT("预览版"),
        OLD("远古版"),
        APRIL("愚人节版");

        private final String label;

        Category(String label) {
            this.label = label;
        }
    }

    private final LaunchController controller;
    private final LaunchBar launchBar;
    private Consumer<String> onInstalled = id -> {
    };

    // ===== 数据 =====
    private List<LauncherService.VersionEntry> entries = List.of();
    private final Set<String> expandedGroups = new LinkedHashSet<>();
    private final BooleanProperty loaded = new SimpleBooleanProperty(false);

    // ===== 第一级 =====
    private final HBox latestCards = new HBox(14);
    private final VBox groupBox = new VBox(10);
    private final VBox level1 = new VBox(16);
    private final ScrollPane versionScroll = new ScrollPane(groupBox);

    // ===== 第二级 =====
    private final Label configVersion = new Label();
    private final VBox loaderRowsBox = new VBox(10);
    private final Button startButton = new Button("开始下载");
    private final Label downloadHint = new Label();
    private final VBox level2 = new VBox(16);
    private final Map<LoaderType, LoaderRow> rows = new LinkedHashMap<>();
    private final BooleanProperty loadersSettled = new SimpleBooleanProperty(true);
    private int probesRemaining;

    private String currentMc;
    private LoaderType pendingType;
    private String pendingVersion;

    // ===== 加载 / 错误层 =====
    private final ProgressIndicator spinner = new ProgressIndicator();
    private final Label statusText = new Label("正在获取官方版本清单…");
    private final Button retryButton = new Button("重试");
    private final VBox statusLayer = new VBox(14);

    /** 全局忙碌模型（启动页启动游戏时也要禁用「开始下载」）。 */
    private ObservableValue<Boolean> busyModel;

    public VanillaDownloadPane(LaunchController controller, LaunchBar launchBar) {
        this.controller = controller;
        this.launchBar = launchBar;
        getStyleClass().add("vanilla-pane");

        buildLevel1();
        buildLevel2();
        buildStatusLayer();

        getChildren().addAll(level1, level2, statusLayer);
        level2.setVisible(false);
        level2.setManaged(false);
        statusLayer.setVisible(false);
        statusLayer.setManaged(false);

        busyModel = launchBar.busyProperty();
        startButton.disableProperty().bind(Bindings.createBooleanBinding(this::isBusy, busyModel));
    }

    // ===== 对外 API =====

    /** 换一个全局忙碌模型：启动页开始启动游戏时，下载按钮也要禁用。 */
    public void setBusyModel(ObservableValue<Boolean> busy) {
        if (busy == null) {
            return;
        }
        this.busyModel = busy;
        startButton.disableProperty().unbind();
        startButton.disableProperty().bind(Bindings.createBooleanBinding(this::isBusy, busy));
    }

    private boolean isBusy() {
        return Boolean.TRUE.equals(busyModel.getValue());
    }

    public void setOnInstalled(Consumer<String> onInstalled) {
        this.onInstalled = onInstalled == null ? id -> {
        } : onInstalled;
    }

    public ReadOnlyBooleanProperty loadedProperty() {
        return loaded;
    }

    /** 所有加载器的「获取中…」是否都已结束（测试脚本用来等网络）。 */
    public ReadOnlyBooleanProperty loadersSettledProperty() {
        return loadersSettled;
    }

    public boolean isLoaded() {
        return loaded.get();
    }

    /** 首次进入下载中心时按需加载官方版本清单。 */
    public void ensureLoaded() {
        if (!loaded.get()) {
            reload();
        }
    }

    /** 重新拉取版本清单（切换游戏目录 / 安装完成后）。 */
    public void reload() {
        loaded.set(false);
        expandedGroups.clear();
        showStatusLayer("正在获取官方版本清单…", false);
        controller.loadVersions(this::applyVersions, this::showLoadError);
    }

    /** 切换游戏目录后清空数据，下次进入重新加载。 */
    public void reset() {
        loaded.set(false);
        entries = List.of();
        expandedGroups.clear();
        groupBox.getChildren().clear();
        latestCards.getChildren().clear();
        showLevel1();
        showStatusLayer("正在获取官方版本清单…", false);
    }

    /** 测试脚本用：直接进入某 MC 版本的配置页。 */
    public void selectVersion(String mcVersion) {
        openConfig(mcVersion);
    }

    public boolean isConfigOpen() {
        return level2.isVisible();
    }

    LoaderRow loaderRow(LoaderType type) {
        return rows.get(type);
    }

    /** 测试脚本用：展开某个加载器的版本列表（Fabric 等）。 */
    public void expandLoader(LoaderType type) {
        LoaderRow row = rows.get(type);
        if (row != null) {
            row.expand();
        }
    }

    /** 测试脚本用：选中某加载器的推荐版本（等价于用户点「推荐」那条）。 */
    public boolean selectRecommendedLoader(LoaderType type) {
        LoaderRow row = rows.get(type);
        return row != null && row.selectRecommended();
    }

    /** 测试脚本用：当前已选中的加载器。 */
    public LoaderType pendingLoader() {
        return pendingType;
    }

    /** 触发底部「开始下载」。 */
    public void startDownload() {
        String mc = currentMc;
        if (mc == null || isBusy()) {
            return;
        }
        if (pendingType == null) {
            launchBar.begin("准备安装原版 " + mc + " …");
            controller.install(mc, launchBar, id -> afterInstalled(id));
            return;
        }
        launchBar.begin("准备安装 " + mc + " + " + pendingType.displayName() + " " + pendingVersion + " …");
        controller.installLoader(pendingType, mc, pendingVersion, launchBar, id -> afterInstalled(id));
    }

    // ===== 第一级构建 =====

    private void buildLevel1() {
        Label latestTitle = new Label("最新版本");
        latestTitle.getStyleClass().add("section-title");

        VBox latestSection = new VBox(10, latestTitle, latestCards);
        latestSection.getStyleClass().add("latest-section");

        groupBox.getStyleClass().add("download-groups");
        versionScroll.getStyleClass().add("download-scroll");
        versionScroll.setFitToWidth(true);
        versionScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        versionScroll.setContent(groupBox);
        VBox.setVgrow(versionScroll, Priority.ALWAYS);

        level1.getChildren().addAll(latestSection, versionScroll);
        level1.getStyleClass().add("download-level");
    }

    // ===== 第二级构建 =====

    private void buildLevel2() {
        Button back = new Button("‹ 返回");
        back.getStyleClass().add("back-inline-button");
        back.setOnAction(e -> showLevel1());

        Region grass = new Region();
        grass.getStyleClass().add("grass-block");
        grass.setMinSize(30, 30);
        grass.setPrefSize(30, 30);

        configVersion.getStyleClass().add("config-version");
        HBox top = new HBox(12, back, grass, configVersion);
        top.setAlignment(Pos.CENTER_LEFT);
        top.getStyleClass().add("config-header");

        Label loaderTitle = new Label("选择模组加载器");
        loaderTitle.getStyleClass().add("section-title");
        Label loaderHint = new Label("不选加载器就是纯原版；选 Fabric 会自动补齐对应原版");
        loaderHint.getStyleClass().add("section-hint");
        VBox loaderTitleBox = new VBox(3, loaderTitle, loaderHint);

        rows.put(LoaderType.FABRIC, new LoaderRow(LoaderType.FABRIC, "轻量，兼容绝大多数现代模组",
                controller, new RowHandler()));
        if (PROBE_UNSUPPORTED_LOADERS) {
            // core 支持 Forge / NeoForge 自动安装后把上面的开关改成 true，这两行会自动探测
            rows.put(LoaderType.FORGE, new LoaderRow(LoaderType.FORGE, "老牌加载器，模组生态最广",
                    controller, new RowHandler()));
            rows.put(LoaderType.NEOFORGE, new LoaderRow(LoaderType.NEOFORGE, "Forge 社区分支，面向新版本",
                    controller, new RowHandler()));
            loaderRowsBox.getChildren().addAll(rows.get(LoaderType.FORGE), rows.get(LoaderType.NEOFORGE),
                    rows.get(LoaderType.FABRIC),
                    buildStaticLoaderRow("OptiFine", "光影 / 画质增强", "无", "loader-status-unavailable"));
        } else {
            loaderRowsBox.getChildren().addAll(
                    buildStaticLoaderRow("Forge", "需要运行官方 installer，后续版本支持",
                            "暂不支持自动安装", "loader-status-unsupported"),
                    buildStaticLoaderRow("NeoForge", "需要运行官方 installer，后续版本支持",
                            "暂不支持自动安装", "loader-status-unsupported"),
                    rows.get(LoaderType.FABRIC),
                    buildStaticLoaderRow("OptiFine", "光影 / 画质增强", "无", "loader-status-unavailable"));
        }

        ScrollPane loaderScroll = new ScrollPane(loaderRowsBox);
        loaderScroll.getStyleClass().add("download-scroll");
        loaderScroll.setFitToWidth(true);
        loaderScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(loaderScroll, Priority.ALWAYS);

        startButton.getStyleClass().add("start-download-button");
        startButton.setPrefWidth(260);
        startButton.setOnAction(e -> startDownload());

        downloadHint.getStyleClass().add("section-hint");
        downloadHint.setWrapText(true);
        downloadHint.setMaxWidth(460);
        downloadHint.setTextAlignment(javafx.scene.text.TextAlignment.CENTER);

        VBox bottom = new VBox(10, startButton, downloadHint);
        bottom.setAlignment(Pos.CENTER);
        bottom.getStyleClass().add("config-bottom");

        level2.getChildren().addAll(top, loaderTitleBox, loaderScroll, bottom);
        level2.getStyleClass().add("download-level");
        level2.getStyleClass().add("config-pane");
    }

    private Node buildStaticLoaderRow(String nameText, String subtitleText, String statusText,
                                      String statusStyleClass) {
        Label name = new Label(nameText);
        name.getStyleClass().add("loader-name");
        Label subtitle = new Label(subtitleText);
        subtitle.getStyleClass().add("loader-subtitle");
        VBox texts = new VBox(2, name, subtitle);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Label status = new Label(statusText);
        status.getStyleClass().addAll("loader-status", statusStyleClass);

        HBox row = new HBox(12, texts, spacer, status);
        row.getStyleClass().addAll("loader-row", "loader-row-static");
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private final class RowHandler implements LoaderRow.Handler {
        @Override
        public void onLoaderChosen(LoaderType type, String loaderVersion) {
            for (Map.Entry<LoaderType, LoaderRow> entry : rows.entrySet()) {
                if (entry.getKey() != type) {
                    entry.getValue().clearChoice();
                }
            }
            pendingType = type;
            pendingVersion = loaderVersion;
            updateDownloadHint();
        }

        @Override
        public void onProbeSettled() {
            probesRemaining--;
            if (probesRemaining <= 0) {
                loadersSettled.set(true);
            }
        }
    }

    private void buildStatusLayer() {
        spinner.setPrefSize(38, 38);
        statusText.getStyleClass().add("download-status-text");
        statusText.setWrapText(true);
        statusText.setMaxWidth(520);
        statusText.setTextAlignment(javafx.scene.text.TextAlignment.CENTER);
        retryButton.getStyleClass().add("ghost-button");
        retryButton.setOnAction(e -> reload());
        retryButton.setVisible(false);
        retryButton.setManaged(false);
        statusLayer.getChildren().addAll(spinner, statusText, retryButton);
        statusLayer.setAlignment(Pos.CENTER);
        statusLayer.getStyleClass().add("download-status");
    }

    // ===== 数据渲染 =====

    private static Category categoryOf(LauncherService.VersionEntry entry) {
        String type = entry.type() == null ? "" : entry.type().toLowerCase(Locale.ROOT);
        String id = entry.id() == null ? "" : entry.id();
        String lower = id.toLowerCase(Locale.ROOT);
        if (lower.contains("april") || id.contains("愚人节")) {
            return Category.APRIL;
        }
        if (type.startsWith("old_alpha") || type.startsWith("old_beta")) {
            return Category.OLD;
        }
        if (type.equals("snapshot")) {
            return Category.SNAPSHOT;
        }
        return Category.RELEASE;
    }

    private static String dateOf(String releaseTime) {
        if (releaseTime == null || releaseTime.length() < 10) {
            return "发布日期未知";
        }
        return releaseTime.substring(0, 10).replace('-', '/');
    }

    private void applyVersions(List<LauncherService.VersionEntry> list) {
        entries = list == null ? List.of() : list;
        loaded.set(true);
        showStatusLayer(null, false);
        renderLatestCards();
        renderGroups();
        showLevel1();
        if (!entries.isEmpty()) {
            retryButton.setVisible(false);
            retryButton.setManaged(false);
        }
    }

    private void renderLatestCards() {
        LauncherService.VersionEntry release = latest(true);
        LauncherService.VersionEntry snapshot = latest(false);
        List<Node> cards = new ArrayList<>();
        cards.add(buildLatestCard(release, "最新正式版", "最新预览版"));
        if (snapshot != null) {
            cards.add(buildLatestCard(snapshot, "最新快照", "最新快照"));
        }
        latestCards.getChildren().setAll(cards);
    }

    private LauncherService.VersionEntry latest(boolean release) {
        for (LauncherService.VersionEntry entry : entries) {
            if (release ? entry.latestRelease() : entry.latestSnapshot()) {
                return entry;
            }
        }
        return null;
    }

    private Node buildLatestCard(LauncherService.VersionEntry entry, String caption, String emptyCaption) {
        Region grass = new Region();
        grass.getStyleClass().add("grass-block");
        grass.setMinSize(36, 36);
        grass.setPrefSize(36, 36);

        Label id = new Label(entry == null ? "暂无数据" : entry.id());
        id.getStyleClass().add("latest-version-id");

        Label subtitle = new Label(entry == null
                ? emptyCaption + "，稍后重试"
                : caption + "，发布于 " + dateOf(entry.releaseTime()));
        subtitle.getStyleClass().add("latest-version-sub");

        VBox texts = new VBox(3, id, subtitle);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Label chevron = new Label("›");
        chevron.getStyleClass().add("latest-chevron");

        HBox card = new HBox(12, grass, texts, spacer, chevron);
        card.setAlignment(Pos.CENTER_LEFT);
        card.getStyleClass().add("latest-card");
        HBox.setHgrow(card, Priority.ALWAYS);

        if (entry == null) {
            card.getStyleClass().add("latest-card-empty");
            id.setDisable(true);
            return card;
        }
        String versionId = entry.id();
        card.setOnMouseClicked(e -> openConfig(versionId));
        return card;
    }

    private void renderGroups() {
        Map<Category, List<LauncherService.VersionEntry>> grouped = new LinkedHashMap<>();
        for (Category category : Category.values()) {
            grouped.put(category, new ArrayList<>());
        }
        for (LauncherService.VersionEntry entry : entries) {
            grouped.get(categoryOf(entry)).add(entry);
        }

        groupBox.getChildren().clear();
        for (Category category : Category.values()) {
            List<LauncherService.VersionEntry> versions = grouped.get(category);
            if (versions == null || versions.isEmpty()) {
                continue;
            }
            CollapsibleGroup group = new CollapsibleGroup(category.label, versions.size() + " 个");
            group.setContentSupplier(() -> buildVersionRows(versions));
            group.setOnToggle(open -> {
                if (open) {
                    expandedGroups.add(category.label);
                } else {
                    expandedGroups.remove(category.label);
                }
            });
            boolean expand = expandedGroups.contains(category.label)
                    || (expandedGroups.isEmpty() && category == Category.RELEASE);
            group.setExpanded(expand);
            groupBox.getChildren().add(group);
        }
    }

    private List<Node> buildVersionRows(List<LauncherService.VersionEntry> versions) {
        List<Node> rowsOut = new ArrayList<>();
        for (LauncherService.VersionEntry entry : versions) {
            rowsOut.add(buildVersionRow(entry));
        }
        return rowsOut;
    }

    private Node buildVersionRow(LauncherService.VersionEntry entry) {
        Label id = new Label(entry.id());
        id.getStyleClass().add("download-row-id");

        Label date = new Label(dateOf(entry.releaseTime()));
        date.getStyleClass().add("download-row-date");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox badges = new HBox(6);
        badges.setAlignment(Pos.CENTER_LEFT);
        if (entry.installed()) {
            Label installed = new Label("已安装");
            installed.getStyleClass().addAll("version-tag", "badge-installed");
            badges.getChildren().add(installed);
        }
        Label arrow = new Label("›");
        arrow.getStyleClass().add("row-chevron");

        HBox row = new HBox(10, id, date, spacer, badges, arrow);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("download-row");
        String versionId = entry.id();
        row.setOnMouseClicked(e -> openConfig(versionId));
        return row;
    }

    // ===== 第二级 =====

    private void openConfig(String mcVersion) {
        if (mcVersion == null || mcVersion.isBlank()) {
            return;
        }
        currentMc = mcVersion;
        pendingType = null;
        pendingVersion = null;
        configVersion.setText(mcVersion);

        // 只自动探测 Fabric：它是当前唯一能真正安装的加载器，BMCLAPI 镜像几乎秒回。
        // Forge / NeoForge 的 installLoader 在 core 里还没实现，探测也没有意义，
        // 而且它们的元数据接口很慢，会把单 worker 线程占住，所以这里直接不请求。
        List<LoaderType> probeTypes = PROBE_UNSUPPORTED_LOADERS
                ? List.of(LoaderType.FABRIC, LoaderType.FORGE, LoaderType.NEOFORGE)
                : List.of(LoaderType.FABRIC);
        probesRemaining = probeTypes.size();
        loadersSettled.set(false);
        for (LoaderType type : probeTypes) {
            LoaderRow row = rows.get(type);
            if (row != null) {
                row.loadFor(mcVersion);
            }
        }
        updateDownloadHint();
        showLevel2();
    }

    private void updateDownloadHint() {
        if (currentMc == null) {
            downloadHint.setText("");
            return;
        }
        if (pendingType == null) {
            downloadHint.setText("未选择加载器 · 将安装纯原版 " + currentMc);
        } else {
            downloadHint.setText("将安装 " + currentMc + " + " + pendingType.displayName() + " " + pendingVersion);
        }
    }

    private void afterInstalled(String installedId) {
        markInstalled(installedId);
        onInstalled.accept(installedId);
    }

    /** 安装完成后更新「已安装」标记（加载器版本 id 归并到它的 MC 版本上）。 */
    private void markInstalled(String installedId) {
        String base = installedId == null ? currentMc : installedId;
        if (base != null) {
            for (LoaderType type : LoaderType.values()) {
                String marker = "-" + type.idPrefix() + "-";
                int idx = base.indexOf(marker);
                if (idx > 0) {
                    base = base.substring(0, idx);
                    break;
                }
            }
        }
        final String target = base;
        boolean changed = false;
        List<LauncherService.VersionEntry> updated = new ArrayList<>(entries);
        for (int i = 0; i < updated.size(); i++) {
            LauncherService.VersionEntry entry = updated.get(i);
            if (entry.id().equals(target) && !entry.installed()) {
                updated.set(i, new LauncherService.VersionEntry(entry.id(), entry.type(), entry.releaseTime(),
                        entry.latestRelease(), entry.latestSnapshot(), true));
                changed = true;
            }
        }
        if (changed) {
            entries = updated;
            renderGroups();
            renderLatestCards();
        }
    }

    // ===== 视图切换 =====

    private void showLevel1() {
        level1.setVisible(true);
        level1.setManaged(true);
        level2.setVisible(false);
        level2.setManaged(false);
        updateDownloadHint();
    }

    private void showLevel2() {
        level1.setVisible(false);
        level1.setManaged(false);
        level2.setVisible(true);
        level2.setManaged(true);
    }

    private void showStatusLayer(String message, boolean error) {
        if (message == null) {
            statusLayer.setVisible(false);
            statusLayer.setManaged(false);
            return;
        }
        statusText.setText(message);
        spinner.setVisible(!error);
        spinner.setManaged(!error);
        retryButton.setVisible(error);
        retryButton.setManaged(error);
        statusLayer.setVisible(true);
        statusLayer.setManaged(true);
    }

    private void showLoadError(String message) {
        showStatusLayer("获取版本列表失败：" + message, true);
    }
}
