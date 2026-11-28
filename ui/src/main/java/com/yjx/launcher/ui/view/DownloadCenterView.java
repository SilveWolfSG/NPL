package com.yjx.launcher.ui.view;

import com.yjx.launcher.ui.LaunchController;
import javafx.animation.PauseTransition;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.util.function.Consumer;

/**
 * 下载中心：左侧资源分类（原版游戏 + 社区资源），右侧按页签切换。
 *
 * <p>「原版游戏」是两级流程；「Mod」是真实页签（Modrinth 搜索 + 安装）；
 * 整合包 / 数据包 / 资源包 / 光影包仍是灰置占位，点击只给一条提示。</p>
 *
 * <p>切页签会通知页签组件 {@code onShown()/onHidden()}，用于取消在途搜索、关闭详情对话框。</p>
 */
public final class DownloadCenterView extends BorderPane {

    private static final String[] PLACEHOLDER_CATEGORIES = {"数据包", "资源包", "光影包"};

    private final VanillaDownloadPane vanilla;
    private final ModDownloadPane mod;
    private final LaunchBar launchBar;
    private final Label resourceHint = new Label();
    private final PauseTransition hintTimer = new PauseTransition(Duration.seconds(3));

    private final Button vanillaButton = new Button("原版游戏");
    private final Button modButton = new Button("Mod");

    private Runnable onBack = () -> {
    };
    private Consumer<String> onInstalled = id -> {
    };
    private boolean dirty = true;
    private boolean modActive;
    private boolean modpackActive;
    /** 整合包页（导入 .mrpack）。 */
    private final VBox modpackPage = new VBox();
    private final Button modpackButton = new Button("整合包");
    /** 从文件导入整合包（.mrpack）：外层负责安装。 */
    private java.util.function.Consumer<java.nio.file.Path> onImportModpack = path -> {
    };

    public DownloadCenterView(LaunchController controller, LaunchBar launchBar) {
        getStyleClass().add("download-center");

        this.launchBar = launchBar;
        vanilla = new VanillaDownloadPane(controller, launchBar);
        vanilla.setOnInstalled(id -> {
            dirty = true;
            onInstalled.accept(id);
        });
        mod = new ModDownloadPane(controller, launchBar);

        // 顶部标题/返回由外层 RightDrawer 提供，这里不再重复
        setLeft(buildNav());
        buildModpackPage();
        setCenter(vanilla);
        applyNavState();

        resourceHint.getStyleClass().add("section-hint");
        hintTimer.setOnFinished(e -> resourceHint.setText(""));
    }

    // ===== 对外接线 =====

    public void setOnBack(Runnable action) {
        this.onBack = action == null ? () -> {
        } : action;
    }

    /** 下载/安装完成后通知外层（回主界面并刷新已安装列表）。 */
    public void setOnInstalled(Consumer<String> action) {
        this.onInstalled = action == null ? id -> {
        } : action;
    }

    /** 从文件导入整合包（.mrpack）：外层负责安装。 */
    public void setOnImportModpack(java.util.function.Consumer<java.nio.file.Path> action) {
        this.onImportModpack = action == null ? path -> {
        } : action;
    }

    /** 全局忙碌模型：启动页正在启动游戏时，这里也要禁用安装入口。 */
    public void setBusyModel(javafx.beans.value.ObservableValue<Boolean> busy) {
        vanilla.setBusyModel(busy);
    }

    public ReadOnlyBooleanProperty loadedProperty() {
        return vanilla.loadedProperty();
    }

    public VanillaDownloadPane vanillaPane() {
        return vanilla;
    }

    public ModDownloadPane modPane() {
        return mod;
    }

    public boolean isModActive() {
        return modActive;
    }

    /** 切到「Mod」页签（左侧导航 / 外部调用）。 */
    public void showMod() {
        if (!modActive) {
            modActive = true;
            modpackActive = false;
            vanilla.setVisible(false);
            vanilla.setManaged(false);
            setCenter(mod);
            applyNavState();
            if (!launchBar.isBusy()) {
                launchBar.setStatus("Mod · 按目标版本自动过滤，点结果看可用文件");
            }
            mod.onShown();
        }
        updateCenterVisibility();
    }

    /** 切到「整合包」页签：导入 .mrpack（在线下载后续支持）。 */
    public void showModpack() {
        if (modpackActive) {
            return;
        }
        modpackActive = true;
        if (modActive) {
            modActive = false;
            mod.onHidden();
        }
        vanilla.setVisible(false);
        vanilla.setManaged(false);
        setCenter(modpackPage);
        applyNavState();
        if (!launchBar.isBusy()) {
            launchBar.setStatus("整合包 · 导入 .mrpack 文件安装");
        }
        updateCenterVisibility();
    }

    /** 构建整合包页：说明 + 导入按钮。 */
    private void buildModpackPage() {
        modpackPage.setSpacing(14);
        modpackPage.getStyleClass().add("page-cards");

        Label title = new Label("整合包");
        title.getStyleClass().add("page-title");

        Label hint = new Label("导入 Modrinth 的 .mrpack：自动装好对应原版和加载器、下载包内 Mod、解压配置。");
        hint.getStyleClass().add("section-hint");
        hint.setWrapText(true);

        Button importButton = new Button("导入 .mrpack 文件");
        importButton.getStyleClass().add("ghost-button");
        importButton.setOnAction(e -> pickModpackFile());

        Label onlineHint = new Label("在线浏览整合包（Modrinth / CurseForge）后续支持");
        onlineHint.getStyleClass().add("settings-hint");

        modpackPage.getChildren().addAll(title, hint, importButton, onlineHint);
    }

    /** 切回「原版游戏」页签。 */
    public void showVanilla() {
        if (modActive) {
            modActive = false;
            mod.onHidden();
            setCenter(vanilla);
            applyNavState();
        }
        modpackActive = false;
        vanilla.setVisible(true);
        vanilla.setManaged(true);
        updateCenterVisibility();
    }

    /** 进入下载中心时调用：数据脏了就重新拉清单，否则按需加载。 */
    public void onShown() {
        if (modActive) {
            mod.onShown();
            return;
        }
        if (dirty) {
            dirty = false;
            vanilla.reload();
        } else {
            vanilla.ensureLoaded();
        }
    }

    /** 切换游戏目录后调用：清空并标记需要重新加载。 */
    public void reset() {
        dirty = true;
        vanilla.reset();
        mod.reset();
    }

    public void markDirty() {
        dirty = true;
    }

    // ===== 顶部 / 左侧 =====

    private VBox buildNav() {
        VBox nav = new VBox(6);
        nav.getStyleClass().add("download-nav");

        Label groupTitle = new Label("资源");
        groupTitle.getStyleClass().add("nav-section-title");

        vanillaButton.getStyleClass().addAll("nav-button", "nav-button-active");
        vanillaButton.setMaxWidth(Double.MAX_VALUE);
        vanillaButton.setAlignment(Pos.CENTER_LEFT);
        vanillaButton.setOnAction(e -> showVanilla());

        Label communityTitle = new Label("社区资源");
        communityTitle.getStyleClass().add("nav-section-title");

        modButton.getStyleClass().add("nav-button");
        modButton.setMaxWidth(Double.MAX_VALUE);
        modButton.setAlignment(Pos.CENTER_LEFT);
        modButton.setOnAction(e -> showMod());

        nav.getChildren().addAll(groupTitle, vanillaButton, communityTitle, modButton);

        modpackButton.getStyleClass().add("nav-button");
        modpackButton.setMaxWidth(Double.MAX_VALUE);
        modpackButton.setAlignment(Pos.CENTER_LEFT);
        modpackButton.setOnAction(e -> showModpack());
        nav.getChildren().add(modpackButton);

        for (String name : PLACEHOLDER_CATEGORIES) {
            Button placeholder = new Button(name);
            placeholder.getStyleClass().addAll("nav-button", "nav-button-placeholder");
            placeholder.setMaxWidth(Double.MAX_VALUE);
            placeholder.setAlignment(Pos.CENTER_LEFT);
            placeholder.setOnAction(e -> flashHint("「" + name + "」下载后续支持"));
            nav.getChildren().add(placeholder);
        }

        Label footnote = new Label("原版、模组、整合包已接入\n资源包稍后支持");
        footnote.getStyleClass().add("footnote");
        footnote.setWrapText(true);
        nav.getChildren().add(footnote);
        return nav;
    }

    /** 选一个 .mrpack 文件回调给外层安装。 */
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

    private void applyNavState() {
        setActive(vanillaButton, !modActive && !modpackActive);
        setActive(modButton, modActive);
        setActive(modpackButton, modpackActive);
    }

    private static void setActive(Button button, boolean active) {
        button.getStyleClass().removeAll("nav-button-active", "nav-button-active-soft");
        button.getStyleClass().add(active ? "nav-button-active" : "nav-button-active-soft");
    }

    private void updateCenterVisibility() {
        Node center = modpackActive ? modpackPage : (modActive ? mod : vanilla);
        center.setVisible(true);
        center.setManaged(true);
    }

    private void flashHint(String text) {
        resourceHint.setText(text);
        hintTimer.playFromStart();
    }
}
