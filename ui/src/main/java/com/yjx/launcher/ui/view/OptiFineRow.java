package com.yjx.launcher.ui.view;

import com.yjx.launcher.loader.OptiFineSource;
import com.yjx.launcher.ui.LaunchController;
import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.List;
import java.util.function.Consumer;

/**
 * 下载中心 ·「OptiFine」行：从 BMCLAPI 查该 MC 版本的 OptiFine 列表，
 * 选中后由启动器下载官方安装器并拉起（GUI 安装器，装完版本列表刷新可见）。
 *
 * <p>与 Fabric 不兼容（PCL 同款灰显）；与 Forge / NeoForge 可共存。</p>
 */
final class OptiFineRow extends VBox {

    private final LaunchController controller;
    private final Consumer<OptiFineSource.Entry> onChosen;
    private final Runnable onCleared;

    private final Label status = new Label("获取中…");
    private final Label clearButton = new Label("×");
    private final Label chevron = new Label("›");
    private final VBox body = new VBox();
    private final ListView<OptiFineSource.Entry> list = new ListView<>();
    private final HBox header;
    private final boolean[] populating = new boolean[1];

    private String mcVersion;
    private List<OptiFineSource.Entry> versions = List.of();
    private boolean expanded;
    private boolean incompatible;
    private OptiFineSource.Entry chosen;

    OptiFineRow(LaunchController controller, Consumer<OptiFineSource.Entry> onChosen, Runnable onCleared) {
        this.controller = controller;
        this.onChosen = onChosen;
        this.onCleared = onCleared;
        getStyleClass().add("loader-row");
        setSpacing(0);

        Label name = new Label("OptiFine");
        name.getStyleClass().add("loader-name");
        Label subtitle = new Label("光影 / 画质增强（官方安装器）");
        subtitle.getStyleClass().add("loader-subtitle");
        VBox texts = new VBox(2, name, subtitle);

        status.getStyleClass().addAll("loader-status", "loader-status-loading");
        chevron.getStyleClass().add("loader-chevron");
        chevron.setVisible(false);
        clearButton.getStyleClass().add("loader-clear");
        clearButton.setVisible(false);
        clearButton.setManaged(false);
        clearButton.setOnMouseClicked(e -> {
            e.consume();
            clearChoice();
            if (onCleared != null) {
                onCleared.run();
            }
        });

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        header = new HBox(12, texts, spacer, status, clearButton, chevron);
        header.getStyleClass().add("loader-header");
        header.setAlignment(Pos.CENTER_LEFT);
        header.setOnMouseClicked(e -> toggle());

        list.getStyleClass().add("loader-version-list");
        list.setFixedCellSize(38);
        list.setPrefHeight(180);
        list.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, e -> {
            if (list.getItems().isEmpty()) {
                e.consume();
            }
        });
        list.setCellFactory(view -> new ListCell<>() {
            @Override
            protected void updateItem(OptiFineSource.Entry item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setGraphic(null);
                    setText(null);
                    return;
                }
                setText(null);
                Label id = new Label(item.displayVersion());
                id.getStyleClass().add("loader-version-id");
                HBox badges = new HBox(6);
                badges.setAlignment(Pos.CENTER_LEFT);
                if (item.preview()) {
                    Label beta = new Label("预览版");
                    beta.getStyleClass().addAll("version-tag", "badge-test");
                    badges.getChildren().add(beta);
                }
                HBox row = new HBox(10, id, badges);
                row.setAlignment(Pos.CENTER_LEFT);
                setGraphic(row);
            }
        });
        list.getSelectionModel().selectedItemProperty().addListener((obs, oldValue, item) -> {
            if (populating[0] || item == null) {
                return;
            }
            choose(item);
        });

        body.getChildren().add(list);
        body.setVisible(false);
        body.setManaged(false);
        getChildren().addAll(header, body);
    }

    /** 选定 MC 版本后查 OptiFine 列表。 */
    void loadFor(String mcVersion) {
        this.mcVersion = mcVersion;
        versions = List.of();
        chosen = null;
        incompatible = false;
        setOpacity(1.0);
        header.setDisable(false);
        collapse();
        status.getStyleClass().setAll("loader-status", "loader-status-loading");
        status.setText("获取中…");
        chevron.setVisible(false);
        clearButton.setVisible(false);
        clearButton.setManaged(false);
        controller.loadOptiFineVersions(mcVersion,
                loaded -> {
                    versions = loaded == null ? List.of() : loaded;
                    if (versions.isEmpty()) {
                        markUnavailable();
                    } else {
                        fillVersions();
                        status.getStyleClass().setAll("loader-status", "loader-status-ready");
                        status.setText("可以添加");
                        chevron.setText("›");
                        chevron.setVisible(true);
                    }
                },
                error -> {
                    versions = List.of();
                    markUnavailable();
                });
    }

    OptiFineSource.Entry chosen() {
        return chosen;
    }

    boolean hasVersions() {
        return !versions.isEmpty();
    }

    void markIncompatible(String with) {
        incompatible = true;
        chosen = null;
        collapse();
        list.getSelectionModel().clearSelection();
        chevron.setVisible(false);
        clearButton.setVisible(false);
        clearButton.setManaged(false);
        status.getStyleClass().setAll("loader-status", "loader-status-incompatible");
        status.setText("与 " + with + " 不兼容");
        header.setDisable(true);
        setOpacity(0.55);
    }

    void markCompatible() {
        if (!incompatible) {
            return;
        }
        incompatible = false;
        header.setDisable(false);
        list.getSelectionModel().clearSelection();
        setOpacity(1.0);
        if (versions.isEmpty()) {
            markUnavailable();
            return;
        }
        status.getStyleClass().setAll("loader-status", "loader-status-ready");
        status.setText(chosen != null ? chosen.displayVersion() + " 已选" : "可以添加");
        chevron.setVisible(true);
        chevron.setText("›");
    }

    private void toggle() {
        if (incompatible || versions.isEmpty()) {
            return;
        }
        if (expanded) {
            collapse();
        } else {
            expanded = true;
            body.setVisible(true);
            body.setManaged(true);
            chevron.setText("▾");
        }
    }

    private void collapse() {
        expanded = false;
        body.setVisible(false);
        body.setManaged(false);
        if (!versions.isEmpty()) {
            chevron.setText("›");
        }
    }

    private void fillVersions() {
        populating[0] = true;
        list.setItems(FXCollections.observableArrayList(versions));
        list.getSelectionModel().clearSelection();
        populating[0] = false;
    }

    private void choose(OptiFineSource.Entry item) {
        if (incompatible) {
            return;
        }
        chosen = item;
        status.getStyleClass().setAll("loader-status", "loader-status-chosen");
        status.setText(item.displayVersion() + " 已选");
        clearButton.setVisible(true);
        clearButton.setManaged(true);
        collapse();
        if (onChosen != null) {
            onChosen.accept(item);
        }
    }

    /** 取消选择（× 或外部调用）。 */
    void clearChoice() {
        chosen = null;
        clearButton.setVisible(false);
        clearButton.setManaged(false);
        // 清掉列表选中项：否则取消后点回同一版本不触发选中变化
        list.getSelectionModel().clearSelection();
        if (versions.isEmpty()) {
            markUnavailable();
            return;
        }
        status.getStyleClass().setAll("loader-status", "loader-status-ready");
        status.setText("可以添加");
        chevron.setVisible(true);
        chevron.setText("›");
    }

    private void markUnavailable() {
        chosen = null;
        collapse();
        chevron.setVisible(false);
        clearButton.setVisible(false);
        clearButton.setManaged(false);
        status.getStyleClass().setAll("loader-status", "loader-status-unavailable");
        status.setText("无");
    }
}
