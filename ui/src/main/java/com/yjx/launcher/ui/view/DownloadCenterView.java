package com.yjx.launcher.ui.view;

import com.yjx.launcher.ui.LaunchController;
import javafx.animation.PauseTransition;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.geometry.Pos;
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
 * 下载中心：左侧资源分类（原版游戏 + 社区资源占位），右侧「原版游戏」的两级流程。
 *
 * <p>下载和启动页彻底分开——进下载中心是整页切换，左上角「‹ 返回主界面」回去。
 * 社区资源（Mod / 整合包 / 数据包 / 资源包 / 光影包）本轮只占位，点击给一条
 * 「后续支持」的提示，不切页面。</p>
 */
public final class DownloadCenterView extends BorderPane {

    private static final String[] PLACEHOLDER_CATEGORIES = {"Mod", "整合包", "数据包", "资源包", "光影包"};

    private final VanillaDownloadPane vanilla;
    private final Label resourceHint = new Label();
    private final PauseTransition hintTimer = new PauseTransition(Duration.seconds(3));

    private Runnable onBack = () -> {
    };
    private Consumer<String> onInstalled = id -> {
    };
    private boolean dirty = true;

    public DownloadCenterView(LaunchController controller, LaunchBar launchBar) {
        getStyleClass().add("download-center");

        vanilla = new VanillaDownloadPane(controller, launchBar);
        vanilla.setOnInstalled(id -> {
            dirty = true;
            onInstalled.accept(id);
        });

        setTop(buildHeader());
        setLeft(buildNav());
        setCenter(vanilla);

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

    /** 进入下载中心时调用：数据脏了就重新拉清单，否则按需加载。 */
    public void onShown() {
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
    }

    public void markDirty() {
        dirty = true;
    }

    // ===== 顶部 / 左侧 =====

    private HBox buildHeader() {
        Button back = new Button("‹ 返回主界面");
        back.getStyleClass().add("back-button");
        back.setOnAction(e -> onBack.run());

        Label title = new Label("下载中心");
        title.getStyleClass().add("section-title");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox header = new HBox(14, back, title, spacer, resourceHint);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("download-header");
        return header;
    }

    private VBox buildNav() {
        VBox nav = new VBox(6);
        nav.getStyleClass().add("download-nav");

        Label groupTitle = new Label("资源");
        groupTitle.getStyleClass().add("nav-section-title");

        Button vanillaButton = new Button("原版游戏");
        vanillaButton.getStyleClass().addAll("nav-button", "nav-button-active");
        vanillaButton.setMaxWidth(Double.MAX_VALUE);
        vanillaButton.setAlignment(Pos.CENTER_LEFT);

        Label communityTitle = new Label("社区资源");
        communityTitle.getStyleClass().add("nav-section-title");

        nav.getChildren().addAll(groupTitle, vanillaButton, communityTitle);
        for (String name : PLACEHOLDER_CATEGORIES) {
            Button placeholder = new Button(name);
            placeholder.getStyleClass().addAll("nav-button", "nav-button-placeholder");
            placeholder.setMaxWidth(Double.MAX_VALUE);
            placeholder.setAlignment(Pos.CENTER_LEFT);
            placeholder.setOnAction(e -> flashHint("「" + name + "」下载后续支持"));
            nav.getChildren().add(placeholder);
        }

        Label footnote = new Label("本轮先做原版与加载器\n模组/整合包/资源包稍后接入");
        footnote.getStyleClass().add("footnote");
        footnote.setWrapText(true);
        nav.getChildren().add(footnote);
        return nav;
    }

    private void flashHint(String text) {
        resourceHint.setText(text);
        hintTimer.playFromStart();
    }
}
