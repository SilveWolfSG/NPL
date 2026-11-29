package com.yjx.launcher.ui.view;

import com.yjx.launcher.ui.config.UiTheme;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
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

import java.nio.file.Path;

/**
 * 首次启动的小提示：游戏目录已经按「启动器所在的盘」自动定好，只让用户给自己起个离线名字。
 *
 * <p>目录不再让用户选（安装器放在哪个盘，游戏文件就收纳在那个盘的 {@code NPL} 文件夹里），
 * 名字也不再用 Windows 用户名默认，避免一上来就替用户做主。</p>
 */
public final class FirstRunDialog {

    private final Stage stage = new Stage();
    private final TextField nameField = new TextField();
    private final Label errorLabel = new Label(" ");
    private final Button startButton = new Button("开始使用");
    private final Path gameDir;
    private String chosenName;
    private double dragX;
    private double dragY;

    public FirstRunDialog(Window owner, Path gameDir) {
        this.gameDir = gameDir;
        buildUi();

        Scene scene = new Scene(buildRoot(), 520, 320);
        String css = UiTheme.stylesheet();
        if (css != null) {
            scene.getStylesheets().add(css);
        }
        UiTheme.decorate(scene.getRoot());

        stage.initOwner(owner);
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.initStyle(StageStyle.UNDECORATED);
        stage.setTitle("欢迎使用 NullPointer Launcher");
        stage.setResizable(false);
        stage.setScene(scene);

        stage.setOnShown(e -> nameField.requestFocus());
        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                close();
            }
        });

        VBox card = (VBox) ((StackPane) scene.getRoot()).getChildren().get(0);
        card.setOnMousePressed(e -> {
            dragX = e.getScreenX() - stage.getX();
            dragY = e.getScreenY() - stage.getY();
        });
        card.setOnMouseDragged(e -> {
            stage.setX(e.getScreenX() - dragX);
            stage.setY(e.getScreenY() - dragY);
        });
    }

    /** 用户输入的离线用户名（点「开始使用」后才非 null）。 */
    public String chosenName() {
        return chosenName;
    }

    /** 自动确定的游戏目录。 */
    public Path gameDir() {
        return gameDir;
    }

    public void showAndWait() {
        stage.showAndWait();
    }

    public void close() {
        stage.close();
    }

    // ===== UI =====

    private void buildUi() {
        nameField.getStyleClass().add("dialog-field");
        nameField.setPromptText("3~16 个字符，字母 / 数字 / 下划线");
        nameField.textProperty().addListener((obs, oldValue, value) -> errorLabel.setText(" "));
        nameField.setOnAction(e -> requestStart());
        errorLabel.getStyleClass().add("dialog-error");
        errorLabel.setWrapText(true);
        errorLabel.setMaxWidth(Double.MAX_VALUE);
        errorLabel.setMinHeight(18);
    }

    private StackPane buildRoot() {
        Label title = new Label("欢迎使用 NullPointer Launcher");
        title.getStyleClass().add("dialog-title");

        Label intro = new Label("第一次打开，先给自己起个离线名字吧。");
        intro.getStyleClass().add("dialog-subtitle");
        intro.setWrapText(true);

        Label dirLabel = new Label("游戏文件位置：" + gameDir);
        dirLabel.getStyleClass().add("dialog-hint");
        dirLabel.setWrapText(true);
        Label dirHint = new Label("已经按启动器所在的盘自动选好（自动创建 NPL 文件夹收纳），"
                + "以后可以在「版本选择」抽屉里切换游戏目录。");
        dirHint.getStyleClass().add("dialog-hint");
        dirHint.setWrapText(true);

        Label nameHint = new Label("离线用户名：离线启动时显示的名字，规则同 Minecraft"
                + "（3~16 个字符，字母 / 数字 / 下划线）。以后可以在左栏改名。");
        nameHint.getStyleClass().add("dialog-hint");
        nameHint.setWrapText(true);

        startButton.getStyleClass().add("primary-button");
        startButton.setDefaultButton(true);
        startButton.setOnAction(e -> requestStart());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox buttons = new HBox(10, spacer, startButton);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        VBox card = new VBox(12, title, intro, dirLabel, dirHint,
                nameHint, nameField, errorLabel, buttons);
        card.getStyleClass().add("dialog-card");
        card.setPadding(new Insets(22, 24, 18, 24));
        card.setMaxWidth(480);

        StackPane root = new StackPane(card);
        root.getStyleClass().add("dialog-root");
        root.setPickOnBounds(true);
        return root;
    }

    /** 点「开始使用」：校验名字后关闭（目录由调用方直接保存）。 */
    public void requestStart() {
        String nameError = RenameDialog.validate(nameField.getText());
        if (nameError != null) {
            errorLabel.setText(nameError);
            return;
        }
        chosenName = nameField.getText().strip();
        close();
    }

    // ===== 测试用 =====

    public void setName(String name) {
        nameField.setText(name);
    }

    public String errorText() {
        return errorLabel.getText() == null ? "" : errorLabel.getText().strip();
    }

    public Stage stage() {
        return stage;
    }
}
