package com.yjx.launcher.ui.view;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.ui.LaunchController;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.awt.Desktop;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * 版本设置页（整页覆盖右侧内容区）：顶部「‹ 返回」+ 标题，左侧窄导航，右侧卡片。
 *
 * <p>概览卡展示版本 ID / MC 版本 / 加载器 / Java 需求 / 游戏目录；快捷方式卡打开
 * 版本、存档、Mod 目录（目录不存在时按钮禁用并给出提示）；高级管理卡先占位
 * 「重新下载 / 补全文件」，标注暂未实现。左侧导航另外两项本轮只做占位说明。</p>
 */
public final class VersionSettingsPage extends VBox {

    private final LaunchController controller;

    private final Button backButton = new Button("‹ 返回");
    private final Label title = new Label("版本设置");

    private final Button overviewNav = new Button("概览");
    private final Button optionsNav = new Button("设置");
    private final Button modsNav = new Button("Mod 管理");

    private final StackPane content = new StackPane();

    private final Label versionIdValue = new Label();
    private final Label mcVersionValue = new Label();
    private final Label loaderValue = new Label();
    private final Label javaValue = new Label("检测中…");
    private final Label gameDirValue = new Label();
    private final Label folderHint = new Label();

    private final Button versionFolderButton = new Button("打开版本文件夹");
    private final Button savesFolderButton = new Button("打开存档文件夹");
    private final Button modsFolderButton = new Button("打开 Mod 文件夹");
    private final Button repairButton = new Button("重新下载 / 补全文件（暂未实现）");

    private final VBox overviewPane;
    private final VBox placeholderPane;
    private final Label placeholderTitle = new Label();

    private Runnable onBack = () -> {
    };
    private LauncherService.InstalledVersion version;
    private Path versionDir;

    public VersionSettingsPage(LaunchController controller) {
        this.controller = controller;
        getStyleClass().add("version-settings-page");

        backButton.getStyleClass().add("back-button");
        backButton.setOnAction(e -> onBack.run());
        title.getStyleClass().add("page-title");
        HBox header = new HBox(14, backButton, title);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("page-header");

        // ===== 左侧导航 =====
        overviewNav.getStyleClass().addAll("page-nav-button", "page-nav-button-active");
        overviewNav.setOnAction(e -> selectNav(overviewNav));
        optionsNav.getStyleClass().add("page-nav-button");
        optionsNav.setOnAction(e -> {
            selectNav(optionsNav);
            placeholderTitle.setText("设置");
            showPlaceholder("该版本的独立设置（分辨率 / JVM 参数等）后续版本接入");
        });
        modsNav.getStyleClass().add("page-nav-button");
        modsNav.setOnAction(e -> {
            selectNav(modsNav);
            placeholderTitle.setText("Mod 管理");
            showPlaceholder("Mod 列表与启用/禁用后续版本接入；现在可以用「打开 Mod 文件夹」手动管理");
        });
        for (Button nav : new Button[]{overviewNav, optionsNav, modsNav}) {
            nav.setMaxWidth(Double.MAX_VALUE);
            nav.setAlignment(Pos.CENTER_LEFT);
        }
        VBox nav = new VBox(4, overviewNav, optionsNav, modsNav);
        nav.getStyleClass().add("page-nav");
        nav.setMinWidth(150);
        nav.setPrefWidth(150);
        nav.setMaxWidth(150);

        // ===== 右侧卡片 =====
        overviewPane = buildOverviewPane();
        placeholderPane = buildPlaceholderPane();

        ScrollPane scroll = new ScrollPane(overviewPane);
        scroll.getStyleClass().add("page-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        content.getChildren().addAll(scroll, placeholderPane);
        placeholderPane.setVisible(false);
        placeholderPane.setManaged(false);
        HBox.setHgrow(content, Priority.ALWAYS);

        HBox body = new HBox(18, nav, content);
        body.getStyleClass().add("page-body");
        VBox.setVgrow(body, Priority.ALWAYS);

        getChildren().addAll(header, body);
    }

    // ===== 构建 =====

    private VBox buildOverviewPane() {
        GridPane overviewGrid = new GridPane();
        overviewGrid.setHgap(20);
        overviewGrid.setVgap(9);
        overviewGrid.getStyleClass().add("info-grid");
        int row = 0;
        row = addRow(overviewGrid, row, "版本 ID", versionIdValue);
        row = addRow(overviewGrid, row, "MC 版本", mcVersionValue);
        row = addRow(overviewGrid, row, "加载器", loaderValue);
        row = addRow(overviewGrid, row, "需要 Java", javaValue);
        addRow(overviewGrid, row, "游戏目录", gameDirValue);

        VBox overviewCard = card("概览", overviewGrid);

        HBox folderRow = new HBox(10, versionFolderButton, savesFolderButton, modsFolderButton);
        folderRow.setAlignment(Pos.CENTER_LEFT);
        styleAction(versionFolderButton, "打开版本文件夹", this::openVersionFolder);
        styleAction(savesFolderButton, "打开存档文件夹", () -> openFolder("存档文件夹", instancePath("saves")));
        styleAction(modsFolderButton, "打开 Mod 文件夹", () -> openFolder("Mod 文件夹", instancePath("mods")));

        folderHint.getStyleClass().add("settings-hint");
        folderHint.setWrapText(true);
        folderHint.setMaxWidth(460);

        VBox shortcutsCard = card("快捷方式", folderRow, folderHint);

        repairButton.setDisable(true);
        repairButton.setMaxWidth(Double.MAX_VALUE);
        repairButton.setTooltip(new Tooltip("下一轮接入：调用 install 重新校验并补全缺失文件"));
        Label advancedHint = new Label("会重新校验版本文件并补全缺失项，计划下一轮接入");
        advancedHint.getStyleClass().add("settings-hint");
        advancedHint.setWrapText(true);
        advancedHint.setMaxWidth(460);
        VBox advancedCard = card("高级管理", repairButton, advancedHint);

        VBox pane = new VBox(14, overviewCard, shortcutsCard, advancedCard);
        pane.getStyleClass().add("page-cards");
        return pane;
    }

    private VBox buildPlaceholderPane() {
        Label hint = new Label();
        hint.getStyleClass().add("settings-hint");
        hint.setWrapText(true);
        hint.setMaxWidth(460);
        placeholderTitle.getStyleClass().add("card-title");
        VBox box = new VBox(10, placeholderTitle, hint);
        box.getStyleClass().add("page-placeholder");
        box.setAlignment(Pos.TOP_LEFT);
        pendingPlaceholderHint = hint;
        VBox pane = new VBox(14, box);
        pane.getStyleClass().add("page-cards");
        return pane;
    }

    private Label pendingPlaceholderHint;

    private void showPlaceholder(String text) {
        if (pendingPlaceholderHint != null) {
            pendingPlaceholderHint.setText(text);
        }
        placeholderPane.setVisible(true);
        placeholderPane.setManaged(true);
        // 内容区第一层是 scroll，这里把 scroll 藏起来显示占位
        for (var node : content.getChildren()) {
            if (node != placeholderPane) {
                node.setVisible(false);
                node.setManaged(false);
            }
        }
    }

    private void showOverview() {
        placeholderPane.setVisible(false);
        placeholderPane.setManaged(false);
        for (var node : content.getChildren()) {
            if (node != placeholderPane) {
                node.setVisible(true);
                node.setManaged(true);
            }
        }
    }

    private void selectNav(Button active) {
        for (Button nav : new Button[]{overviewNav, optionsNav, modsNav}) {
            nav.getStyleClass().remove("page-nav-button-active");
        }
        active.getStyleClass().add("page-nav-button-active");
        if (active == overviewNav) {
            showOverview();
        }
    }

    private VBox card(String titleText, javafx.scene.Node... children) {
        Label cardTitle = new Label(titleText);
        cardTitle.getStyleClass().add("card-title");
        VBox box = new VBox(10);
        box.getStyleClass().add("page-card");
        box.getChildren().add(cardTitle);
        box.getChildren().addAll(children);
        return box;
    }

    private static int addRow(GridPane grid, int row, String key, Label value) {
        Label keyLabel = new Label(key);
        keyLabel.getStyleClass().add("info-key");
        value.getStyleClass().add("info-value");
        value.setWrapText(true);
        value.setMaxWidth(460);
        grid.addRow(row, keyLabel, value);
        return row + 1;
    }

    private void styleAction(Button button, String text, Runnable action) {
        button.setText(text);
        button.getStyleClass().add("ghost-button");
        button.setOnAction(e -> action.run());
    }

    // ===== 对外 =====

    public void setOnBack(Runnable action) {
        this.onBack = action == null ? () -> {
        } : action;
    }

    public LauncherService.InstalledVersion version() {
        return version;
    }

    /** 打开该版本的设置页（预览脚本也会调用）。 */
    public void show(LauncherService.InstalledVersion target) {
        if (target == null) {
            return;
        }
        this.version = target;
        title.setText("版本设置 - " + target.displayName());

        versionIdValue.setText(target.id());
        mcVersionValue.setText(target.mcVersion());
        loaderValue.setText(target.isVanilla()
                ? "原版"
                : target.loaderType().displayName() + " " + target.loaderVersion());
        gameDirValue.setText(controller.gameDir().toString());

        Path root = controller.gameDir();
        versionDir = root.resolve("versions").resolve(target.id());
        boolean modded = target.loaderType() != null;
        boolean instance = modded
                || Files.isRegularFile(versionDir.resolve("options.txt"))
                || Files.isDirectory(versionDir.resolve("saves"))
                || Files.isDirectory(versionDir.resolve("mods"))
                || Files.isDirectory(versionDir.resolve("config"));
        Path instanceDir = instance ? versionDir : root;

        updateFolderButton(versionFolderButton, versionDir, "版本文件夹");
        updateFolderButton(savesFolderButton, instanceDir.resolve("saves"), "存档文件夹");
        updateFolderButton(modsFolderButton, instanceDir.resolve("mods"), "Mod 文件夹");
        folderHint.setText("存档 / Mod 文件夹不存在时为禁用状态（先启动一次游戏，或手动创建对应目录）");

        javaValue.setText("检测中…");
        controller.loadRequiredJava(target.id(),
                required -> javaValue.setText(required > 0 ? "Java " + required + " 或更高" : "未声明"),
                error -> javaValue.setText("未知"));

        selectNav(overviewNav);
        showOverview();
    }

    private void updateFolderButton(Button button, Path dir, String label) {
        boolean exists = dir != null && Files.isDirectory(dir);
        button.setDisable(!exists);
        button.setTooltip(new Tooltip(exists ? dir.toString() : label + "不存在：" + dir));
    }

    private Path instancePath(String child) {
        if (versionDir == null || version == null) {
            return null;
        }
        Path root = controller.gameDir();
        boolean modded = version.loaderType() != null;
        boolean instance = modded
                || Files.isRegularFile(versionDir.resolve("options.txt"))
                || Files.isDirectory(versionDir.resolve("saves"))
                || Files.isDirectory(versionDir.resolve("mods"))
                || Files.isDirectory(versionDir.resolve("config"));
        return (instance ? versionDir : root).resolve(child);
    }

    private void openVersionFolder() {
        openFolder("版本文件夹", versionDir);
    }

    private void openFolder(String label, Path dir) {
        if (dir == null || !Files.isDirectory(dir)) {
            folderHint.setText(label + "不存在：" + dir);
            return;
        }
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(dir.toFile());
                return;
            }
        } catch (Exception ignored) {
            // 回退到 explorer
        }
        try {
            new ProcessBuilder("explorer.exe", dir.toFile().getAbsolutePath()).start();
        } catch (Exception e) {
            folderHint.setText("打开失败：" + dir + "（" + e.getMessage() + "）");
        }
    }
}
