package com.yjx.launcher.ui.view;

import com.yjx.launcher.loader.LoaderType;
import com.yjx.launcher.mod.ModrinthClient;
import com.yjx.launcher.ui.LaunchController;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.List;

/**
 * 下载中心 ·「Fabric API」行：选了 Fabric 之后自动出现，默认勾选推荐版本。
 *
 * <p>与 {@link LoaderRow} 的区别：它不是加载器，而是 Fabric 生态的常用前置模组。
 * 下载时主流程先装 Fabric，再把 Fabric API 的 jar 放进 {@code versions/<id>/mods/}。</p>
 *
 * <p>交互：自动选中最新兼容版本并显示「版本号 已选」+ ×；点 × 或整行取消安装。</p>
 */
final class FabricApiRow extends VBox {

    private final LaunchController controller;
    private final Label status = new Label("获取中…");
    private final Label clearButton = new Label("×");
    private final HBox header;
    private String mcVersion;
    private boolean selected;
    private String chosenVersion;
    private List<ModrinthClient.ModVersion> versions = List.of();

    FabricApiRow(LaunchController controller) {
        this.controller = controller;
        getStyleClass().add("loader-row");
        setSpacing(0);

        Label name = new Label("Fabric API");
        name.getStyleClass().add("loader-name");
        Label subtitle = new Label("Fabric 常用前置模组，自动安装（点 × 可不装）");
        subtitle.getStyleClass().add("loader-subtitle");
        VBox texts = new VBox(2, name, subtitle);

        status.getStyleClass().addAll("loader-status", "loader-status-loading");
        clearButton.getStyleClass().add("loader-clear");
        clearButton.setVisible(false);
        clearButton.setManaged(false);
        clearButton.setOnMouseClicked(e -> {
            e.consume();
            toggleSelected();
        });

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        header = new HBox(12, texts, spacer, status, clearButton);
        header.getStyleClass().add("loader-header");
        header.setAlignment(Pos.CENTER_LEFT);
        getChildren().add(header);

        header.setOnMouseClicked(e -> toggleSelected());
    }

    /** 选定 MC 版本后查 Fabric API 的兼容版本。 */
    void loadFor(String mcVersion) {
        this.mcVersion = mcVersion;
        versions = List.of();
        selected = false;
        chosenVersion = null;
        clearButton.setVisible(false);
        clearButton.setManaged(false);
        status.getStyleClass().setAll("loader-status", "loader-status-loading");
        status.setText("获取中…");
        controller.loadProjectVersions("fabric-api", mcVersion, LoaderType.FABRIC,
                loaded -> {
                    versions = loaded == null ? List.of() : loaded;
                    if (versions.isEmpty()) {
                        status.getStyleClass().setAll("loader-status", "loader-status-unavailable");
                        status.setText("无");
                    } else {
                        // 自动勾选推荐版本（该 MC 版本的最新兼容版）
                        selected = true;
                        chosenVersion = versions.get(0).versionNumber();
                        status.getStyleClass().setAll("loader-status", "loader-status-chosen");
                        status.setText(chosenVersion + " 已选");
                        clearButton.setVisible(true);
                        clearButton.setManaged(true);
                    }
                },
                error -> {
                    versions = List.of();
                    status.getStyleClass().setAll("loader-status", "loader-status-unavailable");
                    status.setText("无");
                });
    }

    /** 是否要安装 Fabric API。 */
    boolean isSelected() {
        return selected && chosenVersion != null;
    }

    String chosenVersion() {
        return chosenVersion;
    }

    private void toggleSelected() {
        if (versions.isEmpty()) {
            return;
        }
        if (selected) {
            selected = false;
            chosenVersion = null;
            status.getStyleClass().setAll("loader-status", "loader-status-ready");
            status.setText("不安装");
            clearButton.setVisible(false);
            clearButton.setManaged(false);
        } else {
            selected = true;
            chosenVersion = versions.get(0).versionNumber();
            status.getStyleClass().setAll("loader-status", "loader-status-chosen");
            status.setText(chosenVersion + " 已选");
            clearButton.setVisible(true);
            clearButton.setManaged(true);
        }
    }
}
