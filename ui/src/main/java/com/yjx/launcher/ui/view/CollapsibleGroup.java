package com.yjx.launcher.ui.view;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 自绘的折叠分组：一行可点击的标题（箭头 + 标题 + 数量）加一个内容区。
 *
 * <p>不用 TitledPane 是为了完全掌控箭头、整行 hover 与间距；内容区在第一次展开时
 * 才通过 {@link #setContentSupplier(Supplier)} 构建（925 条版本分成几十组，惰性构建
 * 让首屏几乎零开销），重建（{@link #rebuild()}）会丢弃缓存的子节点再按需重建。</p>
 */
final class CollapsibleGroup extends VBox {

    private final Label arrow = new Label("▸");
    private final Label title = new Label();
    private final Label count = new Label();
    private final HBox header;
    private final VBox content = new VBox(6);
    private Supplier<List<Node>> contentFactory;
    private Consumer<Boolean> onToggle;
    private boolean expanded;
    private boolean built;

    CollapsibleGroup(String titleText, String countText) {
        getStyleClass().add("group");
        setSpacing(0);

        arrow.getStyleClass().add("group-arrow");
        title.getStyleClass().add("group-title");
        title.setText(titleText);
        count.getStyleClass().add("group-count");
        count.setText(countText == null ? "" : countText);
        count.setVisible(countText != null && !countText.isBlank());
        count.setManaged(count.isVisible());

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        header = new HBox(10, arrow, title, spacer, count);
        header.getStyleClass().add("group-header");
        header.setAlignment(Pos.CENTER_LEFT);
        header.setOnMouseClicked(e -> toggle());

        content.getStyleClass().add("group-content");
        content.setVisible(false);
        content.setManaged(false);

        getChildren().addAll(header, content);
    }

    void setContentSupplier(Supplier<List<Node>> factory) {
        this.contentFactory = factory;
    }

    void setOnToggle(Consumer<Boolean> onToggle) {
        this.onToggle = onToggle;
    }

    boolean isExpanded() {
        return expanded;
    }

    void setExpanded(boolean value) {
        if (expanded == value) {
            if (value) {
                build();
            }
            apply();
            return;
        }
        expanded = value;
        apply();
    }

    void toggle() {
        expanded = !expanded;
        apply();
        if (onToggle != null) {
            onToggle.accept(expanded);
        }
    }

    /** 数据变了：丢掉已构建的子节点，展开状态不变，若当前展开则立即重建。 */
    void rebuild() {
        built = false;
        content.getChildren().clear();
        if (expanded) {
            build();
        }
    }

    private void apply() {
        arrow.setText(expanded ? "▾" : "▸");
        content.setVisible(expanded);
        content.setManaged(expanded);
        if (expanded) {
            build();
        }
    }

    private void build() {
        if (built || contentFactory == null) {
            return;
        }
        List<Node> nodes = contentFactory.get();
        content.getChildren().setAll(nodes == null ? List.of() : nodes);
        built = true;
    }
}
