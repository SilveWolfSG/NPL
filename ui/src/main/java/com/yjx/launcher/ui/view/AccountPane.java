package com.yjx.launcher.ui.view;

import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.Window;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * 左侧账号 + 游戏目录 + 外观设置区。所有动作都通过回调交给外部接线。
 *
 * <p>账号目前只有离线模式，正版入口灰置占位；游戏目录一行做了省略号截断 +
 * tooltip 显示完整路径，「切换目录」用 {@link DirectoryChooser} 选现成的 .minecraft。</p>
 */
public final class AccountPane extends VBox {

    private final Label name = new Label("离线账号");
    private final Label state = new Label("离线模式 · 未登录");
    private final Label gameDir = new Label();
    private final Label hint = new Label("微软登录 / 外置认证将在后续版本接入");
    private final Button changeBackground = new Button("更换背景");
    private final Button resetBackground = new Button("恢复默认背景");
    private final Button chooseGameDir = new Button("切换目录");

    private Path currentGameDir;
    private Consumer<Path> onChooseGameDir = path -> {
    };

    public AccountPane() {
        getStyleClass().add("account-pane");
        setPrefWidth(252);
        setMinWidth(252);
        setMaxWidth(252);
        setAlignment(Pos.TOP_CENTER);

        StackPane avatar = new StackPane(new Label("Y"));
        avatar.getStyleClass().add("avatar");
        avatar.setMaxSize(60, 60);
        avatar.setMinSize(60, 60);

        name.getStyleClass().add("account-name");

        state.getStyleClass().add("section-hint");
        state.setWrapText(true);

        // 正版 / 离线：正版灰置占位，离线为当前生效模式
        Label premium = new Label("正版");
        premium.getStyleClass().addAll("mode-tag", "mode-tag-disabled");
        premium.setTooltip(new Tooltip("微软登录后续版本接入"));
        Label offline = new Label("离线");
        offline.getStyleClass().addAll("mode-tag", "mode-tag-active");
        HBox modeRow = new HBox(8, premium, offline);
        modeRow.setAlignment(Pos.CENTER_LEFT);

        gameDir.getStyleClass().add("game-dir-value");
        gameDir.setWrapText(false);
        gameDir.setMaxWidth(200);
        gameDir.setTextOverrun(javafx.scene.control.OverrunStyle.CENTER_ELLIPSIS);

        chooseGameDir.getStyleClass().add("ghost-button");
        chooseGameDir.setMaxWidth(Double.MAX_VALUE);
        chooseGameDir.setOnAction(e -> pickGameDir());

        Label gameDirTitle = new Label("游戏目录");
        gameDirTitle.getStyleClass().add("section-hint");

        hint.getStyleClass().add("footnote");
        hint.setWrapText(true);

        changeBackground.getStyleClass().add("ghost-button");
        changeBackground.setMaxWidth(Double.MAX_VALUE);
        resetBackground.getStyleClass().add("link-button");
        resetBackground.setMaxWidth(Double.MAX_VALUE);

        Label backgroundTitle = new Label("背景");
        backgroundTitle.getStyleClass().add("section-title");

        Region spacer = new Region();
        VBox.setVgrow(spacer, Priority.ALWAYS);

        Separator divider = new Separator();
        divider.getStyleClass().add("soft-divider");

        Separator divider2 = new Separator();
        divider2.getStyleClass().add("soft-divider");

        getChildren().addAll(
                avatar, name, modeRow, state,
                divider,
                gameDirTitle, gameDir, chooseGameDir,
                divider2,
                backgroundTitle, changeBackground, resetBackground, hint,
                spacer);
    }

    /** 离线账号：用户名直接用系统用户名，启动游戏时传给 core。 */
    public void setOfflineUser(String username) {
        String user = (username == null || username.isBlank()) ? "Player" : username;
        name.setText(user);
        state.setText("离线模式 · " + user);
    }

    /** 展示当前生效的游戏目录（路径过长时省略号截断，悬停看完整路径）。 */
    public void setGameDir(String path) {
        gameDir.setText(path);
        gameDir.setTooltip(new Tooltip(path));
        if (path != null && !path.isBlank()) {
            try {
                currentGameDir = Path.of(path);
            } catch (RuntimeException ignored) {
                currentGameDir = null;
            }
        }
    }

    public void setOnChangeBackground(Runnable action) {
        changeBackground.setOnAction(e -> action.run());
    }

    public void setOnResetBackground(Runnable action) {
        resetBackground.setOnAction(e -> action.run());
    }

    /** 用户选了新的 .minecraft 目录之后的回调。 */
    public void setOnChooseGameDir(Consumer<Path> action) {
        this.onChooseGameDir = action == null ? path -> {
        } : action;
    }

    /** 安装/启动进行中禁用「切换目录」，避免任务跑到一半换 root。 */
    public void bindChooseGameDirDisabled(javafx.beans.value.ObservableValue<Boolean> disabled) {
        chooseGameDir.disableProperty().bind(disabled);
    }

    /** 显示一条提示（背景切换、目录切换结果等）。 */
    public void setHint(String text) {
        hint.setText(text);
    }

    private void pickGameDir() {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("选择 .minecraft 目录");
        Path initial = currentGameDir;
        if (initial != null && Files.isDirectory(initial)) {
            chooser.setInitialDirectory(initial.toFile());
        }
        Window owner = getScene() == null ? null : getScene().getWindow();
        File chosen = chooser.showDialog(owner);
        if (chosen != null) {
            onChooseGameDir.accept(chosen.toPath());
        }
    }
}
