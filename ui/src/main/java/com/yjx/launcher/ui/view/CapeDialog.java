package com.yjx.launcher.ui.view;

import com.yjx.launcher.net.Http;
import com.yjx.launcher.skin.SkinCapeApi;
import com.yjx.launcher.ui.LaunchController;
import com.yjx.launcher.ui.config.UiTheme;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;

import java.io.ByteArrayInputStream;
import java.util.List;

/**
 * 「我的披风」对话框：列出正版账号拥有的官方披风，点一下直接穿上 / 脱下。
 *
 * <p>走 Mojang 官方接口（{@link SkinCapeApi}）：</p>
 * <ul>
 *   <li>{@code GET /minecraft/profile} 取 {@code capes} 列表（id / alias / url / state）</li>
 *   <li>{@code PUT /minecraft/profile/capes/active} 穿披风；{@code DELETE} 脱披风</li>
 * </ul>
 *
 * <p>披风纹理（textures.minecraft.net 的 64x32 PNG）异步下载，最近邻放大 2 倍显示；
 * 和 PCL 一样方块像素不糊。切完提示「游戏内约一分钟内生效」（Mojang 侧刷新有延迟）。</p>
 */
public final class CapeDialog {

    private final LaunchController controller;
    /** 复用同一个 HTTP 客户端（纹理下载），不要每件披风 new 一个。 */
    private static final Http HTTP = new Http();
    private final Stage stage = new Stage();
    private final Label titleLabel = new Label("我的披风");
    private final Label subtitleLabel = new Label("点击披风即可穿上；官方披风随账号生效，游戏内约 1 分钟内刷新");
    private final Label statusLabel = new Label(" ");
    private final FlowPane capeList = new FlowPane(12, 12);
    private final ScrollPane scroll = new ScrollPane(capeList);
    private final Button noneButton = new Button("不穿披风");
    private final Button closeButton = new Button("关闭");

    private boolean loading;
    private double dragX;
    private double dragY;

    public CapeDialog(Window owner, LaunchController controller) {
        this.controller = controller;

        buildUi();

        Scene scene = new Scene(buildRoot(), 560, 520);
        String css = UiTheme.stylesheet();
        if (css != null) {
            scene.getStylesheets().add(css);
        }
        UiTheme.decorate(scene.getRoot());

        stage.initOwner(owner);
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.initStyle(StageStyle.UNDECORATED);
        stage.setTitle("我的披风");
        stage.setResizable(false);
        stage.setScene(scene);

        titleLabel.setOnMousePressed(e -> {
            dragX = e.getScreenX() - stage.getX();
            dragY = e.getScreenY() - stage.getY();
        });
        titleLabel.setOnMouseDragged(e -> {
            stage.setX(e.getScreenX() - dragX);
            stage.setY(e.getScreenY() - dragY);
        });
        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                close();
            }
        });
    }

    public Stage stage() {
        return stage;
    }

    public void show() {
        stage.show();
        reload();
    }

    public void close() {
        if (stage.isShowing()) {
            stage.close();
        }
    }

    // ===== 数据 =====

    /** 重新拉披风列表（后台线程）。 */
    private void reload() {
        if (loading) {
            return;
        }
        loading = true;
        statusLabel.setText("正在读取披风列表…");
        Thread fetcher = new Thread(() -> {
            try {
                List<SkinCapeApi.Cape> capes = controller.fetchCapes();
                Platform.runLater(() -> {
                    loading = false;
                    render(capes);
                });
            } catch (Exception e) {
                Platform.runLater(() -> {
                    loading = false;
                    statusLabel.setText("读取披风失败：" + describe(e));
                });
            }
        }, "npl-cape-fetch");
        fetcher.setDaemon(true);
        fetcher.start();
    }

    private void render(List<SkinCapeApi.Cape> capes) {
        capeList.getChildren().clear();
        if (capes == null || capes.isEmpty()) {
            statusLabel.setText("这个账号没有官方披风（正版账号才有，个别需要活动 / 迁移赠送）");
            return;
        }
        for (SkinCapeApi.Cape cape : capes) {
            capeList.getChildren().add(capeCard(cape));
        }
        boolean anyActive = capes.stream().anyMatch(SkinCapeApi.Cape::active);
        statusLabel.setText(anyActive ? "当前穿戴中的披风已标出" : "当前没有穿戴披风");
    }

    // ===== 操作 =====

    private void applyCape(String capeId) {
        if (loading) {
            return;
        }
        loading = true;
        statusLabel.setText("正在切换披风…");
        noneButton.setDisable(true);
        capeList.setDisable(true);
        Thread worker = new Thread(() -> {
            try {
                if (capeId == null) {
                    controller.hideCape();
                } else {
                    controller.showCape(capeId);
                }
                Platform.runLater(() -> {
                    noneButton.setDisable(false);
                    capeList.setDisable(false);
                    statusLabel.setText("已切换，游戏内约 1 分钟内生效");
                    loading = false;
                    reload();
                });
            } catch (Exception e) {
                Platform.runLater(() -> {
                    noneButton.setDisable(false);
                    capeList.setDisable(false);
                    loading = false;
                    statusLabel.setText("切换失败：" + describe(e));
                });
            }
        }, "npl-cape-apply");
        worker.setDaemon(true);
        worker.start();
    }

    private VBox capeCard(SkinCapeApi.Cape cape) {
        ImageView preview = new ImageView();
        preview.setFitWidth(128);
        preview.setFitHeight(64);
        preview.setPreserveRatio(true);
        preview.setSmooth(false);
        preview.getStyleClass().add("cape-preview");

        Label name = new Label(displayAlias(cape));
        name.getStyleClass().add("cape-name");

        Label state = new Label(cape.active() ? "穿戴中" : "点击穿上");
        state.getStyleClass().addAll("cape-state", cape.active() ? "cape-state-active" : "cape-state-idle");

        VBox card = new VBox(6, preview, name, state);
        card.getStyleClass().add("cape-card");
        card.setAlignment(Pos.CENTER);
        card.setPadding(new Insets(10));
        card.setPrefWidth(150);
        card.setOnMouseClicked(e -> {
            if (loading) {
                return;
            }
            applyCape(cape.id());
        });

        loadCapeTexture(preview, cape.url());
        return card;
    }

    /** 下载披风纹理（64x32）并显示。模板披风样式网址是 textures.minecraft.net。 */
    private void loadCapeTexture(ImageView view, String url) {
        if (url == null || url.isBlank()) {
            return;
        }
        Thread loader = new Thread(() -> {
            try {
                byte[] bytes = HTTP.getBytes(url);
                if (bytes == null || bytes.length < 100) {
                    return;
                }
                Image image = new Image(new ByteArrayInputStream(bytes));
                Platform.runLater(() -> view.setImage(image));
            } catch (Throwable ignored) {
                // 纹理加载失败不影响切换功能
            }
        }, "npl-cape-tex");
        loader.setDaemon(true);
        loader.start();
    }

    private static String displayAlias(SkinCapeApi.Cape cape) {
        String alias = cape.alias() == null ? "" : cape.alias().strip();
        if (alias.isEmpty()) {
            return "披风";
        }
        return Character.toUpperCase(alias.charAt(0)) + alias.substring(1);
    }

    private static String describe(Throwable t) {
        Throwable current = t;
        while (current != null) {
            String message = current.getMessage();
            if (message != null && !message.isBlank()) {
                return message.length() > 160 ? message.substring(0, 157) + "..." : message;
            }
            current = current.getCause();
        }
        return t.getClass().getSimpleName();
    }

    // ===== UI 搭建 =====

    private void buildUi() {
        titleLabel.getStyleClass().add("dialog-title");
        subtitleLabel.getStyleClass().add("dialog-subtitle");
        subtitleLabel.setWrapText(true);
        subtitleLabel.setMaxWidth(480);
        statusLabel.getStyleClass().add("dialog-status");
        statusLabel.setWrapText(true);
        statusLabel.setMaxWidth(480);

        capeList.getStyleClass().add("cape-list");
        capeList.setPadding(new Insets(4, 2, 4, 2));
        capeList.setPrefWrapLength(460);
        scroll.setContent(capeList);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setPrefViewportHeight(300);
        scroll.getStyleClass().add("cape-scroll");

        noneButton.getStyleClass().add("ghost-button");
        noneButton.setOnAction(e -> {
            if (!loading) {
                applyCape(null);
            }
        });
        closeButton.getStyleClass().add("ghost-button");
        closeButton.setOnAction(e -> close());
    }

    private VBox buildRoot() {
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox buttons = new HBox(10, noneButton, spacer, closeButton);
        buttons.setAlignment(Pos.CENTER_LEFT);

        VBox root = new VBox(14, titleLabel, subtitleLabel, scroll, statusLabel, buttons);
        root.getStyleClass().add("dialog-card");
        root.setPadding(new Insets(24));
        return root;
    }
}
