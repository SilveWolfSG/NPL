package com.yjx.launcher.ui.view;

import com.yjx.launcher.ui.model.GameVersion;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/**
 * 版本列表的单行渲染：版本号 + 副标题 + （最新 / 已安装 / 类型）标签。
 * cell 会被 ListView 复用，每次 updateItem 都必须重置状态。
 */
final class VersionCell extends ListCell<GameVersion> {

    private final Label id = new Label();
    private final Label detail = new Label();
    private final Label latest = new Label("最新");
    private final Label installed = new Label("已安装");
    private final Label tag = new Label();
    private final HBox badges = new HBox(6, latest, installed, tag);
    private final VBox texts = new VBox(id, detail);
    private final HBox row = new HBox(texts, spacer(), badges);

    VersionCell() {
        getStyleClass().add("version-cell");
        id.getStyleClass().add("version-id");
        detail.getStyleClass().add("version-detail");
        tag.getStyleClass().add("version-tag");
        latest.getStyleClass().addAll("version-tag", "badge-latest");
        installed.getStyleClass().addAll("version-tag", "badge-installed");
        row.getStyleClass().add("version-row");
        row.setAlignment(Pos.CENTER_LEFT);
        badges.setAlignment(Pos.CENTER_RIGHT);
        texts.setSpacing(4);
        HBox.setHgrow(texts, Priority.ALWAYS);
    }

    private static Region spacer() {
        Region region = new Region();
        HBox.setHgrow(region, Priority.ALWAYS);
        return region;
    }

    @Override
    protected void updateItem(GameVersion item, boolean empty) {
        super.updateItem(item, empty);
        if (empty || item == null) {
            setGraphic(null);
            return;
        }
        id.setText(item.id());
        detail.setText(item.detail());
        tag.setText(item.type().label());
        tag.getStyleClass().setAll("version-tag", item.type().styleClass());
        show(latest, item.latest());
        show(installed, item.installed());
        setGraphic(row);
    }

    private static void show(Label label, boolean visible) {
        label.setVisible(visible);
        label.setManaged(visible);
    }
}
