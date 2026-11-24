package com.yjx.launcher.ui.view;

import com.yjx.launcher.ui.model.DemoVersions;
import com.yjx.launcher.ui.model.GameVersion;
import javafx.collections.FXCollections;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.layout.VBox;

/**
 * 中间版本列表区：标题 + ListView（假数据）。
 */
public final class VersionListPane extends VBox {

    private final ListView<GameVersion> list = new ListView<>();

    public VersionListPane() {
        getStyleClass().add("version-pane");

        Label title = new Label("版本列表");
        title.getStyleClass().add("section-title");

        Label hint = new Label("已安装的版本（演示数据）");
        hint.getStyleClass().add("section-hint");

        list.setItems(FXCollections.observableArrayList(DemoVersions.all()));
        list.setCellFactory(view -> new VersionCell());
        list.getStyleClass().add("version-list");
        list.setFixedCellSize(72);
        VBox.setVgrow(list, javafx.scene.layout.Priority.ALWAYS);
        list.getSelectionModel().selectFirst();

        getChildren().addAll(title, hint, list);
    }

    public ListView<GameVersion> listView() {
        return list;
    }

    public GameVersion selected() {
        return list.getSelectionModel().getSelectedItem();
    }
}
