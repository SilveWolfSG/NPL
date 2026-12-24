package com.yjx.launcher.ui.view;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.auth.AccountInfo;
import com.yjx.launcher.ui.LaunchController;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.value.ObservableValue;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Separator;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.List;
import java.util.function.Consumer;

/**
 * 左侧栏：账号信息 + 启动区（启动按钮 / 启动中状态）+ 版本选择 + 只读游戏目录 + 设置入口。
 *
 * <p>右侧整块留给背景图，所有交互都在这一栏：</p>
 * <ul>
 *   <li>启动区是一个 {@link StackPane}：默认是「启动游戏」大按钮（按钮上带当前版本小字），
 *       开始启动后原地换成状态区（图标 / 已启动 / 进度条 / 当前步骤 / 启动进度 / 取消或终止）；</li>
 *   <li>版本选择就地展开已安装版本列表，选中即回调（持久化由外层处理）；</li>
 *   <li>本类实现 {@link LaunchController.LaunchUi}，启动进度只在这里显示，底部状态条只服务下载中心。</li>
 * </ul>
 */
public final class AccountPane extends VBox implements LaunchController.LaunchUi {

    private final Label name = new Label("离线账号");
    private final Label state = new Label("离线模式 · 未登录");

    // ===== 账号身份：正版 / 离线标签 + 登录/退出入口 =====
    private final Label premiumTag = new Label("正版");
    private final Label offlineTag = new Label("离线");
    private final Button loginButton = new Button("正版登录");
    private final Button logoutButton = new Button("退出登录");
    private final Button editOfflineButton = new Button("✎");
    /** 「离线账号历史」入口：改过名的账号都留在这里，点开能切回去。 */
    private final Button historyButton = new Button("历史");
    private final Label avatarInitial = new Label("Y");
    private final StackPane avatar = new StackPane(avatarInitial);
    private final javafx.scene.image.ImageView avatarImage = new javafx.scene.image.ImageView();
    private final java.util.Map<String, javafx.scene.image.Image> avatarCache = new java.util.HashMap<>();
    private String accountUuid;
    private boolean microsoft;
    /** 游戏目录来源：离线头像要从本机版本 jar 里提取默认皮肤。 */
    private java.util.function.Supplier<java.nio.file.Path> gameDirSupplier;
    private javafx.scene.image.Image defaultAvatarImage;
    private String accountName = "Player";
    private final Label gameDir = new Label();
    private final Label hint = new Label("点「正版登录」用微软账号登录（设备码流程）· 外置认证将在后续版本接入");

    // ===== 启动区：默认视图 =====
    private final Label launchTitle = new Label("启动游戏");
    private final Label launchVersion = new Label("未选择版本");
    /** 启动按钮下面那行身份提示：改动/切换账号后立刻反映在启动区。 */
    private final Label launchIdentity = new Label("离线身份 · Player");
    private final Button launchButton = new Button();
    private final Button pickVersionButton = new Button("版本选择");
    private final Button versionSettingsButton = new Button("版本设置");
    private final VBox launchBox = new VBox(10);

    // ===== 启动区：状态视图 =====
    private final Label statusTitle = new Label("正在启动…");
    private final Label statusVersion = new Label();
    private final ProgressBar progress = new ProgressBar(0);
    private final Label stepValue = new Label("准备中…");
    private final Label percentValue = new Label("…");
    private final Button terminateButton = new Button("取消");
    private final VBox statusBox = new VBox(10);

    private final StackPane launchArea = new StackPane(launchBox, statusBox);

    // ===== 版本选择（就地展开） =====
    private final VBox versionList = new VBox(2);
    private final ScrollPane versionScroll = new ScrollPane(versionList);

    private final Button settingsButton = new Button("设置");
    private final Button downloadButton = new Button("下载中心");
    /** 账号区下方的「皮肤」入口（离线皮肤对话框）。 */
    private final Button skinButton = new Button("皮肤");
    /** 账号区下方的「披风」入口（正版账号在启动器里直接换披风）。 */
    private final Button capeButton = new Button("披风");

    private final BooleanProperty busy = new SimpleBooleanProperty(false);
    private ObservableValue<Boolean> busyAll = busy;
    private boolean running;

    private List<LauncherService.InstalledVersion> installed = List.of();
    private LauncherService.InstalledVersion selected;
    private boolean listOpen;

    private Consumer<String> onVersionChosen = id -> {
    };
    private Runnable onLaunchRequested = () -> {
    };
    private Runnable onTerminate = () -> {
    };
    private Runnable onOpenSettings = () -> {
    };
    private Runnable onOpenDownload = () -> {
    };
    private Runnable onOpenVersionSettings = () -> {
    };
    /** 打开「版本选择」抽屉（AppShell 负责把版本列表放进右侧全屏抽屉）。 */
    private Runnable onOpenVersionPicker = () -> {
    };
    private Runnable onLogin = () -> {
    };
    private Runnable onLogout = () -> {
    };
    private Runnable onSwitchToPremium = () -> {
    };
    private Runnable onSwitchToOffline = () -> {
    };
    private Runnable onEasterEgg = () -> {
    };
    private Runnable onEditOfflineUsername = () -> {
    };
    private Runnable onOpenOfflineHistory = () -> {
    };
    private Runnable onOpenSkin = () -> {
    };
    /** 正版：「改皮肤 · 改名」→ 打开微软 / Minecraft 官网。 */
    private Runnable onOpenProfile = () -> {
    };
    /** 正版：「披风」→ 打开披风切换对话框。 */
    private Runnable onOpenCape = () -> {
    };
    private int avatarClicks;
    private long lastAvatarClickAt;

    public AccountPane() {
        getStyleClass().add("account-pane");
        setPrefWidth(360);
        setMinWidth(360);
        setMaxWidth(360);
        setAlignment(Pos.TOP_CENTER);

        // ===== 顶部：正版 / 离线 标签 + 登录入口 =====
        // 标签可点击：正版 ↔ 离线热切换（正版令牌保留，不用重新登录）
        premiumTag.getStyleClass().addAll("mode-tag", "mode-tag-disabled");
        premiumTag.setTooltip(new Tooltip("点「正版」切回正版身份（已保存的令牌直接生效）"));
        premiumTag.setCursor(javafx.scene.Cursor.HAND);
        premiumTag.setOnMouseClicked(e -> onSwitchToPremium.run());
        offlineTag.getStyleClass().addAll("mode-tag", "mode-tag-active");
        offlineTag.setTooltip(new Tooltip("点「离线」切到离线身份（正版账号保留，可随时切回）"));
        offlineTag.setCursor(javafx.scene.Cursor.HAND);
        offlineTag.setOnMouseClicked(e -> onSwitchToOffline.run());
        loginButton.getStyleClass().add("account-login-button");
        loginButton.setTooltip(new Tooltip("使用微软账号登录（需要先在设置里填写 client_id）"));
        loginButton.setOnAction(e -> onLogin.run());
        logoutButton.getStyleClass().add("account-logout-button");
        logoutButton.setTooltip(new Tooltip("退出正版登录，回到离线身份"));
        logoutButton.setOnAction(e -> onLogout.run());
        logoutButton.setVisible(false);
        logoutButton.setManaged(false);
        Region modeSpacer = new Region();
        HBox.setHgrow(modeSpacer, Priority.ALWAYS);
        HBox modeRow = new HBox(8, premiumTag, offlineTag, modeSpacer, loginButton, logoutButton);
        modeRow.setAlignment(Pos.CENTER_LEFT);

        avatarInitial.getStyleClass().add("avatar-initial");
        avatar.getStyleClass().add("avatar");
        avatar.setMaxSize(68, 68);
        avatar.setMinSize(68, 68);
        avatar.setAlignment(Pos.CENTER);
        avatar.setPickOnBounds(true);
        avatar.setOnMouseClicked(e -> registerAvatarClick());
        // 正版头像：叠在首字母上面，有皮肤图时显示
        // 尺寸必须和 avatar（68x68）一致：比容器小会露出底下 .avatar 的渐变背景，
        // 看起来就是头像外面一圈「蓝边」（之前的绿边是 border，现在 border 没了变渐变漏出）
        avatarImage.setFitWidth(68);
        avatarImage.setFitHeight(68);
        avatarImage.setPreserveRatio(false);
        // 关掉插值：8x8 的皮肤头要放大成像素块才清晰（开了平滑会糊成一团）
        avatarImage.setSmooth(false);
        avatarImage.setVisible(false);
        // PCL 同款：方形小圆角，不用圆形裁剪
        javafx.scene.shape.Rectangle clip = new javafx.scene.shape.Rectangle(68, 68);
        clip.setArcWidth(12);
        clip.setArcHeight(12);
        avatarImage.setClip(clip);
        avatar.getChildren().add(avatarImage);

        name.getStyleClass().add("account-name");
        state.getStyleClass().add("section-hint");
        state.setWrapText(true);
        state.getStyleClass().add("account-state-edit");
        // 这一行右侧有两个入口按钮（历史 / 改名），给文字留窄一点：
        // 16 个字符的长名字会换行，而不是把按钮挤出左栏
        state.setMaxWidth(210);
        state.setTooltip(new Tooltip("点这里可以改离线用户名"));
        state.setOnMouseClicked(e -> {
            if (!microsoft) {
                onEditOfflineUsername.run();
            }
        });

        // 离线改名入口：铅笔按钮（正版登录时隐藏，改名没有意义）
        editOfflineButton.getStyleClass().add("account-edit-button");
        editOfflineButton.setTooltip(new Tooltip("修改离线用户名"));
        editOfflineButton.setFocusTraversable(false);
        editOfflineButton.setOnAction(e -> onEditOfflineUsername.run());

        // 离线账号历史入口：改过名的名字都留着，点开能随时切回去
        // （离线 UUID 按名字算，切回旧名字 = 回到旧身份，见 OfflineHistoryDialog）
        historyButton.getStyleClass().add("account-edit-button");
        historyButton.setTooltip(new Tooltip("离线账号历史（切回用过的用户名）"));
        historyButton.setFocusTraversable(false);
        historyButton.setOnAction(e -> onOpenOfflineHistory.run());

        Region stateSpacer = new Region();
        HBox.setHgrow(stateSpacer, Priority.ALWAYS);
        HBox stateRow = new HBox(6, state, stateSpacer, historyButton, editOfflineButton);
        stateRow.setAlignment(Pos.CENTER_LEFT);

        // 账号区下方：皮肤 / 披风入口，两个按钮各占一半（与「设置」同宽）
        // 正版：皮肤按钮改为「改皮肤 · 改名」跳官网，披风按钮在启动器里直接换
        // 离线：皮肤按钮打开离线皮肤对话框，披风按钮隐藏（官方披风只属于正版账号）
        skinButton.getStyleClass().add("ghost-button");
        skinButton.setMaxWidth(Double.MAX_VALUE);
        skinButton.setTooltip(new Tooltip("离线皮肤：1.19.2 及以前用资源包覆盖默认皮肤，"
                + "1.19.3 及以上需要 CustomSkinLoader"));
        skinButton.setOnAction(e -> {
            if (microsoft) {
                onOpenProfile.run();
            } else {
                onOpenSkin.run();
            }
        });
        capeButton.getStyleClass().add("ghost-button");
        capeButton.setMaxWidth(Double.MAX_VALUE);
        capeButton.setTooltip(new Tooltip("在启动器里更换 Minecraft 官方披风（需要正版登录）"));
        capeButton.setOnAction(e -> onOpenCape.run());
        capeButton.setDisable(true);
        capeButton.setOpacity(0.45);
        HBox skinRow = new HBox(8, skinButton, capeButton);
        skinRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(skinButton, Priority.ALWAYS);
        HBox.setHgrow(capeButton, Priority.ALWAYS);

        buildLaunchBox();
        buildStatusBox();
        launchArea.setAlignment(Pos.CENTER_LEFT);
        launchArea.getStyleClass().add("launch-area");

        Separator divider = new Separator();
        divider.getStyleClass().add("soft-divider");

        // ===== 版本列表（点「版本选择」就地展开） =====
        versionList.getStyleClass().add("version-option-list");
        versionScroll.getStyleClass().add("version-scroll");
        versionScroll.setFitToWidth(true);
        versionScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        versionScroll.setContent(versionList);
        versionScroll.setVisible(false);
        versionScroll.setManaged(false);

        // ===== 游戏目录 / 设置 =====
        gameDir.getStyleClass().add("game-dir-value");
        gameDir.setMaxWidth(320);
        gameDir.setTextOverrun(javafx.scene.control.OverrunStyle.CENTER_ELLIPSIS);

        settingsButton.getStyleClass().add("settings-entry");
        settingsButton.setMaxWidth(Double.MAX_VALUE);
        settingsButton.setOnAction(e -> onOpenSettings.run());

        downloadButton.getStyleClass().add("settings-entry");
        downloadButton.setMaxWidth(Double.MAX_VALUE);
        downloadButton.setOnAction(e -> onOpenDownload.run());

        HBox bottomRow = new HBox(8, settingsButton, downloadButton);
        HBox.setHgrow(settingsButton, Priority.ALWAYS);
        HBox.setHgrow(downloadButton, Priority.ALWAYS);

        hint.getStyleClass().add("footnote");
        hint.setWrapText(true);
        hint.setMaxWidth(320);

        Region spacer = new Region();
        VBox.setVgrow(spacer, Priority.ALWAYS);

        getChildren().addAll(
                modeRow,
                avatar, name, stateRow,
                skinRow,
                divider,
                launchArea,
                versionScroll,
                gameDir,
                bottomRow,
                spacer,
                hint);

        busy.addListener((obs, oldValue, value) -> refreshControls());
        refreshControls();
    }

    // ===== 构建启动区 =====

    private void buildLaunchBox() {
        launchTitle.getStyleClass().add("launch-main-title");
        launchVersion.getStyleClass().add("launch-main-version");

        launchButton.getStyleClass().add("launch-main-button");
        launchButton.setMaxWidth(Double.MAX_VALUE);
        launchButton.setPrefHeight(76);
        launchButton.setGraphic(new VBox(4, launchTitle, launchVersion));
        launchButton.setOnAction(e -> onLaunchRequested.run());

        // 启动区也显示当前身份，改名 / 登录 / 登出后这里立刻变
        launchIdentity.getStyleClass().add("launch-main-identity");
        launchIdentity.setMaxWidth(Double.MAX_VALUE);
        launchIdentity.setTextOverrun(javafx.scene.control.OverrunStyle.ELLIPSIS);

        pickVersionButton.getStyleClass().add("ghost-button");
        pickVersionButton.setMaxWidth(Double.MAX_VALUE);
        pickVersionButton.setOnAction(e -> onOpenVersionPicker.run());

        versionSettingsButton.getStyleClass().add("ghost-button");
        versionSettingsButton.setMaxWidth(Double.MAX_VALUE);
        versionSettingsButton.setOnAction(e -> onOpenVersionSettings.run());

        HBox buttonsRow = new HBox(10, pickVersionButton, versionSettingsButton);
        buttonsRow.setAlignment(Pos.CENTER);
        HBox.setHgrow(pickVersionButton, Priority.ALWAYS);
        HBox.setHgrow(versionSettingsButton, Priority.ALWAYS);

        launchBox.getChildren().addAll(launchButton, launchIdentity, buttonsRow);
        launchBox.getStyleClass().add("launch-box");
    }

    private void buildStatusBox() {
        Region icon = new Region();
        icon.getStyleClass().add("grass-block");
        icon.setMinSize(42, 42);
        icon.setPrefSize(42, 42);
        icon.setMaxSize(42, 42);

        statusTitle.getStyleClass().add("status-title");
        statusVersion.getStyleClass().add("status-version");

        progress.getStyleClass().add("status-progress");
        progress.setMaxWidth(Double.MAX_VALUE);
        progress.setPrefHeight(8);

        stepValue.getStyleClass().add("status-value");
        stepValue.setMaxWidth(220);
        stepValue.setTextOverrun(javafx.scene.control.OverrunStyle.ELLIPSIS);
        percentValue.getStyleClass().add("status-value");

        HBox stepRow = infoRow("当前步骤", stepValue);
        // 运行态要隐藏「启动进度」这一行（启动已完成，空进度条只会让人以为卡住了）
        percentRow = infoRow("启动进度", percentValue);

        terminateButton.getStyleClass().add("terminate-side-button");
        terminateButton.setMaxWidth(Double.MAX_VALUE);
        terminateButton.setOnAction(e -> onTerminate.run());

        statusBox.getChildren().addAll(icon, statusTitle, statusVersion, progress,
                stepRow, percentRow, terminateButton);
        statusBox.setAlignment(Pos.CENTER_LEFT);
        statusBox.getStyleClass().add("launch-status-box");
        statusBox.setVisible(false);
        statusBox.setManaged(false);
    }

    private static HBox infoRow(String key, Label value) {
        Label keyLabel = new Label(key);
        keyLabel.getStyleClass().add("status-key");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox row = new HBox(8, keyLabel, spacer, value);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("status-row");
        return row;
    }

    // ===== 主题 =====

    // 左栏配色完全由 -np-panel / -np-text 等 CSS 变量决定（见 UiTheme），
    // 这里不再设内联底色，否则换主题时会盖掉全局变量。

    // ===== 外部接线 =====

    /** 显示离线身份（没登录正版时的默认状态，启动游戏仍可用）。 */
    public void setOfflineUser(String username) {
        accountName = (username == null || username.isBlank()) ? "Player" : username;
        microsoft = false;
        accountUuid = null;
        refreshAccount();
    }

    /** 显示微软正版身份（启动器启动时读到本地账号、或登录成功后调用）。 */
    public void setMicrosoftAccount(AccountInfo account) {
        if (account == null || account.username() == null || account.username().isBlank()) {
            return;
        }
        accountName = account.username();
        microsoft = true;
        accountUuid = account.uuid();
        refreshAccount();
    }

    public boolean isMicrosoftLoggedIn() {
        return microsoft;
    }

    public String accountName() {
        return accountName;
    }

    private void refreshAccount() {
        name.setText(accountName);
        avatarInitial.setText(initialOf(accountName));
        state.setText(microsoft ? "正版账号 · Microsoft" : "离线模式 · " + accountName);
        launchIdentity.setText(microsoft
                ? "正版身份 · " + accountName
                : "离线身份 · " + accountName);
        setTag(premiumTag, microsoft ? "mode-tag-active" : "mode-tag-disabled");
        setTag(offlineTag, microsoft ? "mode-tag-disabled" : "mode-tag-offline");
        avatar.getStyleClass().remove("avatar-premium");
        if (microsoft) {
            avatar.getStyleClass().add("avatar-premium");
        }
        refreshAvatar();
        // 正版登录时改名没有意义（身份来自账号），把入口收起来
        editOfflineButton.setVisible(!microsoft);
        editOfflineButton.setManaged(!microsoft);
        historyButton.setVisible(!microsoft);
        historyButton.setManaged(!microsoft);
        loginButton.setVisible(!microsoft);
        loginButton.setManaged(!microsoft);
        logoutButton.setVisible(microsoft);
        logoutButton.setManaged(microsoft);
        // 正版：皮肤按钮改成「改皮肤 · 改名」跳官网；披风按钮只在正版显示（离线没有官方披风）
        skinButton.setText(microsoft ? "改皮肤 · 改名" : "皮肤");
        skinButton.setTooltip(new Tooltip(microsoft
                ? "在浏览器打开 Minecraft 官网（改皮肤 / 改名 / 披风）"
                : "离线皮肤：1.19.2 及以前用资源包覆盖默认皮肤，1.19.3 及以上需要 CustomSkinLoader"));
        capeButton.setVisible(microsoft);
        capeButton.setManaged(microsoft);
        capeButton.setDisable(!microsoft);
        capeButton.setOpacity(microsoft ? 1 : 0.45);
        refreshControls();
    }

    /** 切换身份标签的样式类（active = 正版绿；offline = 强调色；disabled = 灰）。 */
    private static void setTag(Label tag, String activeClass) {
        tag.getStyleClass().removeAll("mode-tag-active", "mode-tag-offline", "mode-tag-disabled");
        tag.getStyleClass().add(activeClass);
    }

    /** 刷新头像：正版查皮肤（异步），离线 / 查不到用默认皮肤头（本机版本 jar 提取）。 */
    private void refreshAvatar() {
        if (!microsoft || accountUuid == null || accountUuid.isBlank()) {
            showDefaultAvatar();
            return;
        }
        javafx.scene.image.Image cached = avatarCache.get(accountUuid);
        if (cached != null) {
            showAvatar(cached);
            return;
        }
        String uuid = accountUuid;
        Thread thread = new Thread(() -> {
            javafx.scene.image.Image image = SkinAvatar.loadPremium(uuid);
            javafx.application.Platform.runLater(() -> {
                if (image != null) {
                    avatarCache.put(uuid, image);
                }
                // 请求在途时账号可能已经切走（切成离线或换号）：迟到的结果不能覆盖当前头像
                if (!microsoft || !uuid.equals(accountUuid)) {
                    return;
                }
                if (image != null) {
                    showAvatar(image);
                } else {
                    // 查不到皮肤（离线缓存/接口失败）：用默认皮肤头
                    showDefaultAvatar();
                }
            });
        }, "avatar-skin");
        thread.setDaemon(true);
        thread.start();
    }

    /** 离线 / 无皮肤：显示默认皮肤头（从本机版本 jar 提取），拿不到才退回首字母。 */
    private void showDefaultAvatar() {
        if (defaultAvatarImage == null && gameDirSupplier != null) {
            defaultAvatarImage = SkinAvatar.loadDefault(gameDirSupplier.get());
        }
        if (defaultAvatarImage != null) {
            showAvatar(defaultAvatarImage);
        } else {
            avatarImage.setVisible(false);
            avatarImage.setManaged(false);
            avatarInitial.setVisible(true);
        }
    }

    /** 设置游戏目录来源（离线头像取默认皮肤用）。 */
    public void setGameDirSupplier(java.util.function.Supplier<java.nio.file.Path> supplier) {
        this.gameDirSupplier = supplier;
    }

    private void showAvatar(javafx.scene.image.Image image) {
        avatarImage.setImage(image);
        avatarImage.setVisible(true);
        avatarImage.setManaged(true);
        avatarInitial.setVisible(false);
    }

    private static String initialOf(String value) {
        if (value == null || value.isBlank()) {
            return "?";
        }
        return value.substring(0, 1).toUpperCase(java.util.Locale.ROOT);
    }

    public void setOnLogin(Runnable action) {
        this.onLogin = action == null ? () -> {
        } : action;
    }

    public void setOnLogout(Runnable action) {
        this.onLogout = action == null ? () -> {
        } : action;
    }

    /** 「正版」标签点击：切回正版身份（无参；AppShell 判断是否已登录过）。 */
    public void setOnSwitchToPremium(Runnable action) {
        this.onSwitchToPremium = action == null ? () -> {
        } : action;
    }

    /** 「离线」标签点击：切到离线身份（保留正版令牌）。 */
    public void setOnSwitchToOffline(Runnable action) {
        this.onSwitchToOffline = action == null ? () -> {
        } : action;
    }

    /** 头像连点 7 次的彩蛋回调。 */
    public void setOnEasterEgg(Runnable action) {
        this.onEasterEgg = action == null ? () -> {
        } : action;
    }

    /** 点铅笔 / 点「离线模式 · xxx」的改名回调。 */
    public void setOnEditOfflineUsername(Runnable action) {
        this.onEditOfflineUsername = action == null ? () -> {
        } : action;
    }

    /** 点「历史」入口的回调（打开离线账号历史浮层）。 */
    public void setOnOpenOfflineHistory(Runnable action) {
        this.onOpenOfflineHistory = action == null ? () -> {
        } : action;
    }

    /**
     * 点「皮肤」入口的回调（打开离线皮肤对话框）。
     *
     * <p>入口放在账号信息区下方：皮肤是「这个身份穿什么」，跟账号同一块最顺手。
     * 正版登录时也保留——离线皮肤同样能作用于正版身份的本地显示。</p>
     */
    public void setOnOpenSkin(Runnable action) {
        this.onOpenSkin = action == null ? () -> {
        } : action;
    }

    /** 正版「改皮肤 · 改名」入口：打开 Minecraft 官网（浏览器）。 */
    public void setOnOpenProfile(Runnable action) {
        this.onOpenProfile = action == null ? () -> {
        } : action;
    }

    /** 正版「披风」入口：打开披风切换对话框。 */
    public void setOnOpenCape(Runnable action) {
        this.onOpenCape = action == null ? () -> {
        } : action;
    }

    /** 当前身份文字（预览脚本断言用）：正版 / 离线 + 名字。 */
    public String identityText() {
        return launchIdentity.getText();
    }

    /** 点一下改名入口（预览脚本用真实控件路径，而不是直接调外层）。 */
    public void fireEditOfflineUsername() {
        editOfflineButton.fire();
    }

    /** 点一下「历史」入口（预览脚本用真实控件路径）。 */
    public void fireOpenOfflineHistory() {
        historyButton.fire();
    }

    /** 历史入口是否可见（预览断言：正版登录时应收起来）。 */
    public boolean isOfflineHistoryVisible() {
        return historyButton.isVisible();
    }

    /** 点一下「正版登录」（预览脚本用）。 */
    public void fireLogin() {
        loginButton.fire();
    }

    /** 点一下「退出登录」（预览脚本用；真实点击同一路径）。 */
    public void fireLogout() {
        logoutButton.fire();
    }

    /** 计数规则：两次点击间隔超过 800ms 重新计数，满 7 次触发一次。 */
    private void registerAvatarClick() {
        long now = System.currentTimeMillis();
        if (now - lastAvatarClickAt > 800) {
            avatarClicks = 0;
        }
        lastAvatarClickAt = now;
        avatarClicks++;
        if (avatarClicks >= 7) {
            avatarClicks = 0;
            lastAvatarClickAt = 0;
            onEasterEgg.run();
        }
    }

    public void setGameDir(String path) {
        gameDir.setText("游戏目录：" + path);
        gameDir.setTooltip(new Tooltip(path));
    }

    public void setHint(String text) {
        hint.setText(text);
    }

    /** 当前左栏底部提示文字（预览脚本断言用）。 */
    public String hintText() {
        return hint.getText();
    }

    public void setOnVersionChosen(Consumer<String> action) {
        this.onVersionChosen = action == null ? id -> {
        } : action;
    }

    public void setOnLaunchRequested(Runnable action) {
        this.onLaunchRequested = action == null ? () -> {
        } : action;
    }

    public void setOnTerminate(Runnable action) {
        this.onTerminate = action == null ? () -> {
        } : action;
    }

    public void setOnOpenSettings(Runnable action) {
        this.onOpenSettings = action == null ? () -> {
        } : action;
    }

    public void setOnOpenDownload(Runnable action) {
        this.onOpenDownload = action == null ? () -> {
        } : action;
    }

    public void setOnOpenVersionSettings(Runnable action) {
        this.onOpenVersionSettings = action == null ? () -> {
        } : action;
    }

    public void setOnOpenVersionPicker(Runnable action) {
        this.onOpenVersionPicker = action == null ? () -> {
        } : action;
    }

    /** 全局忙碌（自己的启动任务 + 下载中心任务），用于禁用启动/选择入口。 */
    public void bindBusyAll(ObservableValue<Boolean> busyAll) {
        this.busyAll = busyAll == null ? busy : busyAll;
        this.busyAll.addListener((obs, oldValue, value) -> refreshControls());
        refreshControls();
    }

    // ===== 版本数据 =====

    public void setInstalledVersions(List<LauncherService.InstalledVersion> list) {
        installed = list == null ? List.of() : list;
        if (selected != null) {
            LauncherService.InstalledVersion found = null;
            for (LauncherService.InstalledVersion version : installed) {
                if (version.id().equals(selected.id())) {
                    found = version;
                    break;
                }
            }
            selected = found;
        }
        if (installed.isEmpty()) {
            closeVersionList();
        }
        rebuildOptions();
        updateVersionLabel();
        refreshControls();
    }

    public void setSelectedVersion(LauncherService.InstalledVersion version) {
        this.selected = version;
        rebuildOptions();
        updateVersionLabel();
        refreshControls();
    }

    public LauncherService.InstalledVersion selectedVersion() {
        return selected;
    }

    public List<LauncherService.InstalledVersion> installedVersions() {
        return List.copyOf(installed);
    }

    public boolean isVersionListOpen() {
        return listOpen;
    }

    public void openVersionList() {
        if (installed.isEmpty()) {
            return;
        }
        listOpen = true;
        int height = Math.min(installed.size() * 42 + 6, 230);
        versionScroll.setPrefHeight(height);
        versionScroll.setMaxHeight(height);
        versionScroll.setVisible(true);
        versionScroll.setManaged(true);
    }

    public void closeVersionList() {
        listOpen = false;
        versionScroll.setVisible(false);
        versionScroll.setManaged(false);
    }

    public void toggleVersionList() {
        if (listOpen) {
            closeVersionList();
        } else {
            openVersionList();
        }
    }

    public void chooseVersion(String versionId) {
        if (versionId == null) {
            return;
        }
        for (LauncherService.InstalledVersion version : installed) {
            if (version.id().equals(versionId)) {
                onVersionChosen.accept(versionId);
                closeVersionList();
                return;
            }
        }
    }

    // ===== 启动状态 =====

    public ReadOnlyBooleanProperty busyProperty() {
        return busy;
    }

    public boolean isBusy() {
        return busy.get();
    }

    /** 切到「正在启动…」状态区（真正调用 controller.launch 之前由外层触发）。 */
    public void beginLaunch(String versionName) {
        busy.set(true);
        running = false;
        closeVersionList();
        setProgressRowVisible(true);
        statusVersion.setText(versionName);
        statusTitle.setText("正在启动…");
        progress.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
        stepValue.setText("准备中…");
        percentValue.setText("…");
        terminateButton.setText("取消");
        launchBox.setVisible(false);
        launchBox.setManaged(false);
        statusBox.setVisible(true);
        statusBox.setManaged(true);
    }

    private void endLaunch() {
        busy.set(false);
        running = false;
        statusBox.setVisible(false);
        statusBox.setManaged(false);
        launchBox.setVisible(true);
        launchBox.setManaged(true);
        refreshControls();
    }

    // ===== LaunchController.LaunchUi：均在 JavaFX 线程被调用 =====

    @Override
    public void showIndeterminate(String text) {
        setProgressRowVisible(true);
        progress.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
        percentValue.setText("…");
        stepValue.setText(text);
        if (!running) {
            statusTitle.setText("正在启动…");
        }
    }

    @Override
    public void showProgress(double fraction, String text) {
        setProgressRowVisible(true);
        progress.setProgress(fraction);
        percentValue.setText(String.format(java.util.Locale.ROOT, "%.2f %%", fraction * 100));
        stepValue.setText(text);
        if (!running) {
            statusTitle.setText("正在启动…");
        }
    }

    /** 「启动进度」那一行（运行态隐藏）。 */
    private HBox percentRow;

    @Override
    public void showRunning(String text) {
        running = true;
        // 启动已完成：进度条和「启动进度」行都没意义了，留着空条只会让人以为卡住
        setProgressRowVisible(false);
        progress.setProgress(0);
        percentValue.setText("—");
        statusTitle.setText("已启动游戏");
        stepValue.setText(text);
        terminateButton.setText("终止游戏");
    }

    /** 进度条 + 「启动进度」行一起显隐。 */
    private void setProgressRowVisible(boolean visible) {
        progress.setVisible(visible);
        progress.setManaged(visible);
        if (percentRow != null) {
            percentRow.setVisible(visible);
            percentRow.setManaged(visible);
        }
    }

    @Override
    public void showFinished(String text, boolean success) {
        endLaunch();
        hint.setText(text);
    }

    // ===== 内部渲染 =====

    private void refreshControls() {
        boolean blocked = Boolean.TRUE.equals(busyAll.getValue());
        launchButton.setDisable(blocked || selected == null);
        // 「版本选择」永远不因为「没装版本」而锁死：换游戏目录的入口就在这个抽屉里，
        // 锁住会让用户卡在空目录里（点了没反应，又没法切回有版本的目录）
        pickVersionButton.setDisable(blocked);
        versionSettingsButton.setDisable(blocked || selected == null);
        loginButton.setDisable(blocked);
        logoutButton.setDisable(blocked);
        editOfflineButton.setDisable(blocked);
        historyButton.setDisable(blocked);
    }

    private void rebuildOptions() {
        versionList.getChildren().clear();
        for (LauncherService.InstalledVersion version : installed) {
            versionList.getChildren().add(buildOption(version));
        }
    }

    private Node buildOption(LauncherService.InstalledVersion version) {
        boolean active = selected != null && selected.id().equals(version.id());

        Label text = new Label(version.displayName());
        text.getStyleClass().add("version-option-name");
        text.setMaxWidth(280);
        text.setTextOverrun(javafx.scene.control.OverrunStyle.ELLIPSIS);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Label check = new Label("✓");
        check.getStyleClass().add("version-option-check");
        check.setVisible(active);

        HBox row = new HBox(8, text, spacer, check);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("version-option");
        if (active) {
            row.getStyleClass().add("version-option-selected");
        }
        row.setOnMouseClicked(e -> chooseVersion(version.id()));
        return row;
    }

    private void updateVersionLabel() {
        launchVersion.setText(selected == null ? "未选择版本" : selected.displayName());
        launchVersion.setTooltip(new Tooltip(selected == null ? null : selected.displayName()));
    }
}
