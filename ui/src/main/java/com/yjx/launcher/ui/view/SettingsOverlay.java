package com.yjx.launcher.ui.view;

import javafx.event.EventHandler;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Separator;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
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
 * 设置面板：整窗浮层（不是独立窗口，方便截图与 ESC 关闭）。
 *
 * <p>包含三块：背景（更换 / 恢复默认，逻辑仍由 {@code BackgroundManager} 负责）、
 * 游戏目录（只读展示 + 切换）、内存（-Xmx，写回 LaunchController 并持久化）。
 * 点击遮罩、按 ESC 或点「关闭」都会收起。</p>
 */
public final class SettingsOverlay extends StackPane {

    public static final int MEMORY_MIN = 512;
    public static final int MEMORY_MAX = 32768;

    private final Label gameDirValue = new Label();
    private final TextField memoryField = new TextField();
    private final Label memoryHint = new Label("单位 MB（-Xmx），下次启动游戏生效");
    private final Button chooseGameDirButton = new Button("切换目录");
    private final Button changeBackground = new Button("更换背景");
    private final Button resetBackground = new Button("恢复默认背景");
    private final Button applyMemory = new Button("应用");

    private Path currentGameDir;
    private Runnable onClose = () -> {
    };
    private Consumer<Path> onGameDirChosen = path -> {
    };
    private Consumer<Integer> onMemoryChanged = mb -> {
    };
    private Runnable onChangeBackground = () -> {
    };
    private Runnable onResetBackground = () -> {
    };

    private final EventHandler<KeyEvent> escHandler = event -> {
        if (event.getCode() == KeyCode.ESCAPE) {
            close();
            event.consume();
        }
    };

    public SettingsOverlay() {
        getStyleClass().add("settings-overlay");
        setVisible(false);
        setManaged(false);

        Region backdrop = new Region();
        backdrop.getStyleClass().add("settings-backdrop");
        backdrop.setOnMouseClicked(e -> close());

        VBox card = buildCard();
        StackPane.setAlignment(card, Pos.CENTER);

        getChildren().addAll(backdrop, card);
    }

    // ===== 构建 =====

    private VBox buildCard() {
        Label title = new Label("设置");
        title.getStyleClass().add("settings-title");

        Region titleSpacer = new Region();
        HBox.setHgrow(titleSpacer, Priority.ALWAYS);
        Button closeButton = new Button("关闭");
        closeButton.getStyleClass().add("ghost-button");
        closeButton.setOnAction(e -> close());
        HBox titleRow = new HBox(12, title, titleSpacer, closeButton);
        titleRow.setAlignment(Pos.CENTER_LEFT);

        // ----- 背景 -----
        Label backgroundTitle = new Label("背景");
        backgroundTitle.getStyleClass().add("settings-section-title");

        changeBackground.getStyleClass().add("ghost-button");
        changeBackground.setOnAction(e -> onChangeBackground.run());
        resetBackground.getStyleClass().add("ghost-button");
        resetBackground.setOnAction(e -> onResetBackground.run());
        HBox backgroundRow = new HBox(10, changeBackground, resetBackground);
        backgroundRow.setAlignment(Pos.CENTER_LEFT);

        Label backgroundHint = new Label("选一张图会按窗口比例铺满；恢复默认回到内置背景图");
        backgroundHint.getStyleClass().add("settings-hint");
        backgroundHint.setWrapText(true);
        backgroundHint.setMaxWidth(460);

        // ----- 游戏目录 -----
        Label gameDirTitle = new Label("游戏目录");
        gameDirTitle.getStyleClass().add("settings-section-title");

        gameDirValue.getStyleClass().add("settings-value");
        gameDirValue.setWrapText(true);
        gameDirValue.setMaxWidth(460);

        chooseGameDirButton.getStyleClass().add("ghost-button");
        chooseGameDirButton.setOnAction(e -> pickGameDir());
        HBox gameDirRow = new HBox(10, gameDirValue, chooseGameDirButton);
        gameDirRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(gameDirValue, Priority.ALWAYS);

        Label gameDirHint = new Label("切换后立刻重建启动服务，已安装版本与下载中心都会重新加载");
        gameDirHint.getStyleClass().add("settings-hint");
        gameDirHint.setWrapText(true);
        gameDirHint.setMaxWidth(460);

        // ----- 内存 -----
        Label memoryTitle = new Label("内存");
        memoryTitle.getStyleClass().add("settings-section-title");

        memoryField.getStyleClass().add("settings-field");
        memoryField.setPrefWidth(120);
        memoryField.setPromptText(MEMORY_MIN + " ~ " + MEMORY_MAX);
        memoryField.setOnAction(e -> applyMemoryValue());

        applyMemory.getStyleClass().add("ghost-button");
        applyMemory.setOnAction(e -> applyMemoryValue());

        HBox memoryRow = new HBox(10, memoryField, applyMemory);
        memoryRow.setAlignment(Pos.CENTER_LEFT);

        memoryHint.getStyleClass().add("settings-hint");
        memoryHint.setWrapText(true);
        memoryHint.setMaxWidth(460);

        VBox card = new VBox(14,
                titleRow,
                separator(),
                backgroundTitle, backgroundRow, backgroundHint,
                separator(),
                gameDirTitle, gameDirRow, gameDirHint,
                separator(),
                memoryTitle, memoryRow, memoryHint);
        card.getStyleClass().add("settings-card");
        card.setMaxWidth(560);
        card.setMaxHeight(Region.USE_PREF_SIZE);
        return card;
    }

    private static Separator separator() {
        Separator separator = new Separator();
        separator.getStyleClass().add("soft-divider");
        return separator;
    }

    // ===== 对外接线 =====

    public void setOnClose(Runnable action) {
        this.onClose = action == null ? () -> {
        } : action;
    }

    public void setOnGameDirChosen(Consumer<Path> action) {
        this.onGameDirChosen = action == null ? path -> {
        } : action;
    }

    public void setOnMemoryChanged(Consumer<Integer> action) {
        this.onMemoryChanged = action == null ? mb -> {
        } : action;
    }

    public void setOnChangeBackground(Runnable action) {
        this.onChangeBackground = action == null ? () -> {
        } : action;
    }

    public void setOnResetBackground(Runnable action) {
        this.onResetBackground = action == null ? () -> {
        } : action;
    }

    public void setGameDir(String path) {
        gameDirValue.setText(path);
        if (path != null && !path.isBlank()) {
            try {
                currentGameDir = Path.of(path);
            } catch (RuntimeException ignored) {
                currentGameDir = null;
            }
        }
    }

    public void setMemoryMb(int mb) {
        memoryField.setText(String.valueOf(mb));
    }

    /** 安装/启动进行中禁用「切换目录」。 */
    public void setGameDirSwitchEnabled(boolean enabled) {
        chooseGameDirButton.setDisable(!enabled);
    }

    // ===== 开关 =====

    public boolean isOpen() {
        return isVisible();
    }

    public void open() {
        setVisible(true);
        setManaged(true);
        toFront();
        if (getScene() != null) {
            getScene().addEventFilter(KeyEvent.KEY_PRESSED, escHandler);
        }
        memoryHint.setText("单位 MB（-Xmx），下次启动游戏生效");
    }

    public void close() {
        if (!isVisible()) {
            return;
        }
        if (getScene() != null) {
            getScene().removeEventFilter(KeyEvent.KEY_PRESSED, escHandler);
        }
        setVisible(false);
        setManaged(false);
        onClose.run();
    }

    // ===== 内部动作 =====

    /** 应用内存输入框的值（「应用」按钮的动作，预览脚本也会调用）。 */
    public void applyMemoryValue() {
        String text = memoryField.getText() == null ? "" : memoryField.getText().strip();
        int mb;
        try {
            mb = Integer.parseInt(text);
        } catch (NumberFormatException e) {
            memoryHint.setText("请输入 " + MEMORY_MIN + " ~ " + MEMORY_MAX + " 之间的整数");
            return;
        }
        if (mb < MEMORY_MIN || mb > MEMORY_MAX) {
            memoryHint.setText("请输入 " + MEMORY_MIN + " ~ " + MEMORY_MAX + " 之间的整数");
            return;
        }
        onMemoryChanged.accept(mb);
        memoryHint.setText("已设为 " + mb + " MB（下次启动游戏生效）");
    }

    private void pickGameDir() {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("选择 .minecraft 目录");
        if (currentGameDir != null && Files.isDirectory(currentGameDir)) {
            chooser.setInitialDirectory(currentGameDir.toFile());
        }
        Window owner = getScene() == null ? null : getScene().getWindow();
        File chosen = chooser.showDialog(owner);
        if (chosen != null) {
            onGameDirChosen.accept(chosen.toPath());
        }
    }
}
