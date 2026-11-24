package com.yjx.launcher.ui.view;

import com.yjx.launcher.ui.model.GameVersion;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.List;

/**
 * 中间版本列表区：标题 + ListView（真实官方清单数据，默认虚拟化渲染）。
 */
public final class VersionListPane extends VBox {

    private final Label title = new Label("版本列表");
    private final Label hint = new Label("正在获取版本列表…");
    private final Label placeholder = new Label("正在获取版本列表…");
    private final ObservableList<GameVersion> items = FXCollections.observableArrayList();
    private final ListView<GameVersion> list = new ListView<>(items);

    public VersionListPane() {
        getStyleClass().add("version-pane");

        title.getStyleClass().add("section-title");
        hint.getStyleClass().add("section-hint");

        placeholder.getStyleClass().add("list-placeholder");
        placeholder.getStyleClass().add("section-hint");
        placeholder.setWrapText(true);
        placeholder.setMaxWidth(420);
        placeholder.setAlignment(Pos.CENTER);
        placeholder.setTextAlignment(javafx.scene.text.TextAlignment.CENTER);

        list.setPlaceholder(placeholder);
        list.setCellFactory(view -> new VersionCell());
        list.getStyleClass().add("version-list");
        list.setFixedCellSize(72);
        list.setItems(items);
        VBox.setVgrow(list, Priority.ALWAYS);

        getChildren().addAll(title, hint, list);
    }

    public ListView<GameVersion> listView() {
        return list;
    }

    public GameVersion selected() {
        return list.getSelectionModel().getSelectedItem();
    }

    /** 加载态：列表为空时显示提示文字。 */
    public void showLoading() {
        hint.setText("正在从官方清单获取版本…");
        placeholder.setText("正在获取版本列表…");
    }

    /** 加载失败：把原因写在占位区，窗口本身保持可用。 */
    public void showError(String message) {
        hint.setText("版本列表获取失败");
        placeholder.setText("版本列表获取失败：" + message + "\n请检查网络连接后重启启动器");
    }

    /**
     * 填充真实版本列表（必须在 JavaFX 线程调用）。
     * ListView 自带虚拟化，925 条只会创建可见的那几个 cell。
     */
    public void setVersions(List<GameVersion> versions) {
        items.setAll(versions);
        hint.setText("共 " + versions.size() + " 个版本（官方清单）");
        if (versions.isEmpty()) {
            placeholder.setText("官方清单为空");
            return;
        }
        selectLatestRelease(versions);
    }

    private void selectLatestRelease(List<GameVersion> versions) {
        int latestIndex = -1;
        for (int i = 0; i < versions.size(); i++) {
            if (versions.get(i).latest()) {
                latestIndex = i;
                break;
            }
        }
        if (latestIndex < 0) {
            latestIndex = 0;
        }
        list.getSelectionModel().select(latestIndex);
        list.scrollTo(latestIndex);
    }
}
