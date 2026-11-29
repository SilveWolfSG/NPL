package com.yjx.launcher.ui.view;

import com.yjx.launcher.crash.CrashAnalyzer;
import com.yjx.launcher.ui.config.UiTheme;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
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
import java.util.function.Supplier;

/**
 * 游戏崩溃弹窗：展示 {@link CrashAnalyzer} 的分析结论 + 日志片段，
 * 并提供「保存完整日志」「复制错误信息」。
 *
 * <p>「保存完整日志」由外层（AppShell）注入：它知道版本 / Java / 内存等环境信息，
 * 生成带 Mod 列表的完整报告文件，玩家直接把这个文件发给别人就能排查。</p>
 */
public final class CrashReportDialog {

    private final Stage stage = new Stage();
    private final Label titleLabel = new Label("游戏崩溃了");
    private final Label causeLabel = new Label();
    private final Label reasonLabel = new Label();
    private final TextArea snippetArea = new TextArea();
    private final Label statusLabel = new Label(" ");
    private final Button saveButton = new Button("保存完整日志");
    private final Button copyButton = new Button("复制错误信息");
    private final Button closeButton = new Button("关闭");
    private final CrashAnalyzer.Analysis analysis;
    private final Supplier<Path> saveAction;
    private double dragX;
    private double dragY;

    public CrashReportDialog(Window owner, CrashAnalyzer.Analysis analysis, Supplier<Path> saveAction) {
        this.analysis = analysis;
        this.saveAction = saveAction == null ? () -> null : saveAction;

        buildUi();

        Scene scene = new Scene(buildRoot(), 660, 540);
        String css = UiTheme.stylesheet();
        if (css != null) {
            scene.getStylesheets().add(css);
        }
        UiTheme.decorate(scene.getRoot());

        stage.initOwner(owner);
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.initStyle(StageStyle.UNDECORATED);
        stage.setTitle("游戏崩溃了");
        stage.setResizable(false);
        stage.setScene(scene);

        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                close();
            }
        });
    }

    public void show() {
        stage.show();
    }

    public void close() {
        if (stage.isShowing()) {
            stage.close();
        }
    }

    public Stage stage() {
        return stage;
    }

    // ===== UI =====

    private void buildUi() {
        titleLabel.getStyleClass().add("dialog-title");

        causeLabel.setText(analysis == null ? "游戏崩溃" : analysis.title());
        causeLabel.getStyleClass().add("crash-cause");
        causeLabel.setWrapText(true);
        causeLabel.setMaxWidth(Double.MAX_VALUE);

        reasonLabel.setText(analysis == null ? "" : analysis.reason());
        reasonLabel.getStyleClass().add("dialog-hint");
        reasonLabel.setWrapText(true);
        reasonLabel.setMaxWidth(Double.MAX_VALUE);

        snippetArea.setEditable(false);
        snippetArea.setWrapText(false);
        snippetArea.getStyleClass().add("crash-log");
        String snippet = analysis == null ? "" : analysis.logSnippet();
        snippetArea.setText(snippet.isBlank() ? "（没有可展示的日志片段）" : snippet);
        snippetArea.setPrefRowCount(12);

        statusLabel.getStyleClass().add("dialog-hint");
        statusLabel.setWrapText(true);
        statusLabel.setMaxWidth(Double.MAX_VALUE);
        statusLabel.setMinHeight(16);

        saveButton.getStyleClass().add("primary-button");
        saveButton.setOnAction(e -> saveFullLog());
        copyButton.getStyleClass().add("ghost-button");
        copyButton.setOnAction(e -> copyMessage());
        closeButton.getStyleClass().add("ghost-button");
        closeButton.setOnAction(e -> close());
    }

    private StackPane buildRoot() {
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox buttons = new HBox(10, saveButton, copyButton, spacer, closeButton);
        buttons.setAlignment(Pos.CENTER_LEFT);

        VBox card = new VBox(12, titleLabel, causeLabel, reasonLabel, snippetArea, statusLabel, buttons);
        card.getStyleClass().add("dialog-card");
        card.setPadding(new Insets(22, 24, 18, 24));
        card.setMaxWidth(600);

        StackPane root = new StackPane(card);
        root.getStyleClass().add("dialog-root");
        root.setPickOnBounds(true);
        return root;
    }

    /** 生成完整日志文件（带环境信息 + 崩溃报告 + Mod 列表），显示保存路径。 */
    private void saveFullLog() {
        saveButton.setDisable(true);
        statusLabel.setText("正在生成完整日志…");
        Thread worker = new Thread(() -> {
            Path saved = null;
            String error = null;
            try {
                saved = saveAction.get();
            } catch (Throwable t) {
                error = t.getMessage() == null ? t.toString() : t.getMessage();
            }
            Path finalSaved = saved;
            String finalError = error;
            Platform.runLater(() -> {
                saveButton.setDisable(false);
                if (finalSaved != null) {
                    statusLabel.setText("已保存完整日志：" + finalSaved);
                } else {
                    statusLabel.setText("保存失败：" + (finalError == null ? "未知原因" : finalError));
                }
            });
        }, "npl-crash-save");
        worker.setDaemon(true);
        worker.start();
    }

    private void copyMessage() {
        StringBuilder text = new StringBuilder();
        if (analysis != null) {
            text.append("【崩溃原因】").append(analysis.title()).append('\n')
                    .append(analysis.reason()).append('\n')
                    .append("【日志片段】\n").append(analysis.logSnippet()).append('\n');
        } else {
            text.append("游戏崩溃\n");
        }
        ClipboardContent content = new ClipboardContent();
        content.putString(text.toString());
        Clipboard.getSystemClipboard().setContent(content);
        statusLabel.setText("错误信息已复制到剪贴板");
    }
}
