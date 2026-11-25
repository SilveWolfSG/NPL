package com.yjx.launcher.ui.view;

import com.yjx.launcher.ui.config.UiTheme;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;

import java.util.function.Consumer;

/**
 * 离线用户名修改对话框。
 *
 * <p>校验按 Minecraft 用户名规则：非空、长度 3~16、只允许 {@code [A-Za-z0-9_]}，
 * 非法时给中文提示（实时校验，边打字边提示）。</p>
 *
 * <p>离线 UUID 是按用户名算的（{@code AccountInfo.offline(name)}），改名等于换了一个
 * 玩家身份，原有的角色数据（物品栏/位置/成就）会重新开始——但世界存档文件本身不会丢。所以必须先勾选「我已知晓…」才能保存。</p>
 */
public final class RenameDialog {

    /** 用户名长度下限（MC 规则）。 */
    public static final int MIN_LENGTH = 3;
    /** 用户名长度上限（MC 规则）。 */
    public static final int MAX_LENGTH = 16;

    private final Stage stage = new Stage();
    private final TextField field = new TextField();
    private final Label errorLabel = new Label(" ");
    private final CheckBox acknowledge = new CheckBox("我已知晓：角色数据会重新开始（存档本身不受影响）");
    private final Button saveButton = new Button("保存");
    private final String currentName;
    private final Consumer<String> onConfirm;
    private double dragX;
    private double dragY;

    public RenameDialog(Window owner, String currentName, Consumer<String> onConfirm) {
        this.currentName = currentName == null ? "" : currentName.strip();
        this.onConfirm = onConfirm == null ? name -> {
        } : onConfirm;

        StackPane root = buildRoot();
        // 330 放不下「警告块 + 勾选框 + 错误行」，警告文字会被压成一行并截断；
        // 高度按内容给足，宽度固定。
        Scene scene = new Scene(root, 480, 430);
        String css = UiTheme.stylesheet();
        if (css != null) {
            scene.getStylesheets().add(css);
        }
        // 主题变量跟着全局走（换主题后已打开的对话框也会跟着变）
        UiTheme.decorate(root);

        stage.initOwner(owner);
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.initStyle(StageStyle.UNDECORATED);
        stage.setTitle("修改离线用户名");
        stage.setResizable(false);
        stage.setScene(scene);

        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                close();
            }
        });

        // 无系统标题栏：拖标题区域移动窗口
        root.setOnMousePressed(e -> {
            dragX = e.getScreenX() - stage.getX();
            dragY = e.getScreenY() - stage.getY();
        });
        root.setOnMouseDragged(e -> {
            stage.setX(e.getScreenX() - dragX);
            stage.setY(e.getScreenY() - dragY);
        });

        refreshState();
    }

    // ===== 校验（静态，预览/外部也能直接用） =====

    /**
     * 校验离线用户名。
     *
     * @return 合法返回 null，非法返回中文原因
     */
    public static String validate(String name) {
        String value = name == null ? "" : name.strip();
        if (value.isEmpty()) {
            return "用户名不能为空";
        }
        if (value.length() < MIN_LENGTH || value.length() > MAX_LENGTH) {
            return "用户名长度需为 " + MIN_LENGTH + "~" + MAX_LENGTH + " 个字符（当前 "
                    + value.length() + " 个）";
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
            if (!ok) {
                return "只能包含字母、数字和下划线（A-Z / a-z / 0-9 / _）";
            }
        }
        return null;
    }

    private StackPane buildRoot() {
        Label title = new Label("修改离线用户名");
        title.getStyleClass().add("dialog-title");

        Label current = new Label("当前离线用户名：" + currentName);
        current.getStyleClass().add("dialog-hint");

        field.getStyleClass().add("dialog-field");
        field.setText(currentName);
        field.setPromptText("3~16 个字符，字母 / 数字 / 下划线");
        field.textProperty().addListener((obs, oldValue, value) -> refreshState());
        field.setOnAction(e -> requestSave());

        Label rule = new Label("规则：3~16 个字符，只允许字母、数字、下划线");
        rule.getStyleClass().add("dialog-hint");
        rule.setWrapText(true);
        rule.setMaxWidth(Double.MAX_VALUE);

        Label warn = new Label("改名后游戏会把你当作另一个玩家。世界存档文件不会丢失，但这个身份下的物品栏、位置、成就等角色数据会重新开始；用原来的名字启动仍可继续旧进度。");
        warn.getStyleClass().add("dialog-warn");
        warn.setWrapText(true);
        // 跟着卡片内容宽度走（卡片 440 减左右 padding），写死 420 会和实际可用宽度打架
        warn.setMaxWidth(Double.MAX_VALUE);

        acknowledge.getStyleClass().add("dialog-check");
        acknowledge.selectedProperty().addListener((obs, oldValue, value) -> refreshState());

        errorLabel.getStyleClass().add("dialog-error");
        errorLabel.setWrapText(true);
        errorLabel.setMaxWidth(Double.MAX_VALUE);
        errorLabel.setMinHeight(18);

        Button cancel = new Button("取消");
        cancel.getStyleClass().add("ghost-button");
        cancel.setOnAction(e -> close());

        saveButton.getStyleClass().add("primary-button");
        saveButton.setDefaultButton(true);
        saveButton.setOnAction(e -> requestSave());

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox buttons = new HBox(10, spacer, cancel, saveButton);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        VBox card = new VBox(12, title, current, field, rule, warn, acknowledge, errorLabel, buttons);
        card.getStyleClass().add("dialog-card");
        card.setPadding(new Insets(22, 24, 18, 24));
        card.setMaxWidth(440);

        StackPane root = new StackPane(card);
        root.getStyleClass().add("dialog-root");
        root.setPickOnBounds(true);
        return root;
    }

    /** 实时校验：错误提示 + 保存按钮可用性。 */
    private void refreshState() {
        String error = validate(field.getText());
        if (error == null && field.getText() != null
                && field.getText().strip().equals(currentName)) {
            error = "和当前用户名相同，无需修改";
        }
        errorLabel.setText(error == null ? " " : error);
        saveButton.setDisable(error != null || !acknowledge.isSelected());
    }

    /** 点保存：再校验一次，通过才回调外层（由外层写配置 + 刷新界面）。 */
    public void requestSave() {
        String error = validate(field.getText());
        if (error != null) {
            errorLabel.setText(error);
            return;
        }
        if (!acknowledge.isSelected()) {
            errorLabel.setText("请先勾选「我已知晓：角色数据会重新开始」");
            return;
        }
        String name = field.getText().strip();
        close();
        onConfirm.accept(name);
    }

    public void show() {
        stage.show();
        field.requestFocus();
        field.selectAll();
    }

    public void close() {
        stage.close();
    }

    public Stage stage() {
        return stage;
    }

    // ===== 预览脚本用的接线 =====

    public void setName(String name) {
        field.setText(name);
    }

    public String name() {
        return field.getText();
    }

    public void setAcknowledged(boolean value) {
        acknowledge.setSelected(value);
    }

    public boolean isSaveDisabled() {
        return saveButton.isDisable();
    }

    public String errorText() {
        return errorLabel.getText() == null ? "" : errorLabel.getText().strip();
    }

    public String warnText() {
        return "改名后游戏会把你当作另一个玩家。世界存档文件不会丢失，但这个身份下的物品栏、位置、成就等角色数据会重新开始；用原来的名字启动仍可继续旧进度。";
    }
}
