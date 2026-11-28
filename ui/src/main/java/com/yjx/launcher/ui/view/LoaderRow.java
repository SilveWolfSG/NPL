package com.yjx.launcher.ui.view;

import com.yjx.launcher.loader.LoaderType;
import com.yjx.launcher.loader.LoaderVersion;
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

/**
 * 加载器选择行（Forge / NeoForge / Fabric 共用）。
 *
 * <p>行内三态：<br>
 * ① 「获取中…」—— 选定 MC 版本后正在拉该 MC 可用的加载器版本；<br>
 * ② 「最新版本号 ›」「可以添加 ›」—— 拉到了列表，点整行展开可滚动选择；<br>
 * ③ 「无」—— 该 MC 版本没有可用加载器（或接口失败），整行不可点。</p>
 *
 * <p>展开后默认选中 {@code recommended} 那条并打「推荐」标记，非稳定版打「测试版」。
 * 只有用户真正点选后才会通知外层「已选了这个加载器」，避免默认选中被误当成用户意图。</p>
 */
final class LoaderRow extends VBox {

    interface Handler {
        /** 用户在某一行里选定了加载器版本。 */
        void onLoaderChosen(LoaderType type, String loaderVersion);

        /** 用户点 × 取消了本行的选择。 */
        void onLoaderCleared(LoaderType type);

        /** 该行的「获取中…」结束了（成功或失败都算）。 */
        void onProbeSettled();
    }

    private final LoaderType type;
    private final LaunchController controller;
    private final Handler handler;

    private final Label name = new Label();
    private final Label subtitle = new Label();
    private final Label status = new Label("获取中…");
    private final Label clearButton = new Label("×");
    private final Label chevron = new Label("›");
    private final HBox header;
    private final VBox body = new VBox();
    private final ListView<LoaderVersion> list = new ListView<>();
    private final boolean[] populating = new boolean[1];

    private String mcVersion;
    private List<LoaderVersion> versions = List.of();
    private boolean expanded;
    private boolean incompatible;
    private String chosenVersion;

    LoaderRow(LoaderType type, String subtitleText, LaunchController controller, Handler handler) {
        this.type = type;
        this.controller = controller;
        this.handler = handler;
        getStyleClass().add("loader-row");
        setSpacing(0);

        name.setText(type.displayName());
        name.getStyleClass().add("loader-name");
        subtitle.setText(subtitleText);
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
            if (handler != null) {
                handler.onLoaderCleared(type);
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
        list.setPrefHeight(200);
        // 空列表被点击时 JavaFX 的 ListViewBehavior 会越界（size:0 的 clearAndSelect），
        // 直接把空列表上的鼠标按下吞掉，避免启动器整个崩掉
        list.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, e -> {
            if (list.getItems().isEmpty()) {
                e.consume();
            }
        });
        list.setCellFactory(view -> new ListCell<>() {
            @Override
            protected void updateItem(LoaderVersion item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setGraphic(null);
                    setText(null);
                    return;
                }
                setText(null);
                Label id = new Label(item.version());
                id.getStyleClass().add("loader-version-id");
                HBox badges = new HBox(6);
                badges.setAlignment(Pos.CENTER_LEFT);
                if (item.recommended()) {
                    Label recommended = new Label("推荐");
                    recommended.getStyleClass().addAll("version-tag", "badge-recommended");
                    badges.getChildren().add(recommended);
                }
                if (!item.stable()) {
                    Label beta = new Label("测试版");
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

    LoaderType type() {
        return type;
    }

    String chosenVersion() {
        return chosenVersion;
    }

    boolean hasVersions() {
        return !versions.isEmpty();
    }

    /** 选定 MC 版本后拉取该版本的加载器列表。 */
    void loadFor(String mcVersion) {
        this.mcVersion = mcVersion;
        this.versions = List.of();
        this.chosenVersion = null;
        // 切版本时重置互斥态：不重置的话，之前被「不兼容」灰显过的行会一直灰着点不动
        incompatible = false;
        header.setDisable(false);
        setOpacity(1.0);
        collapse();
        status.getStyleClass().setAll("loader-status", "loader-status-loading");
        status.setText("获取中…");
        chevron.setVisible(false);

        controller.loadLoaderVersions(type, mcVersion,
                loaded -> {
                    versions = loaded == null ? List.of() : loaded;
                    if (versions.isEmpty()) {
                        markUnavailable();
                    } else {
                        fillVersions();
                        status.getStyleClass().setAll("loader-status", "loader-status-ready");
                        chevron.setText("›");
                        chevron.setVisible(true);
                    }
                    if (handler != null) {
                        handler.onProbeSettled();
                    }
                },
                error -> {
                    versions = List.of();
                    markUnavailable();
                    if (handler != null) {
                        handler.onProbeSettled();
                    }
                });
    }

    /** 展开加载器版本列表（测试脚本也会直接调用）。 */
    void expand() {
        if (versions.isEmpty() || expanded) {
            return;
        }
        expanded = true;
        body.setVisible(true);
        body.setManaged(true);
        chevron.setText("▾");
    }

    boolean isExpanded() {
        return expanded;
    }

    /** 别的加载器被选中时，本行回到未选择状态。 */
    void clearChoice() {
        if (chosenVersion == null) {
            return;
        }
        chosenVersion = null;
        collapse();
        resetStatus();
        // 清掉列表选中项：否则「取消后点回同一版本」不触发选中变化，看起来点不动
        list.getSelectionModel().clearSelection();
    }    /** 选中推荐版本（测试脚本用；等价于用户点列表里标着「推荐」的那条）。 */
    boolean selectRecommended() {
        if (versions.isEmpty()) {
            return false;
        }
        LoaderVersion recommended = versions.stream()
                .filter(LoaderVersion::recommended)
                .findFirst()
                .orElse(versions.get(0));
        if (list.getSelectionModel().getSelectedItem() == recommended) {
            // 展开时推荐项已默认选中，再 select 同一个对象不会触发监听，直接走选中逻辑
            choose(recommended);
        } else {
            list.getSelectionModel().select(recommended);
        }
        return true;
    }

    private void toggle() {
        if (incompatible || versions.isEmpty()) {
            return;
        }
        if (expanded) {
            collapse();
        } else {
            expand();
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
        // 不默认选中：只有用户真的点了某条才算「选择」，否则默认就是纯原版
        list.getSelectionModel().clearSelection();
        populating[0] = false;
        resetStatus();
    }

    /** 记录选择并刷新 header 状态（选中后显示 × 可取消）。 */
    private void markChosen(String version) {
        chosenVersion = version;
        status.getStyleClass().setAll("loader-status", "loader-status-chosen");
        status.setText(version + " 已选");
        clearButton.setVisible(true);
        clearButton.setManaged(true);
    }

    private void resetStatus() {
        chosenVersion = null;
        clearButton.setVisible(false);
        clearButton.setManaged(false);
        // 清掉列表选中项：否则「取消/互斥解除后点回同一版本」不触发选中变化
        list.getSelectionModel().clearSelection();
        if (versions.isEmpty()) {
            markUnavailable();
            return;
        }
        status.getStyleClass().setAll("loader-status", "loader-status-ready");
        if (type == LoaderType.FABRIC) {
            status.setText("可以添加");
        } else {
            status.setText(versions.get(0).version());
        }
    }

    private void choose(LoaderVersion item) {
        if (incompatible) {
            return;
        }
        markChosen(item.version());
        collapse();
        if (handler != null) {
            handler.onLoaderChosen(type, item.version());
        }
    }

    /** 与其他加载器互斥：显示「与 X 不兼容」并禁用点击（PCL 同款）。 */
    void markIncompatible(String with) {
        incompatible = true;
        chosenVersion = null;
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

    /** 恢复可选状态（另一个加载器被取消/清除时调用）。 */
    void markCompatible() {
        if (!incompatible) {
            return;
        }
        incompatible = false;
        header.setDisable(false);
        setOpacity(1.0);
        resetStatus();
    }

    private void markUnavailable() {
        chosenVersion = null;
        collapse();
        chevron.setVisible(false);
        status.getStyleClass().setAll("loader-status", "loader-status-unavailable");
        status.setText("无");
    }
}
