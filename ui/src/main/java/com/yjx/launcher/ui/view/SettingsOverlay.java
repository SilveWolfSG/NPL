package com.yjx.launcher.ui.view;

import com.yjx.launcher.ui.config.LauncherTheme;
import javafx.event.EventHandler;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Separator;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.DirectoryChooser;
import javafx.stage.Window;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * 设置面板：整窗浮层（不是独立窗口，方便截图与 ESC 关闭）。
 *
 * <p>包含四块：背景（更换 / 恢复默认，逻辑仍由 {@code BackgroundManager} 负责）、
 * 主题颜色（左栏底色，ColorPicker + 预设色块，浅色自动换深色文字）、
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
    private final TextField clientIdField = new TextField();
    private final Button saveClientId = new Button("保存");
    private final Label clientIdHint = new Label("在 Azure 门户注册公共客户端应用后，把「应用程序(客户端) ID」填这里");

    // ===== 主题：基础主题（浅色 / 深色） + 强调色 =====
    private final Button lightModeButton = new Button("浅色");
    private final Button darkModeButton = new Button("深色");
    private final HBox modeButtons = new HBox(8, lightModeButton, darkModeButton);
    private final ColorPicker themePicker = new ColorPicker(LauncherTheme.DEFAULT_COLOR);
    private final Button resetThemeButton = new Button("恢复默认配色");
    private final HBox themePresets = new HBox(8);
    private final Label themeHint = new Label("浅色 / 深色两套基础主题，强调色自定义，切换后立刻生效");
    private LauncherTheme.Mode themeMode = LauncherTheme.DEFAULT_MODE;
    private Color themeAccent = LauncherTheme.DEFAULT_COLOR;

    private ScrollPane scroller;
    private Path currentGameDir;
    private boolean syncingTheme;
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
    private Consumer<Color> onThemeColorChanged = color -> {
    };
    private Consumer<LauncherTheme.Mode> onThemeModeChanged = mode -> {
    };
    private Runnable onResetTheme = () -> {
    };
    private Consumer<String> onMicrosoftClientIdSaved = id -> {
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

        Region card = buildCard();
        StackPane.setAlignment(card, Pos.CENTER);

        getChildren().addAll(backdrop, card);
    }

    // ===== 构建 =====

    private Region buildCard() {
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

        // ----- 主题（基础主题 + 强调色） -----
        Label themeTitle = new Label("主题");
        themeTitle.getStyleClass().add("settings-section-title");

        lightModeButton.getStyleClass().add("mode-button");
        darkModeButton.getStyleClass().add("mode-button");
        lightModeButton.setOnAction(e -> selectThemeMode(LauncherTheme.Mode.LIGHT));
        darkModeButton.setOnAction(e -> selectThemeMode(LauncherTheme.Mode.DARK));
        modeButtons.setAlignment(Pos.CENTER_LEFT);

        themePicker.getStyleClass().add("theme-picker");
        themePicker.setOnAction(e -> {
            if (!syncingTheme) {
                selectAccent(themePicker.getValue());
            }
        });
        resetThemeButton.getStyleClass().add("ghost-button");
        resetThemeButton.setOnAction(e -> resetTheme());

        Label accentLabel = new Label("强调色");
        accentLabel.getStyleClass().add("settings-value");
        HBox themeRow = new HBox(10, modeButtons, accentLabel, themePicker, resetThemeButton);
        themeRow.setAlignment(Pos.CENTER_LEFT);

        for (String hex : LauncherTheme.ACCENT_PRESET_HEX) {
            Button swatch = new Button();
            swatch.getStyleClass().add("theme-swatch");
            swatch.setStyle("-fx-background-color: " + hex + ";");
            swatch.setTooltip(new Tooltip(hex));
            Color preset = LauncherTheme.fromHex(hex);
            swatch.setOnAction(e -> selectAccent(preset));
            themePresets.getChildren().add(swatch);
        }
        themePresets.setAlignment(Pos.CENTER_LEFT);
        themePresets.setSpacing(8);

        themeHint.getStyleClass().add("settings-hint");
        themeHint.setWrapText(true);
        themeHint.setMaxWidth(460);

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

        // ----- 微软登录（client_id） -----
        Label microsoftTitle = new Label("微软登录");
        microsoftTitle.getStyleClass().add("settings-section-title");

        clientIdField.getStyleClass().add("settings-field");
        clientIdField.setPromptText("Azure 应用（客户端）ID");
        clientIdField.setPrefWidth(360);
        clientIdField.setOnAction(e -> saveClientIdAction());

        saveClientId.getStyleClass().add("ghost-button");
        saveClientId.setOnAction(e -> saveClientIdAction());

        HBox clientIdRow = new HBox(10, clientIdField, saveClientId);
        clientIdRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(clientIdField, Priority.ALWAYS);

        clientIdHint.getStyleClass().add("settings-hint");
        clientIdHint.setWrapText(true);
        clientIdHint.setMaxWidth(460);

        VBox card = new VBox(14,
                titleRow,
                separator(),
                backgroundTitle, backgroundRow, backgroundHint,
                separator(),
                themeTitle, themeRow, themePresets, themeHint,
                separator(),
                gameDirTitle, gameDirRow, gameDirHint,
                separator(),
                memoryTitle, memoryRow, memoryHint,
                separator(),
                microsoftTitle, clientIdRow, clientIdHint);
        card.getStyleClass().add("settings-card");
        card.setMaxWidth(560);

        // 区块变多后卡片会超过窗口高度，套一层滚动（窗口小时也能看到「微软登录」）
        ScrollPane scroll = new ScrollPane(card);
        scroll.getStyleClass().add("settings-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scroll.setMaxWidth(566);
        scroll.setMaxHeight(664);
        scroll.setPrefViewportWidth(540);
        scroll.setPrefViewportHeight(600);
        this.scroller = scroll;
        return scroll;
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

    public void setOnThemeColorChanged(Consumer<Color> action) {
        this.onThemeColorChanged = action == null ? color -> {
        } : action;
    }

    /** 基础主题切换回调（浅色 / 深色）。 */
    public void setOnThemeModeChanged(Consumer<LauncherTheme.Mode> action) {
        this.onThemeModeChanged = action == null ? mode -> {
        } : action;
    }

    public void setOnResetTheme(Runnable action) {
        this.onResetTheme = action == null ? () -> {
        } : action;
    }

    public void setOnMicrosoftClientIdSaved(Consumer<String> action) {
        this.onMicrosoftClientIdSaved = action == null ? id -> {
        } : action;
    }

    /** 把已保存的 client_id 填进输入框（启动时同步）。 */
    public void setMicrosoftClientId(String clientId) {
        clientIdField.setText(clientId == null ? "" : clientId);
    }

    /** 滚到卡片底部（预览截图 / 外部定位「微软登录」区块用）。 */
    public void scrollToBottom() {
        if (scroller != null) {
            scroller.setVvalue(1.0);
        }
    }

    /** 输入框里的 client_id（去空白，可能为空串）。 */
    public String microsoftClientId() {
        String text = clientIdField.getText();
        return text == null ? "" : text.strip();
    }

    /** 外层保存成功后回调：把提示改成「已保存」。 */
    public void markClientIdSaved() {
        String id = microsoftClientId();
        clientIdHint.setText(id.isEmpty()
                ? "已清除 client_id；点「正版登录」会先提示去填写"
                : "已保存 client_id（" + shortenClientId(id) + "）");
    }

    private static String shortenClientId(String id) {
        return id.length() <= 16 ? id : id.substring(0, 12) + "\u2026";
    }

    /** 同步当前主题（基础主题 + 强调色）到控件（不触发回调，避免启动时反复写配置）。 */
    public void setTheme(LauncherTheme.Mode mode, Color color) {
        syncingTheme = true;
        try {
            themeMode = mode == null ? LauncherTheme.DEFAULT_MODE : mode;
            themeAccent = color == null ? LauncherTheme.accentFor(themeMode) : color;
            themePicker.setValue(themeAccent);
            lightModeButton.getStyleClass().remove("mode-button-active");
            darkModeButton.getStyleClass().remove("mode-button-active");
            (themeMode.isLight() ? lightModeButton : darkModeButton)
                    .getStyleClass().add("mode-button-active");
        } finally {
            syncingTheme = false;
        }
    }

    /** 兼容旧入口：只同步强调色。 */
    public void setThemeColor(Color color) {
        setTheme(themeMode, color);
    }

    public Color themeColor() {
        return themeAccent;
    }

    public LauncherTheme.Mode themeMode() {
        return themeMode;
    }

    /** 选基础主题（浅色 / 深色），立即生效。 */
    public void selectThemeMode(LauncherTheme.Mode mode) {
        LauncherTheme.Mode target = mode == null ? LauncherTheme.DEFAULT_MODE : mode;
        setTheme(target, themeAccent);
        themeHint.setText("已切到" + (target.isLight() ? "浅色主题" : "深色主题")
                + "（立刻生效，不用重启）");
        onThemeModeChanged.accept(target);
    }

    /** 选强调色（预设色块 / ColorPicker / 预览脚本都走这里），立即生效。 */
    public void selectAccent(Color color) {
        setTheme(themeMode, color == null ? LauncherTheme.accentFor(themeMode) : color);
        themeHint.setText("强调色 " + LauncherTheme.toHex(themeAccent) + " 已应用");
        onThemeColorChanged.accept(themeAccent);
    }

    /** 兼容旧入口：选一个颜色 = 选强调色。 */
    public void selectThemeColor(Color color) {
        selectAccent(color);
    }

    /** 恢复默认配色（当前基础主题 + 它的默认强调色），删配置键由外层负责。 */
    public void resetTheme() {
        themeAccent = LauncherTheme.accentFor(themeMode);
        setTheme(themeMode, themeAccent);
        themeHint.setText("已恢复默认配色（" + (themeMode.isLight() ? "浅色" : "深色")
                + "主题 + " + LauncherTheme.toHex(themeAccent) + "）");
        onThemeColorChanged.accept(themeAccent);
        onResetTheme.run();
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
        themeHint.setText("浅色 / 深色两套基础主题，强调色自定义，切换后立刻生效");
        clientIdHint.setText("在 Azure 门户注册公共客户端应用后，把「应用程序(客户端) ID」填这里");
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

    /** 「保存」按钮：把输入框内容交给外层写配置。 */
    private void saveClientIdAction() {
        onMicrosoftClientIdSaved.accept(microsoftClientId());
    }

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
