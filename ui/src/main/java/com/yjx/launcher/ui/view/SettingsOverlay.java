package com.yjx.launcher.ui.view;

import com.yjx.launcher.launch.LaunchBuilder;
import com.yjx.launcher.net.DownloadSource;
import com.yjx.launcher.ui.config.LaunchSettings;
import com.yjx.launcher.ui.config.LauncherTheme;
import com.yjx.launcher.ui.config.MemoryPlanner;
import javafx.event.EventHandler;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Separator;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleGroup;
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
 * <p>双列布局：左列是「启动参数」（内存 / GC 档位 / JVM 参数 / 游戏参数 / 微软 client_id），
 * 右列是「启动器行为」（窗口大小 / 可见性 / 进程优先级 / 高性能显卡 / 背景 / 主题 / 游戏目录）。
 * 控件变多后单列会拖成一长条，双列在 1180x720 里基本能一眼看完。</p>
 *
 * <p>所有控件都<b>立刻</b>把当前快照交给 {@code onLaunchSettingsChanged}，
 * 由外层写进配置并更新提示；下一次点启动就用新值，不需要重启启动器。
 * 点击遮罩、按 ESC 或点「关闭」都会收起（收起前会把输入框里的文本也提交一次）。</p>
 */
public final class SettingsOverlay extends StackPane {

    /**
     * 下载源设置快照：原版 / Mod 各一套（模式 + 自定义镜像根）。
     *
     * <p>只是控件到外层的传值结构，真正的静态状态在 core 的
     * {@link com.yjx.launcher.net.DownloadSource} 里。</p>
     */
    public record DownloadSourceValues(DownloadSource.Mode mojangMode,
                                       String mojangBase,
                                       DownloadSource.Mode modMode,
                                       String modBase) {
    }

    public static final int MEMORY_MIN = 512;
    public static final int MEMORY_MAX = 32768;

    private final Label gameDirValue = new Label();
    /** 已添加进启动器的游戏目录（内联列表，不用弹层，避免浮出面板）。 */
    private final VBox gameDirHistoryList = new VBox(4);
    /** 微软登录 client_id（留空 = 内置公共 ID）。 */
    private final TextField clientIdField = new TextField();
    /** client_id 输入防抖：每次按键都写配置会做 fsync 原子写，放 JavaFX 线程上会让输入卡顿。 */
    private final javafx.animation.PauseTransition clientIdSaveDelay =
            new javafx.animation.PauseTransition(javafx.util.Duration.millis(300));
    private String committedClientId = "";
    private boolean syncingClientId;
    private final TextField memoryField = new TextField();
    private final Label memorySummary = new Label();
    private final Label memoryHint = new Label("单位 MB（-Xmx），下次启动游戏生效");
    private final Button chooseGameDirButton = new Button("添加目录");
    private final Button changeBackground = new Button("更换背景");
    private final Button resetBackground = new Button("恢复默认背景");
    private final Button applyMemory = new Button("应用");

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

    // ===== 启动参数（PCL 那批设置） =====
    private final RadioButton ramAuto = new RadioButton("自动配置");
    private final RadioButton ramCustom = new RadioButton("自定义");
    private final ComboBox<LaunchSettings.GcMode> gcModeBox = new ComboBox<>();
    private final Label gcHint = new Label();
    private final TextArea jvmArgsArea = new TextArea();
    private final TextField gameArgsField = new TextField();
    private final ComboBox<LaunchSettings.WindowType> windowTypeBox = new ComboBox<>();
    private final TextField windowWidthField = new TextField();
    private final TextField windowHeightField = new TextField();
    private final Label windowHint = new Label();
    private final ComboBox<LaunchSettings.Visibility> visibilityBox = new ComboBox<>();
    private final ComboBox<LaunchSettings.Priority> priorityBox = new ComboBox<>();
    private final CheckBox gpuCheck = new CheckBox("使用高性能显卡（Windows 图形设置）");

    // ===== 下载源（原版 / Mod 各自一套：模式 + 自定义镜像根）=====
    private final ComboBox<DownloadSource.Mode> mojangSourceBox = new ComboBox<>();
    private final TextField mojangSourceBaseField = new TextField();
    private final ComboBox<DownloadSource.Mode> modSourceBox = new ComboBox<>();
    private final TextField modSourceBaseField = new TextField();
    private final Label downloadSourceHint = new Label();
    private boolean syncingDownloadSource;

    private ScrollPane scroller;
    private Path currentGameDir;
    private boolean syncingTheme;
    private boolean syncingSettings;
    /** 自定义模式下的内存值；自动模式下输入框显示建议值，但这里保留手动值。 */
    private int customMemoryMb = 4096;
    private long totalMemoryMb = MemoryPlanner.totalMemoryMb();
    private int modsCount;

    private Runnable onClose = () -> {
    };
    private Consumer<Path> onGameDirChosen = path -> {
    };
    private Consumer<String> onMicrosoftClientIdChanged = id -> {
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
    private Consumer<LaunchSettings.Values> onLaunchSettingsChanged = values -> {
    };
    private Consumer<DownloadSourceValues> onDownloadSourceChanged = values -> {
    };

    private final EventHandler<KeyEvent> escHandler = event -> {
        if (event.getCode() == KeyCode.ESCAPE) {
            close();
            event.consume();
        }
    };

    public SettingsOverlay() {
        getStyleClass().add("settings-overlay");
        // 现在是右侧抽屉的内容：常驻可见，显隐/动画由外层 RightDrawer 控制
        setVisible(true);
        setManaged(true);

        Region card = buildCard();
        StackPane.setAlignment(card, Pos.TOP_CENTER);
        getChildren().addAll(card);
    }

    // ===== 构建 =====

    private Region buildCard() {
        // 标题/关闭由外层 RightDrawer 的 header 提供，这里不再重复
        // 分类：启动参数 / 下载与账号 / 外观与行为（下载源和微软登录不是启动参数，单独一页）
        javafx.scene.control.ToggleButton paramTab = new javafx.scene.control.ToggleButton("启动参数");
        javafx.scene.control.ToggleButton accountTab = new javafx.scene.control.ToggleButton("下载与账号");
        javafx.scene.control.ToggleButton appearanceTab = new javafx.scene.control.ToggleButton("外观与行为");
        paramTab.getStyleClass().add("settings-tab");
        accountTab.getStyleClass().add("settings-tab");
        appearanceTab.getStyleClass().add("settings-tab");
        paramTab.setSelected(true);
        HBox tabs = new HBox(8, paramTab, accountTab, appearanceTab);

        VBox paramPage = new VBox(6,
                buildMemorySection(),
                divider(),
                buildGcSection(),
                divider(),
                buildJvmSection(),
                divider(),
                buildGameArgsSection(),
                divider(),
                buildGpuSection(),
                divider(),
                buildLanguageSection());
        VBox accountPage = new VBox(6,
                buildDownloadSourceSection(),
                divider(),
                buildClientIdSection());
        VBox appearancePage = new VBox(6,
                buildWindowSection(),
                divider(),
                buildLauncherBehaviorSection(),
                divider(),
                buildBackgroundSection(),
                divider(),
                buildThemeSection());
        paramPage.setPrefWidth(430);
        accountPage.setPrefWidth(430);
        appearancePage.setPrefWidth(430);

        javafx.scene.control.ToggleGroup tabGroup = new javafx.scene.control.ToggleGroup();
        paramTab.setToggleGroup(tabGroup);
        accountTab.setToggleGroup(tabGroup);
        appearanceTab.setToggleGroup(tabGroup);
        java.util.List<javafx.scene.control.ToggleButton> tabList =
                java.util.List.of(paramTab, accountTab, appearanceTab);
        java.util.List<VBox> pageList = java.util.List.of(paramPage, accountPage, appearancePage);
        for (int i = 0; i < tabList.size(); i++) {
            int index = i;
            tabList.get(i).setOnAction(e -> switchSettingsPage(tabList, pageList, index));
        }

        StackPane pageStack = new StackPane(paramPage, accountPage, appearancePage);
        pageStack.setAlignment(Pos.TOP_LEFT);
        accountPage.setVisible(false);
        accountPage.setManaged(false);
        appearancePage.setVisible(false);
        appearancePage.setManaged(false);

        VBox card = new VBox(10, tabs, separator(), pageStack);
        card.getStyleClass().add("settings-card");
        card.setMaxWidth(946);

        // 区块变多后卡片可能超过窗口高度，套一层滚动（窗口小时也能看到全部设置）
        ScrollPane scroll = new ScrollPane(card);
        scroll.getStyleClass().add("settings-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scroll.setMaxWidth(952);
        scroll.setMaxHeight(680);
        scroll.setPrefViewportWidth(940);
        scroll.setPrefViewportHeight(650);
        this.scroller = scroll;
        return scroll;
    }

    /** 切换设置分页（0 启动参数 / 1 下载与账号 / 2 外观与行为）。 */
    private static void switchSettingsPage(java.util.List<javafx.scene.control.ToggleButton> tabs,
                                           java.util.List<VBox> pages, int index) {
        for (int i = 0; i < tabs.size(); i++) {
            tabs.get(i).setSelected(i == index);
            VBox page = pages.get(i);
            page.setVisible(i == index);
            page.setManaged(i == index);
        }
    }

    private VBox buildMemorySection() {
        Label title = sectionTitle("内存");

        ToggleGroup ramGroup = new ToggleGroup();
        ramAuto.setToggleGroup(ramGroup);
        ramCustom.setToggleGroup(ramGroup);
        ramAuto.getStyleClass().add("settings-radio");
        ramCustom.getStyleClass().add("settings-radio");
        ramAuto.setOnAction(e -> {
            refreshMemoryDisplay();
            emitSettings();
        });
        ramCustom.setOnAction(e -> {
            refreshMemoryDisplay();
            emitSettings();
        });
        HBox modeRow = row(14, ramAuto, ramCustom);

        memoryField.getStyleClass().add("settings-field");
        memoryField.setPrefWidth(96);
        memoryField.setPromptText(MEMORY_MIN + " ~ " + MEMORY_MAX);
        memoryField.setOnAction(e -> applyMemoryValue());
        memoryField.focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                applyMemoryValue();
            }
        });

        applyMemory.getStyleClass().add("ghost-button");
        applyMemory.setOnAction(e -> applyMemoryValue());

        HBox memoryRow = row(10, memoryField, fieldLabel("MB"), applyMemory);

        memorySummary.getStyleClass().add("settings-value");
        memoryHint.getStyleClass().add("settings-hint");
        memoryHint.setWrapText(true);
        memoryHint.setMaxWidth(410);

        VBox section = new VBox(4, title, modeRow, memoryRow, memorySummary, memoryHint);
        refreshMemoryDisplay();
        return section;
    }

    private VBox buildGcSection() {
        Label title = sectionTitle("GC 档位");

        gcModeBox.getItems().setAll(LaunchSettings.GcMode.values());
        gcModeBox.getStyleClass().add("settings-combo");
        gcModeBox.setPrefWidth(268);
        gcModeBox.setOnAction(e -> {
            refreshGcHint();
            emitSettings();
        });

        gcHint.getStyleClass().add("settings-hint");
        gcHint.setWrapText(true);
        gcHint.setMaxWidth(410);
        refreshGcHint();

        return new VBox(4, title, row(10, gcModeBox), gcHint);
    }

    private VBox buildJvmSection() {
        Label title = sectionTitle("JVM 参数");

        jvmArgsArea.getStyleClass().add("settings-textarea");
        jvmArgsArea.setPrefRowCount(3);
        jvmArgsArea.setWrapText(true);
        jvmArgsArea.setPrefWidth(410);
        jvmArgsArea.focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                emitSettings();
            }
        });

        Button recommend = new Button("填入新手推荐参数");
        recommend.getStyleClass().add("ghost-button");
        recommend.setOnAction(e -> {
            jvmArgsArea.setText(LaunchSettings.RECOMMENDED_JVM_ARGS);
            emitSettings();
        });

        Label hint = hint("默认留空（不适用所有人）。不确定填什么时点下方按钮，一键填入崩溃堆栈 + Forge 兼容参数。");
        hint.setMaxWidth(410);
        return new VBox(4, title, jvmArgsArea, recommend, hint);
    }

    private VBox buildGameArgsSection() {
        Label title = sectionTitle("游戏参数");

        gameArgsField.getStyleClass().add("settings-field");
        gameArgsField.setPromptText("例如 --demo，或 ${game_directory}");
        gameArgsField.setPrefWidth(410);
        gameArgsField.setOnAction(e -> emitSettings());
        gameArgsField.focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                emitSettings();
            }
        });

        Label hint = hint("追加到游戏参数末尾，支持 ${game_directory} 等变量。");
        hint.setMaxWidth(410);
        return new VBox(4, title, gameArgsField, hint);
    }

    private VBox buildWindowSection() {
        Label title = sectionTitle("窗口大小");

        windowTypeBox.getItems().setAll(LaunchSettings.WindowType.values());
        windowTypeBox.getStyleClass().add("settings-combo");
        windowTypeBox.setPrefWidth(160);
        windowTypeBox.setOnAction(e -> {
            refreshWindowControls();
            emitSettings();
        });

        windowWidthField.getStyleClass().add("settings-field");
        windowWidthField.setPrefWidth(64);
        windowWidthField.setOnAction(e -> emitSettings());
        windowHeightField.getStyleClass().add("settings-field");
        windowHeightField.setPrefWidth(64);
        windowHeightField.setOnAction(e -> emitSettings());
        windowWidthField.focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                emitSettings();
            }
        });
        windowHeightField.focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                emitSettings();
            }
        });

        HBox sizeRow = row(8, windowTypeBox, fieldLabel("宽"), windowWidthField,
                fieldLabel("高"), windowHeightField);

        windowHint.getStyleClass().add("settings-hint");
        windowHint.setWrapText(true);
        windowHint.setMaxWidth(410);
        refreshWindowControls();

        return new VBox(4, title, sizeRow, windowHint);
    }

    private VBox buildLauncherBehaviorSection() {
        Label title = sectionTitle("启动器行为");

        visibilityBox.getItems().setAll(LaunchSettings.Visibility.values());
        visibilityBox.getStyleClass().add("settings-combo");
        visibilityBox.setPrefWidth(190);
        visibilityBox.setOnAction(e -> emitSettings());

        priorityBox.getItems().setAll(LaunchSettings.Priority.values());
        priorityBox.getStyleClass().add("settings-combo");
        priorityBox.setPrefWidth(130);
        priorityBox.setOnAction(e -> emitSettings());

        HBox row = row(10,
                fieldLabel("可见性"), visibilityBox,
                fieldLabel("优先级"), priorityBox);

        Label hint = hint("隐藏时游戏退出后自动重新打开；「中」是系统默认优先级。");
        return new VBox(4, title, row, hint);
    }

    private VBox buildGpuSection() {
        Label title = sectionTitle("显卡");

        gpuCheck.getStyleClass().add("settings-check");
        gpuCheck.setOnAction(e -> emitSettings());

        Label hint = hint("启动前写入 HKCU\\...\\DirectX\\UserGpuPreferences，失败静默。");
        return new VBox(4, title, gpuCheck, hint);
    }

    private VBox buildBackgroundSection() {
        Label title = sectionTitle("背景");

        changeBackground.getStyleClass().add("ghost-button");
        changeBackground.setOnAction(e -> onChangeBackground.run());
        resetBackground.getStyleClass().add("ghost-button");
        resetBackground.setOnAction(e -> onResetBackground.run());
        HBox backgroundRow = row(10, changeBackground, resetBackground);

        return new VBox(4, title, backgroundRow);
    }

    /** 语言：新下载的版本自动设成简体中文（默认开）。 */
    private VBox buildLanguageSection() {
        Label title = sectionTitle("语言");

        javafx.scene.control.CheckBox chineseCheck =
                new javafx.scene.control.CheckBox("新下载版本默认简体中文");
        chineseCheck.getStyleClass().add("settings-check");
        chineseCheck.setSelected(com.yjx.launcher.ui.config.LauncherConfig.defaultChinese());
        chineseCheck.setOnAction(e -> {
            com.yjx.launcher.ui.config.LauncherConfig.saveDefaultChinese(chineseCheck.isSelected());
        });
        Label hint = hint("新下载的版本自动把游戏目录 options.txt 的语言设成简体中文，"
                + "第一次启动就是中文（不会先弹语言选择界面）。已安装的旧版本不受影响。");
        return new VBox(4, title, chineseCheck, hint);
    }

    private VBox buildThemeSection() {
        Label title = sectionTitle("主题");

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
        HBox themeRow = row(10, modeButtons, accentLabel, themePicker, resetThemeButton);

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
        themeHint.setMaxWidth(410);

        return new VBox(4, title, themeRow, themePresets, themeHint);
    }

    private VBox buildGameDirSection() {
        Label title = sectionTitle("游戏目录");

        gameDirValue.getStyleClass().add("settings-value");
        gameDirValue.setWrapText(true);
        gameDirValue.setMaxWidth(310);

        chooseGameDirButton.getStyleClass().add("ghost-button");
        chooseGameDirButton.setOnAction(e -> pickGameDir());
        HBox gameDirRow = row(10, gameDirValue, chooseGameDirButton);
        HBox.setHgrow(gameDirValue, Priority.ALWAYS);

        // 已添加的目录用内联列表（最多 8 个），点一行直接切，避免下拉浮层超出面板
        Label historyTitle = new Label("已添加的目录（点击切换）");
        historyTitle.getStyleClass().add("settings-subtitle");
        return new VBox(4, title, gameDirRow, historyTitle, gameDirHistoryList);
    }

    /** 微软正版登录：client_id（需自己注册 Azure 应用，免费不用绑卡）。 */
    private VBox buildClientIdSection() {
        Label title = sectionTitle("微软正版登录");
        clientIdField.getStyleClass().add("settings-field");
        clientIdField.setPromptText("填写 Azure 应用的 client_id（免费注册，不用绑卡）");
        clientIdField.setMaxWidth(Double.MAX_VALUE);
        clientIdSaveDelay.setOnFinished(e -> flushClientId());
        clientIdField.textProperty().addListener((obs, old, value) -> {
            if (!syncingClientId) {
                clientIdSaveDelay.playFromStart();
            }
        });
        clientIdField.focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                flushClientId();
            }
        });
        Label hint = new Label("注册步骤：portal.azure.com → 应用注册 → 新建注册 → "
                + "受支持的账户类型选「个人 Microsoft 账户」→ 添加平台「移动和桌面应用程序」→ "
                + "复制「应用程序(客户端) ID」填进来。之后点左栏「正版登录」走设备码流程。");
        hint.getStyleClass().add("settings-hint");
        hint.setWrapText(true);
        hint.setMaxWidth(410);
        return new VBox(4, title, clientIdField, hint);
    }

    /**
     * 下载源：原版（Mojang）与 Mod（Modrinth / CurseForge CDN）分开配置。
     *
     * <p>两套都是「自动（镜像优先）/ 仅官方 / 自定义」，自定义才启用下面的
     * 镜像根输入框。自动模式的回退（镜像挂了走官方）在 core 的 DownloadSource
     * + Downloader 里做，这里只负责把选择交给外层。</p>
     */
    private VBox buildDownloadSourceSection() {
        Label title = sectionTitle("下载源");

        mojangSourceBox.getItems().setAll(DownloadSource.Mode.values());
        mojangSourceBox.getStyleClass().add("settings-combo");
        mojangSourceBox.setPrefWidth(150);
        mojangSourceBox.setOnAction(e -> {
            refreshDownloadSourceControls();
            emitDownloadSources();
        });

        mojangSourceBaseField.getStyleClass().add("settings-field");
        mojangSourceBaseField.setPromptText("自定义镜像根，如 https://bmclapi2.bangbang93.com");
        mojangSourceBaseField.setPrefWidth(410);
        mojangSourceBaseField.setOnAction(e -> emitDownloadSources());
        mojangSourceBaseField.focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                emitDownloadSources();
            }
        });

        modSourceBox.getItems().setAll(DownloadSource.Mode.values());
        modSourceBox.getStyleClass().add("settings-combo");
        modSourceBox.setPrefWidth(150);
        modSourceBox.setOnAction(e -> {
            refreshDownloadSourceControls();
            emitDownloadSources();
        });

        modSourceBaseField.getStyleClass().add("settings-field");
        modSourceBaseField.setPromptText("自定义镜像根，如 https://mod.mcimirror.top");
        modSourceBaseField.setPrefWidth(410);
        modSourceBaseField.setOnAction(e -> emitDownloadSources());
        modSourceBaseField.focusedProperty().addListener((obs, was, focused) -> {
            if (!focused) {
                emitDownloadSources();
            }
        });

        // 默认值只是给「还没读到配置」的第一帧用；真正的值由 setDownloadSources 回填
        mojangSourceBox.setValue(DownloadSource.Mode.AUTO);
        modSourceBox.setValue(DownloadSource.Mode.AUTO);

        downloadSourceHint.getStyleClass().add("settings-hint");
        downloadSourceHint.setWrapText(true);
        downloadSourceHint.setMaxWidth(410);

        VBox section = new VBox(4, title,
                row(10, fieldLabel("原版资源"), mojangSourceBox),
                mojangSourceBaseField,
                row(10, fieldLabel("Mod 资源"), modSourceBox),
                modSourceBaseField,
                downloadSourceHint);
        refreshDownloadSourceControls();
        return section;
    }

    /** 只有自定义模式才让输入框可用（自动 / 仅官方时置灰，避免误以为填了就生效）。 */
    private void refreshDownloadSourceControls() {
        boolean mojangCustom = mojangSourceBox.getValue() == DownloadSource.Mode.CUSTOM;
        boolean modCustom = modSourceBox.getValue() == DownloadSource.Mode.CUSTOM;
        mojangSourceBaseField.setDisable(!mojangCustom);
        modSourceBaseField.setDisable(!modCustom);
        downloadSourceHint.setText("自动：镜像优先，失败自动回退官方；仅官方：不经过任何镜像；"
                + "自定义：填镜像根地址（原版按 BMCLAPI 路径规则，Mod 按 Modrinth CDN 路径规则），"
                + "留空则用默认镜像。改完立刻生效，不用重启。");
    }

    /** 同步下载源设置到控件（不触发回调）。 */
    public void setDownloadSources(DownloadSourceValues values) {
        if (values == null) {
            return;
        }
        syncingDownloadSource = true;
        try {
            mojangSourceBox.setValue(values.mojangMode() == null
                    ? DownloadSource.Mode.AUTO : values.mojangMode());
            mojangSourceBaseField.setText(values.mojangBase() == null ? "" : values.mojangBase());
            modSourceBox.setValue(values.modMode() == null
                    ? DownloadSource.Mode.AUTO : values.modMode());
            modSourceBaseField.setText(values.modBase() == null ? "" : values.modBase());
        } finally {
            syncingDownloadSource = false;
        }
        refreshDownloadSourceControls();
    }

    /** 当前控件对应的下载源设置。 */
    public DownloadSourceValues downloadSourceValues() {
        return new DownloadSourceValues(
                mojangSourceBox.getValue() == null ? DownloadSource.Mode.AUTO : mojangSourceBox.getValue(),
                mojangSourceBaseField.getText() == null ? "" : mojangSourceBaseField.getText().strip(),
                modSourceBox.getValue() == null ? DownloadSource.Mode.AUTO : modSourceBox.getValue(),
                modSourceBaseField.getText() == null ? "" : modSourceBaseField.getText().strip());
    }

    /** 下载源有改动时回调（外层写配置 + 立刻应用到 core）。 */
    public void setOnDownloadSourceChanged(Consumer<DownloadSourceValues> action) {
        this.onDownloadSourceChanged = action == null ? values -> {
        } : action;
    }

    private void emitDownloadSources() {
        if (syncingDownloadSource) {
            return;
        }
        refreshDownloadSourceControls();
        onDownloadSourceChanged.accept(downloadSourceValues());
    }

    /** 回填 client_id（打开设置时）。 */
    public void setMicrosoftClientId(String id) {
        clientIdSaveDelay.stop();
        syncingClientId = true;
        try {
            clientIdField.setText(id == null ? "" : id);
        } finally {
            syncingClientId = false;
        }
        // 回填的是已经落盘（或内置默认）的值，不需要再触发一次保存
        committedClientId = clientIdField.getText() == null ? "" : clientIdField.getText().strip();
    }

    /** 把防抖中的 client_id 立即提交（失焦 / 收起设置面板时调用，避免最后一次输入丢失）。 */
    private void flushClientId() {
        clientIdSaveDelay.stop();
        String current = clientIdField.getText() == null ? "" : clientIdField.getText().strip();
        if (current.equals(committedClientId)) {
            return;
        }
        committedClientId = current;
        onMicrosoftClientIdChanged.accept(current);
    }

    /** client_id 变化回调（AppShell 存配置）。 */
    public void setOnMicrosoftClientIdChanged(Consumer<String> action) {
        this.onMicrosoftClientIdChanged = action == null ? id -> {
        } : action;
    }

    /** 刷新「已添加进启动器的游戏目录」列表（打开设置 / 切目录后调用）。 */
    private void refreshGameDirHistory() {
        gameDirHistoryList.getChildren().clear();
        for (Path path : com.yjx.launcher.ui.config.LauncherConfig.gameDirHistory()) {
            Button entry = new Button(path.toString());
            entry.getStyleClass().add("ghost-button");
            entry.setMaxWidth(Double.MAX_VALUE);
            entry.setAlignment(Pos.CENTER_LEFT);
            entry.setWrapText(true);
            entry.setOnAction(e -> onGameDirChosen.accept(path));
            gameDirHistoryList.getChildren().add(entry);
        }
    }

    private static Label sectionTitle(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("settings-section-title");
        return label;
    }

    private static Label hint(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("settings-hint");
        label.setWrapText(true);
        return label;
    }

    /**
     * 行内小标题（「宽 / 高 / 可见性」这类）。
     *
     * <p>必须显式加样式类：窗口根节点背景是透明的，modena 的默认 Label 取
     * {@code -fx-text-background-color} 会算成白色，在白卡片上等于看不见。</p>
     */
    private static Label fieldLabel(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("settings-value");
        label.setMinWidth(Region.USE_PREF_SIZE);
        return label;
    }

    private static HBox row(double spacing, Node... children) {
        HBox box = new HBox(spacing, children);
        box.setAlignment(Pos.CENTER_LEFT);
        return box;
    }

    private static Separator separator() {
        Separator separator = new Separator();
        separator.getStyleClass().add("soft-divider");
        return separator;
    }

    /** 列内分节线：1px 细线，比 {@link #separator()} 省一半高度（双列需要压缩纵向空间）。 */
    private static Region divider() {
        Region line = new Region();
        line.getStyleClass().add("settings-divider");
        line.setMinHeight(1);
        line.setPrefHeight(1);
        line.setMaxHeight(1);
        return line;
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

    /** 启动参数（内存/GC/JVM/窗口/可见性/优先级/显卡）有任何改动时回调。 */
    public void setOnLaunchSettingsChanged(Consumer<LaunchSettings.Values> action) {
        this.onLaunchSettingsChanged = action == null ? values -> {
        } : action;
    }

    /** 滚到卡片底部（预览截图 / 外部定位用）。 */
    public void scrollToBottom() {
        if (scroller != null) {
            scroller.setVvalue(1.0);
        }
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
        refreshGameDirHistory();
    }

    public void setMemoryMb(int mb) {
        if (mb > 0) {
            customMemoryMb = mb;
        }
        refreshMemoryDisplay();
    }

    /** 由外层告知「本机物理内存 + 当前版本的 mod 数」，用于自动内存的推荐值与文案。 */
    public void setMemoryInfo(long totalMb, int mods) {
        if (totalMb > 0) {
            totalMemoryMb = totalMb;
        }
        modsCount = Math.max(0, mods);
        refreshMemoryDisplay();
    }

    /** 安装/启动进行中禁用「切换目录」。 */
    public void setGameDirSwitchEnabled(boolean enabled) {
        chooseGameDirButton.setDisable(!enabled);
    }

    // ===== 启动参数：同步 / 读取 / 提交 =====

    /** 把配置里的启动参数同步到控件（不触发回调）。 */
    public void setLaunchSettings(LaunchSettings.Values values) {
        if (values == null) {
            return;
        }
        syncingSettings = true;
        try {
            customMemoryMb = values.memoryMb() > 0 ? values.memoryMb() : customMemoryMb;
            ramAuto.setSelected(values.ramMode() == LaunchSettings.RamMode.AUTO);
            ramCustom.setSelected(values.ramMode() != LaunchSettings.RamMode.AUTO);
            gcModeBox.setValue(values.gcMode());
            jvmArgsArea.setText(values.jvmArgs() == null ? "" : values.jvmArgs());
            gameArgsField.setText(values.gameArgs() == null ? "" : values.gameArgs());
            windowTypeBox.setValue(values.windowType());
            windowWidthField.setText(String.valueOf(values.windowWidth()));
            windowHeightField.setText(String.valueOf(values.windowHeight()));
            visibilityBox.setValue(values.launcherVisible());
            priorityBox.setValue(values.processPriority());
            gpuCheck.setSelected(values.highPerformanceGpu());
        } finally {
            syncingSettings = false;
        }
        refreshMemoryDisplay();
        refreshWindowControls();
        refreshGcHint();
    }

    /** 当前控件对应的启动参数快照。 */
    public LaunchSettings.Values launchSettings() {
        boolean auto = ramAuto.isSelected();
        int width = parseInt(windowWidthField.getText(), LaunchSettings.DEFAULT_WINDOW_WIDTH);
        int height = parseInt(windowHeightField.getText(), LaunchSettings.DEFAULT_WINDOW_HEIGHT);
        return new LaunchSettings.Values(
                auto ? LaunchSettings.RamMode.AUTO : LaunchSettings.RamMode.CUSTOM,
                // 自定义值一直随快照走；自动模式实际分配多少由 effectiveMemoryMb 现算
                customMemoryMb,
                gcModeBox.getValue() == null ? LaunchSettings.GcMode.G1_TUNED : gcModeBox.getValue(),
                jvmArgsArea.getText() == null ? "" : jvmArgsArea.getText().strip(),
                gameArgsField.getText() == null ? "" : gameArgsField.getText().strip(),
                gpuCheck.isSelected(),
                priorityBox.getValue() == null ? LaunchSettings.Priority.NORMAL : priorityBox.getValue(),
                windowTypeBox.getValue() == null ? LaunchSettings.WindowType.DEFAULT : windowTypeBox.getValue(),
                LaunchSettings.clampSize(width),
                LaunchSettings.clampSize(height),
                visibilityBox.getValue() == null ? LaunchSettings.Visibility.KEEP : visibilityBox.getValue());
    }

    /** 把当前控件状态提交给外层（预览脚本 / 关闭面板时都会调用）。 */
    public void emitSettings() {
        if (syncingSettings) {
            return;
        }
        LaunchSettings.Values values = launchSettings();
        if (values.memoryMb() > 0) {
            customMemoryMb = values.memoryMb();
        }
        onLaunchSettingsChanged.accept(values);
    }

    /** 预览脚本用：直接改档位/文本再提交。 */
    public void applyLaunchSettingsForPreview(LaunchSettings.Values values) {
        setLaunchSettings(values);
        emitSettings();
    }

    /** 自动内存的推荐值（MB）。 */
    public int autoMemoryMb() {
        return MemoryPlanner.suggestMb(totalMemoryMb, modsCount);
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
        refreshMemoryDisplay();
        refreshGcHint();
        refreshWindowControls();
        refreshDownloadSourceControls();
    }

    public void close() {
        // 文本类控件没有实时改值的事件，收起前统一提交一次
        flushClientId();
        emitSettings();
        emitDownloadSources();
        if (getScene() != null) {
            getScene().removeEventFilter(KeyEvent.KEY_PRESSED, escHandler);
        }
        // 内容常驻在右侧抽屉里，显隐/滑出由外层 RightDrawer 负责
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
        if (ramAuto.isSelected()) {
            // 自动模式下「应用」没有意义，先把模式切回自定义
            ramCustom.setSelected(true);
        }
        customMemoryMb = mb;
        memoryHint.setText("已设为 " + mb + " MB（下次启动游戏生效）");
        onMemoryChanged.accept(mb);
        refreshMemoryDisplay();
        emitSettings();
    }

    private void refreshMemoryDisplay() {
        boolean auto = ramAuto.isSelected();
        memoryField.setDisable(auto);
        if (auto) {
            memoryField.setText(String.valueOf(autoMemoryMb()));
            memorySummary.setText("本机 " + MemoryPlanner.gb(totalMemoryMb)
                    + " · 已分配 " + MemoryPlanner.gb(autoMemoryMb())
                    + "（自动" + (modsCount > 0 ? " · " + modsCount + " 个 Mod" : " · 原版") + "）");
            memoryHint.setText("按「物理内存 - 1.5 GB」分段分配；自定义可手动填");
        } else {
            if (!memoryField.isFocused()) {
                memoryField.setText(String.valueOf(customMemoryMb));
            }
            memorySummary.setText("本机 " + MemoryPlanner.gb(totalMemoryMb)
                    + " · 已分配 " + MemoryPlanner.gb(customMemoryMb));
            memoryHint.setText("单位 MB（-Xmx），下次启动游戏生效");
        }
    }

    private void refreshGcHint() {
        LaunchSettings.GcMode mode = gcModeBox.getValue() == null
                ? LaunchSettings.GcMode.G1_TUNED : gcModeBox.getValue();
        StringBuilder text = new StringBuilder(mode.detail());
        if (mode.value() != LaunchBuilder.GC_MODE_NONE) {
            text.append("；注入前清掉 JVM 参数里的 GC 参数");
        }
        gcHint.setText(text.toString());
    }

    private void refreshWindowControls() {
        LaunchSettings.WindowType type = windowTypeBox.getValue() == null
                ? LaunchSettings.WindowType.DEFAULT : windowTypeBox.getValue();
        boolean custom = type == LaunchSettings.WindowType.CUSTOM;
        windowWidthField.setDisable(!custom);
        windowHeightField.setDisable(!custom);
        windowHint.setText(switch (type) {
            case FULLSCREEN -> "追加 --fullscreen，分辨率沿用 854x480。";
            case CUSTOM -> "命令行用 --width/--height，最小 "
                    + LaunchSettings.MIN_WINDOW_SIZE + "。";
            default -> "默认 854x480，对应 --width/--height。";
        });
    }

    private static int parseInt(String text, int fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(text.strip());
        } catch (NumberFormatException e) {
            return fallback;
        }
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
