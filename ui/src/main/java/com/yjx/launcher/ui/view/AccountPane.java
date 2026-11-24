package com.yjx.launcher.ui.view;

import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/**
 * 左侧账号 + 外观设置区。登录与背景切换都通过回调交给外部接线。
 */
public final class AccountPane extends VBox {

    private final Label name = new Label("离线账号");
    private final Label state = new Label("离线模式 · 未登录");
    private final Label gameDir = new Label();
    private final Label hint = new Label("微软登录 / 外置认证将在后续版本接入");
    private final Button changeBackground = new Button("更换背景");
    private final Button resetBackground = new Button("恢复默认背景");

    public AccountPane() {
        getStyleClass().add("account-pane");
        setPrefWidth(248);
        setMinWidth(248);
        setMaxWidth(248);
        setAlignment(Pos.TOP_CENTER);

        StackPane avatar = new StackPane(new Label("Y"));
        avatar.getStyleClass().add("avatar");
        avatar.setMaxSize(60, 60);
        avatar.setMinSize(60, 60);

        name.getStyleClass().add("account-name");

        state.getStyleClass().add("section-hint");
        state.setWrapText(true);

        gameDir.getStyleClass().add("footnote");
        gameDir.setWrapText(true);

        Button login = new Button("登录");
        login.getStyleClass().add("ghost-button");
        login.setMaxWidth(Double.MAX_VALUE);
        login.setOnAction(e -> state.setText("演示界面：登录尚未接入"));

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

        getChildren().addAll(
                avatar, name, state, gameDir, login,
                divider,
                backgroundTitle, changeBackground, resetBackground, hint,
                spacer);
    }

    /** 离线账号：用户名直接用系统用户名，启动游戏时传给 core。 */
    public void setOfflineUser(String username) {
        String user = (username == null || username.isBlank()) ? "Player" : username;
        name.setText(user);
        state.setText("离线模式 · " + user);
    }

    /** 展示当前生效的游戏目录（默认 ~/.ylauncher/.minecraft，可用 -D 覆盖）。 */
    public void setGameDir(String path) {
        gameDir.setText("游戏目录：" + path);
    }

    public void setOnChangeBackground(Runnable action) {
        changeBackground.setOnAction(e -> action.run());
    }

    public void setOnResetBackground(Runnable action) {
        resetBackground.setOnAction(e -> action.run());
    }

    /** 显示一条提示（背景切换结果等）。 */
    public void setHint(String text) {
        hint.setText(text);
    }
}
