package com.yjx.launcher.ui.view;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.loader.LoaderType;
import com.yjx.launcher.mod.ResourceProject;
import com.yjx.launcher.mod.ResourceSearcher;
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
import java.util.Set;

/**
 * 资源详情对话框（Mod 页用）：列出该资源在「筛选版本 + 加载器」下可用的文件，并逐个下载。
 *
 * <p>数据来自 {@code ResourceSearcher.versions(project, mcVersion, loaders)}；下载目标目录
 * 是「安装到」那个已安装版本的 {@code modsDir}（版本隔离下是 versions/&lt;id&gt;/mods）。
 * 同名文件已存在时按钮直接显示「已安装」。</p>
 */
public final class ModDetailDialog {

    private final Stage stage = new Stage();
    private final LaunchController controller;
    private final LaunchBar launchBar;
    private final ResourceProject project;
    private final String mcVersion;
    private final Set<LoaderType> loaders;
    private final LauncherService.InstalledVersion target;
    private final Runnable onDownloaded;

    private final VBox rowsBox = new VBox(8);
    private final Label statusLabel = new Label("正在获取可用文件…");
    private final List<Button> downloadButtons = new ArrayList<>();
    private boolean closed;
    private double dragX;
    private double dragY;

    public ModDetailDialog(Window owner, LaunchController controller, LaunchBar launchBar,
                           ResourceProject project, String mcVersion, Set<LoaderType> loaders,
                           LauncherService.InstalledVersion target, Runnable onDownloaded) {
        this.controller = controller;
        this.launchBar = launchBar;
        this.project = project;
        this.mcVersion = mcVersion;
        this.loaders = loaders == null ? Set.of() : Set.copyOf(loaders);
        this.target = target;
        this.onDownloaded = onDownloaded;

        stage.initOwner(owner);
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.initStyle(StageStyle.UNDECORATED);
        stage.setTitle("资源详情 - " + (project.title() == null ? "" : project.title()));
        stage.setResizable(false);

        Scene scene = new Scene(buildRoot(), 660, 470);
        var css = ModDetailDialog.class.getResource("/com/yjx/launcher/ui/launcher.css");
        if (css != null) {
            scene.getStylesheets().add(css.toExternalForm());
        }
        stage.setScene(scene);
        stage.setOnHidden(e -> closed = true);

        // 没有系统标题栏：整块卡片可拖动（按钮区域不触发）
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

    public void show() {
        stage.show();
        controller.loadResourceVersions(project, mcVersion, loaders, this::render, this::failed);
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

    /** 当前各行的按钮文字（预览脚本诊断用）。 */
    public List<String> downloadStates() {
        List<String> out = new ArrayList<>();
        for (Button button : downloadButtons) {
            out.add(button.getText() + (button.isDisable() ? "(禁用)" : ""));
        }
        return out;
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
        Label title = new Label(project.title() == null || project.title().isBlank() ? "(未命名)" : project.title());
        title.getStyleClass().add("mod-detail-title");

        String targetText = target == null ? "未选择安装目标" : target.displayName();
        Label subtitle = new Label((project.author() == null ? "未知作者" : project.author())
                + " · " + project.downloadsText() + " 下载 · " + project.sourceLabel()
                + " · 安装到 " + targetText);
        subtitle.getStyleClass().add("mod-meta");

        Label description = new Label(project.description() == null ? "" : project.description());
        description.getStyleClass().add("mod-detail-desc");
        description.setWrapText(true);

        ScrollPane scroll = new ScrollPane(rowsBox);
        scroll.getStyleClass().add("mod-detail-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setPrefViewportHeight(260);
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

    private void render(List<ResourceSearcher.ResourceVersion> versions) {
        if (closed) {
            return;
        }
        rowsBox.getChildren().clear();
        downloadButtons.clear();
        if (versions == null || versions.isEmpty()) {
            statusLabel.setText("当前筛选条件下没有可用的文件（试试把版本/加载器放宽）");
            return;
        }
        int shown = 0;
        for (ResourceSearcher.ResourceVersion version : versions) {
            if (version.fileName() == null || version.fileName().isBlank()) {
                continue;
            }
            rowsBox.getChildren().add(buildRow(version));
            shown++;
            if (shown >= 40) {
                break;
            }
        }
        statusLabel.setText(shown == 0
                ? "当前筛选条件下没有可用的文件"
                : "共 " + versions.size() + " 个可用文件"
                + (versions.size() > shown ? "（显示前 " + shown + " 个）" : ""));
    }

    private void failed(String message) {
        if (closed) {
            return;
        }
        statusLabel.setText("获取可用文件失败：" + message);
    }

    private HBox buildRow(ResourceSearcher.ResourceVersion version) {
        String number = version.versionNumber() == null || version.versionNumber().isBlank()
                ? version.name() : version.versionNumber();
        Label versionLabel = new Label(number == null || number.isBlank() ? "未命名版本" : number);
        versionLabel.getStyleClass().add("mod-detail-version");

        String size = version.size() > 0 ? ResourceSearcher.sizeText(version.size()) : "大小未知";
        Label meta = new Label(version.fileName() + " · " + size + " · "
                + ("curseforge".equals(version.source()) ? "CurseForge" : "Modrinth"));
        meta.getStyleClass().add("mod-meta");
        meta.setWrapText(true);

        Label compat = new Label(compatText(version));
        compat.getStyleClass().add("mod-tag");

        VBox text = new VBox(3, versionLabel, meta, compat);
        HBox.setHgrow(text, Priority.ALWAYS);

        Path dir = target == null ? null : controller.modsDir(target.id());
        Button download = new Button("下载");
        download.getStyleClass().add("ghost-button");
        downloadButtons.add(download);

        if (dir == null) {
            download.setText("无目标版本");
            download.setDisable(true);
            statusLabel.setText("没有选择安装目标，先在筛选条下方选一个已安装版本");
        } else if (Files.isRegularFile(dir.resolve(version.fileName()))) {
            download.setText("已安装");
            download.setDisable(true);
        } else {
            download.setOnAction(e -> startDownload(version, download));
        }

        HBox row = new HBox(12, text, download);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("mod-detail-row");
        return row;
    }

    private static String compatText(ResourceSearcher.ResourceVersion version) {
        List<String> parts = new ArrayList<>();
        if (version.gameVersions() != null && !version.gameVersions().isEmpty()) {
            List<String> versions = version.gameVersions();
            parts.add(versions.size() > 4
                    ? String.join(" / ", versions.subList(0, 4)) + " …"
                    : String.join(" / ", versions));
        }
        if (version.loaders() != null && !version.loaders().isEmpty()) {
            parts.add(String.join(" / ", version.loaders()));
        }
        return parts.isEmpty() ? "通用" : String.join(" · ", parts);
    }

    private void startDownload(ResourceSearcher.ResourceVersion version, Button button) {
        if (target == null) {
            statusLabel.setText("没有选择安装目标，无法下载");
            return;
        }
        Path dir = controller.modsDir(target.id());
        button.setText("下载中…");
        button.setDisable(true);
        boolean started = controller.downloadResource(version, dir, target.id(), launchBar,
                saved -> {
                    button.setText("已安装");
                    button.setDisable(true);
                    statusLabel.setText("已安装 " + version.fileName());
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
}
