package com.yjx.launcher.ui.view;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.mod.ModrinthClient;
import com.yjx.launcher.ui.LaunchController;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 模组详情对话框：列出该模组在「目标版本 + 加载器」下可用的文件，并逐个下载。
 *
 * <p>打开时用 {@code versions(projectId, mcVersion, loader)} 拉列表（后台线程）；
 * 每行显示版本号 / 发布时间 / 文件名 + 「下载」按钮。文件已经存在于
 * {@code modsDir(版本)} 时按钮直接显示「已安装」并禁用。</p>
 */
public final class ModDetailDialog {

    private final Stage stage = new Stage();
    private final LaunchController controller;
    private final LaunchBar launchBar;
    private final LauncherService.InstalledVersion version;
    private final ModrinthClient.ModHit hit;
    private final Runnable onDownloaded;

    private final VBox rowsBox = new VBox(8);
    private final Label statusLabel = new Label("正在获取可用版本…");
    private final List<Button> downloadButtons = new ArrayList<>();
    private boolean closed;
    private double dragX;
    private double dragY;

    public ModDetailDialog(Window owner, LaunchController controller, LaunchBar launchBar,
                           LauncherService.InstalledVersion version, ModrinthClient.ModHit hit,
                           Runnable onDownloaded) {
        this.controller = controller;
        this.launchBar = launchBar;
        this.version = version;
        this.hit = hit;
        this.onDownloaded = onDownloaded;

        stage.initOwner(owner);
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.initStyle(StageStyle.UNDECORATED);
        stage.setTitle("模组详情 - " + (hit.title() == null ? "" : hit.title()));
        stage.setResizable(false);

        Scene scene = new Scene(buildRoot(), 620, 460);
        var css = ModDetailDialog.class.getResource("/com/yjx/launcher/ui/launcher.css");
        if (css != null) {
            scene.getStylesheets().add(css.toExternalForm());
        }
        stage.setScene(scene);
        com.yjx.launcher.ui.config.UiTheme.decorate(scene.getRoot());
        stage.setOnHidden(e -> closed = true);

        // 没有系统标题栏：整块卡片可拖动
        scene.getRoot().setOnMousePressed(e -> {
            dragX = e.getScreenX() - stage.getX();
            dragY = e.getScreenY() - stage.getY();
        });
        scene.getRoot().setOnMouseDragged(e -> {
            if (!isOverControl(e.getTarget())) {
                stage.setX(e.getScreenX() - dragX);
                stage.setY(e.getScreenY() - dragY);
            }
        });
    }

    // ===== 对外 =====

    /** 打开对话框并异步拉取可用版本。 */
    public void show() {
        stage.show();
        controller.loadModVersions(hit.projectId(), version.mcVersion(), version.loaderType(),
                this::render, this::failed);
    }

    public Stage stage() {
        return stage;
    }

    public int versionCount() {
        return downloadButtons.size();
    }

    public String statusText() {
        return statusLabel.getText();
    }

    /** 点第一个可下载的按钮（预览脚本用）。 */
    public void clickFirstDownload() {
        for (Button button : downloadButtons) {
            if ("下载".equals(button.getText()) || "重试".equals(button.getText())) {
                button.fire();
                return;
            }
        }
    }

    /** 第一个版本是否已经「已安装」。 */
    public boolean isFirstDownloaded() {
        return !downloadButtons.isEmpty() && "已安装".equals(downloadButtons.get(0).getText());
    }

    public void close() {
        if (stage.isShowing()) {
            stage.close();
        }
        closed = true;
    }

    // ===== UI =====

    private VBox buildRoot() {
        Label title = new Label(hit.title() == null ? "(未命名)" : hit.title());
        title.getStyleClass().add("mod-detail-title");

        Label subtitle = new Label((hit.author() == null ? "未知作者" : hit.author())
                + " · " + String.format(Locale.ROOT, "%,d", hit.downloads()) + " 次下载"
                + " · " + version.displayName());
        subtitle.getStyleClass().add("mod-meta");

        Label description = new Label(hit.description() == null ? "" : hit.description());
        description.getStyleClass().add("mod-detail-desc");
        description.setWrapText(true);

        ScrollPane scroll = new ScrollPane(rowsBox);
        scroll.getStyleClass().add("mod-detail-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setPrefViewportHeight(250);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        statusLabel.getStyleClass().add("section-hint");
        statusLabel.setWrapText(true);

        Button closeButton = new Button("关闭");
        closeButton.getStyleClass().add("ghost-button");
        closeButton.setOnAction(e -> close());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox footer = new HBox(10, statusLabel, spacer, closeButton);
        footer.setAlignment(Pos.CENTER_LEFT);

        VBox root = new VBox(12, title, subtitle, description, scroll, footer);
        root.getStyleClass().add("mod-detail-root");
        root.setPadding(new Insets(20));
        return root;
    }

    // ===== 数据 =====

    private void render(List<ModrinthClient.ModVersion> versions) {
        if (closed) {
            return;
        }
        rowsBox.getChildren().clear();
        downloadButtons.clear();
        if (versions == null || versions.isEmpty()) {
            statusLabel.setText("这个版本下没有可用的模组文件");
            return;
        }
        int shown = 0;
        for (ModrinthClient.ModVersion modVersion : versions) {
            ModrinthClient.ModFile file = modVersion.primaryFile();
            if (file == null) {
                continue;
            }
            rowsBox.getChildren().add(buildRow(modVersion, file));
            shown++;
            if (shown >= 40) {
                break;
            }
        }
        statusLabel.setText(shown == 0
                ? "这个版本下没有可用的模组文件"
                : "共 " + versions.size() + " 个可用版本"
                + (versions.size() > shown ? "（显示前 " + shown + " 个）" : ""));
    }

    private void failed(String message) {
        if (closed) {
            return;
        }
        statusLabel.setText("获取可用版本失败：" + message);
    }

    private HBox buildRow(ModrinthClient.ModVersion modVersion, ModrinthClient.ModFile file) {
        String versionNumber = modVersion.versionNumber() == null || modVersion.versionNumber().isBlank()
                ? modVersion.name() : modVersion.versionNumber();
        Label number = new Label(versionNumber == null ? "未命名版本" : versionNumber);
        number.getStyleClass().add("mod-detail-version");

        Label meta = new Label(formatDate(modVersion.datePublished()) + " · "
                + (file.filename() == null ? "文件" : file.filename()));
        meta.getStyleClass().add("mod-meta");
        meta.setWrapText(true);

        VBox text = new VBox(3, number, meta);
        HBox.setHgrow(text, Priority.ALWAYS);

        Path target = controller.modsDir(version.id()).resolve(file.filename());
        Button download = new Button("下载");
        download.getStyleClass().add("ghost-button");
        downloadButtons.add(download);
        if (Files.isRegularFile(target)) {
            download.setText("已安装");
            download.setDisable(true);
        } else {
            download.setOnAction(e -> startDownload(file, download));
        }

        HBox row = new HBox(12, text, download);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("mod-detail-row");
        return row;
    }

    private void startDownload(ModrinthClient.ModFile file, Button button) {
        button.setText("下载中…");
        button.setDisable(true);
        boolean started = controller.downloadModFile(file, controller.modsDir(version.id()), version.id(),
                launchBar,
                saved -> {
                    button.setText("已安装");
                    button.setDisable(true);
                    statusLabel.setText("已安装 " + file.filename());
                    if (onDownloaded != null) {
                        onDownloaded.run();
                    }
                },
                error -> {
                    button.setText("重试");
                    button.setDisable(false);
                    statusLabel.setText("下载失败：" + error);
                });
        if (!started) {
            button.setText("下载");
            button.setDisable(false);
            statusLabel.setText("正在安装/启动，稍后再下载");
        }
    }

    private static boolean isOverControl(Object target) {
        if (!(target instanceof javafx.scene.Node node)) {
            return true;
        }
        while (node != null) {
            if (node instanceof javafx.scene.control.Control) {
                return true;
            }
            node = node.getParent();
        }
        return false;
    }

    private static String formatDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return "未知时间";
        }
        return raw.length() >= 10 ? raw.substring(0, 10) : raw;
    }
}
