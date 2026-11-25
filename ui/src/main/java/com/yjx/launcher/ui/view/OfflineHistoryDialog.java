package com.yjx.launcher.ui.view;

import com.yjx.launcher.auth.OfflineAccountHistory;
import com.yjx.launcher.auth.OfflineAccountHistory.OfflineAccount;
import com.yjx.launcher.ui.config.UiTheme;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 「离线账号历史」浮层：列出用过的所有离线用户名，点一项就切回那个身份。
 *
 * <p>背景：离线 UUID 是按名字算的（{@link com.yjx.launcher.auth.AccountInfo#offlineUuid(String)}），
 * 改名等于换了玩家身份。历史里的每一行都带 <b>名字 + UUID 前 8 位 + 最后使用时间（相对时间）</b>，
 * 帮助用户认出「当时那个存档是谁」：UUID 前 8 位对不上就是另一个身份，光看名字容易认错。</p>
 *
 * <p>当前正在用的那条打勾高亮，并且<b>不允许删除</b>（删掉当前身份没有意义，
 * 反而会让人以为「切换没了」）；要删它得先切到别的账号。</p>
 *
 * <p>无系统标题栏（和 {@link RenameDialog} 一致：自绘卡片 + 拖拽移动 + ESC 关闭），
 * 配色全部走 {@code -np-*} CSS 变量，浅色 / 深色主题都会跟着变。</p>
 */
public final class OfflineHistoryDialog {

    /** 列表区最少 / 最多高度（条数少时不撑满）。 */
    private static final double ROW_HEIGHT = 50;
    private static final double MIN_LIST_HEIGHT = 96;
    private static final double MAX_LIST_HEIGHT = 240;
    /** 除列表以外的固定高度（标题 / 说明 / 当前使用 / 提示 / 按钮 / 内边距），窗口按列表高度伸缩。 */
    private static final double CHROME_HEIGHT = 230;

    private final Stage stage = new Stage();
    private final OfflineAccountHistory history;
    private final Consumer<String> onSwitch;
    private final VBox listBox = new VBox(6);
    private final ScrollPane scroll = new ScrollPane(listBox);
    private final Label currentLabel = new Label();
    private final Label statusLabel = new Label(" ");
    /** 名字 → 该行节点（预览脚本点真实列表行时用）。 */
    private final Map<String, Node> rows = new LinkedHashMap<>();
    private final String currentName;
    private double dragX;
    private double dragY;

    /**
     * @param owner       所属窗口
     * @param history     历史存储（无状态，直接 new 一个即可）
     * @param currentName 当前正在用的离线用户名（用于勾选高亮 + 禁止删除）
     * @param onSwitch    点某一项后的回调：外层负责改名字、写配置、刷新账号区
     */
    public OfflineHistoryDialog(Window owner, OfflineAccountHistory history, String currentName,
                                Consumer<String> onSwitch) {
        this.history = history == null ? new OfflineAccountHistory() : history;
        this.currentName = currentName == null ? "" : currentName.strip();
        this.onSwitch = onSwitch == null ? name -> {
        } : onSwitch;

        StackPane root = buildRoot();
        Scene scene = new Scene(root, 470, CHROME_HEIGHT + MIN_LIST_HEIGHT);
        String css = UiTheme.stylesheet();
        if (css != null) {
            scene.getStylesheets().add(css);
        }
        UiTheme.decorate(root);

        stage.initOwner(owner);
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.initStyle(StageStyle.UNDECORATED);
        stage.setTitle("离线账号历史");
        stage.setResizable(false);
        stage.setScene(scene);

        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                close();
            }
        });

        // 无系统标题栏：拖卡片移动窗口
        root.setOnMousePressed(e -> {
            dragX = e.getScreenX() - stage.getX();
            dragY = e.getScreenY() - stage.getY();
        });
        root.setOnMouseDragged(e -> {
            stage.setX(e.getScreenX() - dragX);
            stage.setY(e.getScreenY() - dragY);
        });

        refresh();
    }

    // ===== 构建 =====

    private StackPane buildRoot() {
        Label title = new Label("离线账号历史");
        title.getStyleClass().add("dialog-title");

        Label hint = new Label("离线 UUID 由用户名算出：切回用过的名字，就能回到那个身份下的存档进度与成就。");
        hint.getStyleClass().add("dialog-hint");
        hint.setWrapText(true);
        // 固定宽度 + 不让父容器压扁：否则条数多时这行会被挤成一行末尾打省略号
        hint.setPrefWidth(410);
        hint.setMaxWidth(410);
        hint.setMinHeight(Region.USE_PREF_SIZE);

        currentLabel.getStyleClass().add("offline-history-current");
        currentLabel.setWrapText(true);
        currentLabel.setPrefWidth(410);
        currentLabel.setMaxWidth(410);

        listBox.getStyleClass().add("offline-history-list");
        scroll.getStyleClass().add("offline-history-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setContent(listBox);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        statusLabel.getStyleClass().add("dialog-hint");
        statusLabel.setWrapText(true);
        statusLabel.setPrefWidth(410);
        statusLabel.setMaxWidth(410);
        statusLabel.setMinHeight(Region.USE_PREF_SIZE);

        Button closeButton = new Button("关闭");
        closeButton.getStyleClass().add("ghost-button");
        closeButton.setOnAction(e -> close());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox buttons = new HBox(10, spacer, closeButton);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        VBox card = new VBox(12, title, hint, currentLabel, scroll, statusLabel, buttons);
        card.getStyleClass().add("dialog-card");
        card.setPadding(new Insets(22, 24, 18, 24));

        StackPane root = new StackPane(card);
        root.getStyleClass().add("dialog-root");
        root.setPickOnBounds(true);
        return root;
    }

    private Node buildRow(OfflineAccount account) {
        boolean active = account.name().equals(currentName);

        Label nameLabel = new Label(account.name());
        nameLabel.getStyleClass().add("offline-history-name");
        if (active) {
            nameLabel.getStyleClass().add("offline-history-name-active");
        }

        Label meta = new Label(shortUuid(account.uuid()) + " · " + relativeTime(account.lastUsedAt())
                + (active ? " · 当前使用中" : ""));
        meta.getStyleClass().add("offline-history-meta");

        VBox text = new VBox(2, nameLabel, meta);
        HBox.setHgrow(text, Priority.ALWAYS);

        Label check = new Label(active ? "✓" : "");
        check.getStyleClass().add("offline-history-check");
        check.setMinWidth(14);

        Button remove = new Button("删除");
        remove.getStyleClass().add("offline-history-delete");
        remove.setFocusTraversable(false);
        if (active) {
            // 当前身份不能删：删了还得回退，反而让人以为「现在的账号没了」
            remove.setDisable(true);
            remove.setTooltip(new Tooltip("当前正在使用的账号不能删除，先切到其他账号再删"));
        } else {
            remove.setTooltip(new Tooltip("从历史里删除 " + account.name() + "（不影响存档文件）"));
            remove.setOnAction(e -> {
                if (history.remove(account.name())) {
                    refresh();
                    statusLabel.setText("已删除历史账号 " + account.name() + "（存档文件不受影响）");
                }
            });
        }

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox row = new HBox(8, check, text, spacer, remove);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("offline-history-row");
        if (active) {
            row.getStyleClass().add("offline-history-row-active");
        }
        Tooltip.install(row, new Tooltip(active
                ? account.name() + " 正在使用"
                : "切换到 " + account.name() + "（离线 UUID " + shortUuid(account.uuid()) + "…）"));
        row.setOnMouseClicked(e -> {
            if (isInside(e.getTarget(), remove)) {
                return;
            }
            selectAccount(account.name());
        });
        return row;
    }

    // ===== 状态刷新 =====

    /** 重新读文件并重建列表（删除、切换后都走这里，保证与磁盘一致）。 */
    public void refresh() {
        rows.clear();
        listBox.getChildren().clear();
        List<OfflineAccount> accounts = history.list();
        if (accounts.isEmpty()) {
            Label empty = new Label("还没有其他离线账号，改名后会自动记录");
            empty.getStyleClass().add("offline-history-empty");
            empty.setWrapText(true);
            empty.setMaxWidth(Double.MAX_VALUE);
            listBox.getChildren().add(empty);
        } else {
            for (OfflineAccount account : accounts) {
                Node row = buildRow(account);
                rows.put(account.name(), row);
                listBox.getChildren().add(row);
            }
        }
        currentLabel.setText("当前使用：" + (currentName.isBlank() ? "未设置" : currentName));
        double listHeight = Math.min(Math.max(accounts.size() * ROW_HEIGHT + 8, MIN_LIST_HEIGHT),
                MAX_LIST_HEIGHT);
        scroll.setPrefHeight(listHeight);
        scroll.setMinHeight(MIN_LIST_HEIGHT);
        if (stage.isShowing()) {
            stage.setHeight(CHROME_HEIGHT + listHeight);
        }
    }

    /**
     * 选中某个历史账号：等价于「改名为该账号」。
     *
     * <p>点的是当前账号时就只是关掉浮层（不改配置、不写盘）。真正的改名 + 写配置 +
     * 刷新账号区由 {@code onSwitch} 回调交给外层（{@code AppShell}）做，这里只负责关窗。</p>
     */
    public void selectAccount(String name) {
        if (name == null || name.isBlank()) {
            return;
        }
        String clean = name.strip();
        if (clean.equals(currentName)) {
            statusLabel.setText("已经在使用 " + clean + "，无需切换");
            close();
            return;
        }
        close();
        onSwitch.accept(clean);
    }

    public void show() {
        stage.show();
        // 按实际条数把窗口高度收一收（条数少时不留一大片空白）
        stage.setHeight(CHROME_HEIGHT + scroll.getPrefHeight());
    }

    public void close() {
        stage.close();
    }

    public Stage stage() {
        return stage;
    }

    // ===== 纯函数小工具（预览脚本断言 / 其他地方复用） =====

    /** UUID 前 8 位（离线 UUID 是按名字算的，尾部前缀能快速区分同名不同身份）。 */
    public static String shortUuid(String uuid) {
        if (uuid == null || uuid.isBlank()) {
            return "????????";
        }
        String clean = uuid.strip();
        return clean.length() <= 8 ? clean : clean.substring(0, 8);
    }

    /** 毫秒时间戳 → 中文相对时间（刚刚 / N 分钟前 / N 小时前 / N 天前 / N 个月前 / N 年前）。 */
    public static String relativeTime(long atMillis) {
        if (atMillis <= 0) {
            return "未知时间";
        }
        long diff = System.currentTimeMillis() - atMillis;
        if (diff < 0) {
            diff = 0;
        }
        long minutes = diff / 60_000L;
        if (minutes < 1) {
            return "刚刚";
        }
        if (minutes < 60) {
            return minutes + " 分钟前";
        }
        long hours = minutes / 60;
        if (hours < 24) {
            return hours + " 小时前";
        }
        long days = hours / 24;
        if (days < 30) {
            return days + " 天前";
        }
        long months = days / 30;
        if (months < 12) {
            return months + " 个月前";
        }
        return (months / 12) + " 年前";
    }

    private static boolean isInside(Object target, Node ancestor) {
        if (!(target instanceof Node node)) {
            return false;
        }
        for (Node n = node; n != null; n = n.getParent()) {
            if (n == ancestor) {
                return true;
            }
        }
        return false;
    }

    // ===== 预览脚本用的接线 =====

    /** 列表里实际有多少条（不含空状态那一行）。 */
    public int rowCount() {
        return rows.size();
    }

    /** 当前显示的那条是否为空状态。 */
    public boolean isEmptyList() {
        return rows.isEmpty();
    }

    /** 每行的「名字 | UUID 前 8 位 | 相对时间 | 当前」文本，日志断言用。 */
    public List<String> rowTexts() {
        List<String> out = new ArrayList<>();
        for (OfflineAccount account : history.list()) {
            out.add(account.name() + " | " + shortUuid(account.uuid()) + " | "
                    + relativeTime(account.lastUsedAt())
                    + (account.name().equals(currentName) ? " | 当前" : ""));
        }
        return out;
    }

    /** 空状态文案（预览断言用）。 */
    public String emptyText() {
        return "还没有其他离线账号，改名后会自动记录";
    }

    public String currentText() {
        return currentLabel.getText();
    }

    public String statusText() {
        return statusLabel.getText() == null ? "" : statusLabel.getText().strip();
    }
}
