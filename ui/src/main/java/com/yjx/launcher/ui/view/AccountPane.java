package com.yjx.launcher.ui.view;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.ui.config.LauncherTheme;
import com.yjx.launcher.ui.LaunchController;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.value.ObservableValue;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Separator;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;

import java.util.List;
import java.util.function.Consumer;

/**
 * 左侧栏：账号信息 + 启动区（启动按钮 / 启动中状态）+ 版本选择 + 只读游戏目录 + 设置入口。
 *
 * <p>右侧整块留给背景图，所有交互都在这一栏：</p>
 * <ul>
 *   <li>启动区是一个 {@link StackPane}：默认是「启动游戏」大按钮（按钮上带当前版本小字），
 *       开始启动后原地换成状态区（图标 / 已启动 / 进度条 / 当前步骤 / 启动进度 / 取消或终止）；</li>
 *   <li>版本选择就地展开已安装版本列表，选中即回调（持久化由外层处理）；</li>
 *   <li>本类实现 {@link LaunchController.LaunchUi}，启动进度只在这里显示，底部状态条只服务下载中心。</li>
 * </ul>
 */
public final class AccountPane extends VBox implements LaunchController.LaunchUi {

    private final Label name = new Label("离线账号");
    private final Label state = new Label("离线模式 · 未登录");
    private final Label gameDir = new Label();
    private final Label hint = new Label("微软登录 / 外置认证将在后续版本接入");

    // ===== 启动区：默认视图 =====
    private final Label launchTitle = new Label("启动游戏");
    private final Label launchVersion = new Label("未选择版本");
    private final Button launchButton = new Button();
    private final Button pickVersionButton = new Button("版本选择");
    private final Button versionSettingsButton = new Button("版本设置");
    private final VBox launchBox = new VBox(10);

    // ===== 启动区：状态视图 =====
    private final Label statusTitle = new Label("正在启动…");
    private final Label statusVersion = new Label();
    private final ProgressBar progress = new ProgressBar(0);
    private final Label stepValue = new Label("准备中…");
    private final Label percentValue = new Label("…");
    private final Button terminateButton = new Button("取消");
    private final VBox statusBox = new VBox(10);

    private final StackPane launchArea = new StackPane(launchBox, statusBox);

    // ===== 版本选择（就地展开） =====
    private final VBox versionList = new VBox(2);
    private final ScrollPane versionScroll = new ScrollPane(versionList);

    private final Button settingsButton = new Button("设置");
    private final Button downloadButton = new Button("下载中心");

    private final BooleanProperty busy = new SimpleBooleanProperty(false);
    private ObservableValue<Boolean> busyAll = busy;
    private boolean running;

    private List<LauncherService.InstalledVersion> installed = List.of();
    private LauncherService.InstalledVersion selected;
    private boolean listOpen;

    private Consumer<String> onVersionChosen = id -> {
    };
    private Runnable onLaunchRequested = () -> {
    };
    private Runnable onTerminate = () -> {
    };
    private Runnable onOpenSettings = () -> {
    };
    private Runnable onOpenDownload = () -> {
    };
    private Runnable onOpenVersionSettings = () -> {
    };

    public AccountPane() {
        getStyleClass().add("account-pane");
        setPrefWidth(360);
        setMinWidth(360);
        setMaxWidth(360);
        setAlignment(Pos.TOP_CENTER);

        // ===== 顶部：正版 / 离线 标签 =====
        Label premium = new Label("正版");
        premium.getStyleClass().addAll("mode-tag", "mode-tag-disabled");
        premium.setTooltip(new Tooltip("微软登录后续版本接入"));
        Label offline = new Label("离线");
        offline.getStyleClass().addAll("mode-tag", "mode-tag-active");
        HBox modeRow = new HBox(8, premium, offline);
        modeRow.setAlignment(Pos.CENTER_LEFT);

        StackPane avatar = new StackPane(new Label("Y"));
        avatar.getStyleClass().add("avatar");
        avatar.setMaxSize(68, 68);
        avatar.setMinSize(68, 68);

        name.getStyleClass().add("account-name");
        state.getStyleClass().add("section-hint");
        state.setWrapText(true);

        buildLaunchBox();
        buildStatusBox();
        launchArea.setAlignment(Pos.CENTER_LEFT);
        launchArea.getStyleClass().add("launch-area");

        Separator divider = new Separator();
        divider.getStyleClass().add("soft-divider");

        // ===== 版本列表（点「版本选择」就地展开） =====
        versionList.getStyleClass().add("version-option-list");
        versionScroll.getStyleClass().add("version-scroll");
        versionScroll.setFitToWidth(true);
        versionScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        versionScroll.setContent(versionList);
        versionScroll.setVisible(false);
        versionScroll.setManaged(false);

        // ===== 游戏目录 / 设置 =====
        gameDir.getStyleClass().add("game-dir-value");
        gameDir.setMaxWidth(320);
        gameDir.setTextOverrun(javafx.scene.control.OverrunStyle.CENTER_ELLIPSIS);

        settingsButton.getStyleClass().add("settings-entry");
        settingsButton.setMaxWidth(Double.MAX_VALUE);
        settingsButton.setOnAction(e -> onOpenSettings.run());

        downloadButton.getStyleClass().add("settings-entry");
        downloadButton.setMaxWidth(Double.MAX_VALUE);
        downloadButton.setOnAction(e -> onOpenDownload.run());

        HBox bottomRow = new HBox(8, settingsButton, downloadButton);
        HBox.setHgrow(settingsButton, Priority.ALWAYS);
        HBox.setHgrow(downloadButton, Priority.ALWAYS);

        hint.getStyleClass().add("footnote");
        hint.setWrapText(true);
        hint.setMaxWidth(320);

        Region spacer = new Region();
        VBox.setVgrow(spacer, Priority.ALWAYS);

        getChildren().addAll(
                modeRow,
                avatar, name, state,
                divider,
                launchArea,
                versionScroll,
                gameDir,
                bottomRow,
                spacer,
                hint);

        busy.addListener((obs, oldValue, value) -> refreshControls());
        refreshControls();
    }

    // ===== 构建启动区 =====

    private void buildLaunchBox() {
        launchTitle.getStyleClass().add("launch-main-title");
        launchVersion.getStyleClass().add("launch-main-version");

        launchButton.getStyleClass().add("launch-main-button");
        launchButton.setMaxWidth(Double.MAX_VALUE);
        launchButton.setPrefHeight(76);
        launchButton.setGraphic(new VBox(4, launchTitle, launchVersion));
        launchButton.setOnAction(e -> onLaunchRequested.run());

        pickVersionButton.getStyleClass().add("ghost-button");
        pickVersionButton.setMaxWidth(Double.MAX_VALUE);
        pickVersionButton.setOnAction(e -> toggleVersionList());

        versionSettingsButton.getStyleClass().add("ghost-button");
        versionSettingsButton.setMaxWidth(Double.MAX_VALUE);
        versionSettingsButton.setOnAction(e -> onOpenVersionSettings.run());

        HBox buttonsRow = new HBox(10, pickVersionButton, versionSettingsButton);
        buttonsRow.setAlignment(Pos.CENTER);
        HBox.setHgrow(pickVersionButton, Priority.ALWAYS);
        HBox.setHgrow(versionSettingsButton, Priority.ALWAYS);

        launchBox.getChildren().addAll(launchButton, buttonsRow);
        launchBox.getStyleClass().add("launch-box");
    }

    private void buildStatusBox() {
        Region icon = new Region();
        icon.getStyleClass().add("grass-block");
        icon.setMinSize(42, 42);
        icon.setPrefSize(42, 42);
        icon.setMaxSize(42, 42);

        statusTitle.getStyleClass().add("status-title");
        statusVersion.getStyleClass().add("status-version");

        progress.getStyleClass().add("status-progress");
        progress.setMaxWidth(Double.MAX_VALUE);
        progress.setPrefHeight(8);

        stepValue.getStyleClass().add("status-value");
        stepValue.setMaxWidth(220);
        stepValue.setTextOverrun(javafx.scene.control.OverrunStyle.ELLIPSIS);
        percentValue.getStyleClass().add("status-value");

        HBox stepRow = infoRow("当前步骤", stepValue);
        HBox percentRow = infoRow("启动进度", percentValue);

        terminateButton.getStyleClass().add("terminate-side-button");
        terminateButton.setMaxWidth(Double.MAX_VALUE);
        terminateButton.setOnAction(e -> onTerminate.run());

        statusBox.getChildren().addAll(icon, statusTitle, statusVersion, progress,
                stepRow, percentRow, terminateButton);
        statusBox.setAlignment(Pos.CENTER_LEFT);
        statusBox.getStyleClass().add("launch-status-box");
        statusBox.setVisible(false);
        statusBox.setManaged(false);
    }

    private static HBox infoRow(String key, Label value) {
        Label keyLabel = new Label(key);
        keyLabel.getStyleClass().add("status-key");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox row = new HBox(8, keyLabel, spacer, value);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("status-row");
        return row;
    }

    // ===== 主题 =====

    /** 应用左栏主题色（纯色不透明）；浅色底自动切深色文字，保证任何选色下都看得清。 */
    public void applyTheme(Color color) {
        Color target = color == null ? LauncherTheme.DEFAULT_COLOR : color;
        setStyle("-fx-background-color: " + LauncherTheme.toHex(target) + ";");
        getStyleClass().remove("light-sidebar");
        if (LauncherTheme.prefersDarkText(target)) {
            getStyleClass().add("light-sidebar");
        }
    }

    // ===== 外部接线 =====

    public void setOfflineUser(String username) {
        String user = (username == null || username.isBlank()) ? "Player" : username;
        name.setText(user);
        state.setText("离线模式 · " + user);
    }

    public void setGameDir(String path) {
        gameDir.setText("游戏目录：" + path);
        gameDir.setTooltip(new Tooltip(path));
    }

    public void setHint(String text) {
        hint.setText(text);
    }

    public void setOnVersionChosen(Consumer<String> action) {
        this.onVersionChosen = action == null ? id -> {
        } : action;
    }

    public void setOnLaunchRequested(Runnable action) {
        this.onLaunchRequested = action == null ? () -> {
        } : action;
    }

    public void setOnTerminate(Runnable action) {
        this.onTerminate = action == null ? () -> {
        } : action;
    }

    public void setOnOpenSettings(Runnable action) {
        this.onOpenSettings = action == null ? () -> {
        } : action;
    }

    public void setOnOpenDownload(Runnable action) {
        this.onOpenDownload = action == null ? () -> {
        } : action;
    }

    public void setOnOpenVersionSettings(Runnable action) {
        this.onOpenVersionSettings = action == null ? () -> {
        } : action;
    }

    /** 全局忙碌（自己的启动任务 + 下载中心任务），用于禁用启动/选择入口。 */
    public void bindBusyAll(ObservableValue<Boolean> busyAll) {
        this.busyAll = busyAll == null ? busy : busyAll;
        this.busyAll.addListener((obs, oldValue, value) -> refreshControls());
        refreshControls();
    }

    // ===== 版本数据 =====

    public void setInstalledVersions(List<LauncherService.InstalledVersion> list) {
        installed = list == null ? List.of() : list;
        if (selected != null) {
            LauncherService.InstalledVersion found = null;
            for (LauncherService.InstalledVersion version : installed) {
                if (version.id().equals(selected.id())) {
                    found = version;
                    break;
                }
            }
            selected = found;
        }
        if (installed.isEmpty()) {
            closeVersionList();
        }
        rebuildOptions();
        updateVersionLabel();
        refreshControls();
    }

    public void setSelectedVersion(LauncherService.InstalledVersion version) {
        this.selected = version;
        rebuildOptions();
        updateVersionLabel();
        refreshControls();
    }

    public LauncherService.InstalledVersion selectedVersion() {
        return selected;
    }

    public List<LauncherService.InstalledVersion> installedVersions() {
        return List.copyOf(installed);
    }

    public boolean isVersionListOpen() {
        return listOpen;
    }

    public void openVersionList() {
        if (installed.isEmpty()) {
            return;
        }
        listOpen = true;
        int height = Math.min(installed.size() * 42 + 6, 230);
        versionScroll.setPrefHeight(height);
        versionScroll.setMaxHeight(height);
        versionScroll.setVisible(true);
        versionScroll.setManaged(true);
    }

    public void closeVersionList() {
        listOpen = false;
        versionScroll.setVisible(false);
        versionScroll.setManaged(false);
    }

    public void toggleVersionList() {
        if (listOpen) {
            closeVersionList();
        } else {
            openVersionList();
        }
    }

    public void chooseVersion(String versionId) {
        if (versionId == null) {
            return;
        }
        for (LauncherService.InstalledVersion version : installed) {
            if (version.id().equals(versionId)) {
                onVersionChosen.accept(versionId);
                closeVersionList();
                return;
            }
        }
    }

    // ===== 启动状态 =====

    public ReadOnlyBooleanProperty busyProperty() {
        return busy;
    }

    public boolean isBusy() {
        return busy.get();
    }

    /** 切到「正在启动…」状态区（真正调用 controller.launch 之前由外层触发）。 */
    public void beginLaunch(String versionName) {
        busy.set(true);
        running = false;
        closeVersionList();
        statusVersion.setText(versionName);
        statusTitle.setText("正在启动…");
        progress.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
        stepValue.setText("准备中…");
        percentValue.setText("…");
        terminateButton.setText("取消");
        launchBox.setVisible(false);
        launchBox.setManaged(false);
        statusBox.setVisible(true);
        statusBox.setManaged(true);
    }

    private void endLaunch() {
        busy.set(false);
        running = false;
        statusBox.setVisible(false);
        statusBox.setManaged(false);
        launchBox.setVisible(true);
        launchBox.setManaged(true);
        refreshControls();
    }

    // ===== LaunchController.LaunchUi：均在 JavaFX 线程被调用 =====

    @Override
    public void showIndeterminate(String text) {
        progress.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
        percentValue.setText("…");
        stepValue.setText(text);
        if (!running) {
            statusTitle.setText("正在启动…");
        }
    }

    @Override
    public void showProgress(double fraction, String text) {
        progress.setProgress(fraction);
        percentValue.setText(String.format(java.util.Locale.ROOT, "%.2f %%", fraction * 100));
        stepValue.setText(text);
        if (!running) {
            statusTitle.setText("正在启动…");
        }
    }

    @Override
    public void showRunning(String text) {
        running = true;
        progress.setProgress(0);
        percentValue.setText("—");
        statusTitle.setText("已启动游戏");
        stepValue.setText(text);
        terminateButton.setText("终止游戏");
    }

    @Override
    public void showFinished(String text, boolean success) {
        endLaunch();
        hint.setText(text);
    }

    // ===== 内部渲染 =====

    private void refreshControls() {
        boolean blocked = Boolean.TRUE.equals(busyAll.getValue());
        launchButton.setDisable(blocked || selected == null);
        pickVersionButton.setDisable(blocked || installed.isEmpty());
        versionSettingsButton.setDisable(blocked || selected == null);
    }

    private void rebuildOptions() {
        versionList.getChildren().clear();
        for (LauncherService.InstalledVersion version : installed) {
            versionList.getChildren().add(buildOption(version));
        }
    }

    private Node buildOption(LauncherService.InstalledVersion version) {
        boolean active = selected != null && selected.id().equals(version.id());

        Label text = new Label(version.displayName());
        text.getStyleClass().add("version-option-name");
        text.setMaxWidth(280);
        text.setTextOverrun(javafx.scene.control.OverrunStyle.ELLIPSIS);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Label check = new Label("✓");
        check.getStyleClass().add("version-option-check");
        check.setVisible(active);

        HBox row = new HBox(8, text, spacer, check);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("version-option");
        if (active) {
            row.getStyleClass().add("version-option-selected");
        }
        row.setOnMouseClicked(e -> chooseVersion(version.id()));
        return row;
    }

    private void updateVersionLabel() {
        launchVersion.setText(selected == null ? "未选择版本" : selected.displayName());
        launchVersion.setTooltip(new Tooltip(selected == null ? null : selected.displayName()));
    }
}
