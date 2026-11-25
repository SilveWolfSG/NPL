package com.yjx.launcher.ui.view;

import com.yjx.launcher.ui.LaunchController;
import javafx.animation.PauseTransition;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

/**
 * 底部下载/启动抽屉：平时隐藏，有任务时滑出并默认折叠，点标题行展开看详情。
 *
 * <p>折叠态只占一行：状态文字 + 百分比 + 箭头；展开态显示进度条和「取消 / 终止游戏」。
 * 任务结束（完成 / 失败）自动收起整个抽屉，不再像以前那样常驻一条 0% 的空条。</p>
 *
 * <p>安装/启动的入口在主界面的大按钮和下载中心的「开始下载」上，这里只统一展示进度
 * （实现 {@link LaunchController.LaunchUi}），并通过 {@link #busyProperty()} 让各入口自动禁用。</p>
 */
public final class LaunchBar extends VBox implements LaunchController.LaunchUi {

    public static final String IDLE_STATUS = "就绪 · 选择版本后点击「启动游戏」";

    /** 进度事件：外层据此把右侧内容区切成「下载详情页」。 */
    public interface Listener {
        void onTaskStarted(String text);

        void onProgress(double fraction, String text);

        void onFinished(String text, boolean success);
    }

    private Listener listener = new Listener() {
        @Override
        public void onTaskStarted(String text) {
        }

        @Override
        public void onProgress(double fraction, String text) {
        }

        @Override
        public void onFinished(String text, boolean success) {
        }
    };

    private final ProgressBar progress = new ProgressBar(0);
    private final Label status = new Label(IDLE_STATUS);
    private final Label percent = new Label("0%");
    private final Label arrow = new Label("▸");
    private final Button terminateButton = new Button("取消");
    private final HBox header;
    private final VBox body;
    /** 任务结束后自动收起抽屉（让「完成」提示停留一会儿再消失）。 */
    private final PauseTransition autoHide = new PauseTransition(Duration.seconds(2));

    private final BooleanProperty busy = new SimpleBooleanProperty(false);
    /** 游戏进程是否已拉起（区别于「正在下载/安装」）。 */
    private final BooleanProperty running = new SimpleBooleanProperty(false);

    private boolean expanded;

    private Runnable onIdle = () -> {
    };
    private Runnable onTerminate = () -> {
    };
    /** 点摘要条打开右侧下载详情页（AppShell 设置）。 */
    private Runnable onExpandDetail = () -> {
    };
    /** 没有任务时点摘要条：去下载中心（AppShell 设置）。 */
    private Runnable onIdleClick = () -> {
    };

    public LaunchBar() {
        getStyleClass().add("launch-bar");
        // 常驻入口条：没任务时是一行「去下载后在这里查看进度」，点击进下载中心；
        // 有任务时是折叠的进度摘要，点击展开右侧详情页
        setVisible(true);
        setManaged(true);

        progress.getStyleClass().add("launch-progress");
        progress.setMaxWidth(Double.MAX_VALUE);

        status.getStyleClass().add("launch-status");
        percent.getStyleClass().add("launch-status");
        percent.setMinWidth(44);
        arrow.getStyleClass().add("launch-bar-arrow");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        header = new HBox(10, status, spacer, percent, arrow);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("launch-bar-header");
        header.setOnMouseClicked(e -> {
            if (busy.get() || running.get()) {
                // 有任务：点摘要打开右侧下载详情页（抽屉的展开态）
                onExpandDetail.run();
            } else {
                // 没任务：点一下直接去下载中心
                onIdleClick.run();
            }
        });

        terminateButton.getStyleClass().add("terminate-button");
        terminateButton.setFocusTraversable(false);
        terminateButton.setOnAction(e -> onTerminate.run());
        terminateButton.setVisible(false);
        terminateButton.setManaged(false);

        body = new VBox(8, progress, terminateButton);
        body.getStyleClass().add("launch-bar-body");
        body.setVisible(false);
        body.setManaged(false);

        busy.addListener((o, a, b) -> refreshTerminateButton());
        running.addListener((o, a, b) -> refreshTerminateButton());

        getChildren().addAll(header, body);
    }

    // ===== 抽屉 =====

    private void toggleExpanded() {
        expanded = !expanded;
        body.setVisible(expanded);
        body.setManaged(expanded);
        arrow.setText(expanded ? "▾" : "▸");
    }

    private void showDrawer() {
        autoHide.stop();
        setVisible(true);
        setManaged(true);
    }

    private void hideDrawer() {
        autoHide.stop();
        // 常驻入口条：任务结束后不隐藏，回落成 idle 提示
        status.setText(IDLE_STATUS);
        percent.setText("");
        arrow.setText("▸");
        // 展开态一并复位，下次任务从折叠开始
        if (expanded) {
            expanded = false;
            body.setVisible(false);
            body.setManaged(false);
            arrow.setText("▸");
        }
    }

    private void refreshTerminateButton() {
        boolean show = busy.get();
        terminateButton.setVisible(show);
        terminateButton.setManaged(show);
        terminateButton.setText(running.get() ? "终止游戏" : "取消");
    }

    public ReadOnlyBooleanProperty busyProperty() {
        return busy;
    }

    public boolean isBusy() {
        return busy.get();
    }

    public boolean isRunning() {
        return running.get();
    }

    /** 任务结束后（成功或失败）回调一次，界面用它刷新已安装列表。 */
    public void setOnIdle(Runnable onIdle) {
        this.onIdle = onIdle == null ? () -> {
        } : onIdle;
    }

    /** 点「取消 / 终止游戏」时的回调。 */
    public void setOnTerminate(Runnable onTerminate) {
        this.onTerminate = onTerminate == null ? () -> {
        } : onTerminate;
    }

    /** 点摘要条（有任务时）打开右侧下载详情页。 */
    public void setOnExpandDetail(Runnable action) {
        this.onExpandDetail = action == null ? () -> {
        } : action;
    }

    /** 没任务时点摘要条（去下载中心）。 */
    public void setOnIdleClick(Runnable action) {
        this.onIdleClick = action == null ? () -> {
        } : action;
    }

    public void setStatus(String text) {
        // 只更新文字，不主动弹出抽屉：没有任务时不该凭空占一条
        status.setText(text);
    }

    /** 注册进度监听（AppShell 用它驱动右侧下载详情页）。 */
    public void setListener(Listener listener) {
        this.listener = listener == null ? new Listener() {
            @Override
            public void onTaskStarted(String text) {
            }

            @Override
            public void onProgress(double fraction, String text) {
            }

            @Override
            public void onFinished(String text, boolean success) {
            }
        } : listener;
    }

    /** 任务开始：清进度、进入不确定态、置 busy，抽屉出现（折叠）。 */
    public void begin(String text) {
        autoHide.stop();
        running.set(false);
        busy.set(true);
        progress.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
        percent.setText("…");
        status.setText(text);
        showDrawer();
        listener.onTaskStarted(text);
    }

    /** 外部强制复位（例如切换游戏目录后）：直接收起抽屉。 */
    public void reset(String text) {
        autoHide.stop();
        running.set(false);
        busy.set(false);
        progress.setProgress(0);
        percent.setText("0%");
        status.setText(text);
        hideDrawer();
    }

    // ===== LaunchController.LaunchUi：均在 JavaFX 线程被调用 =====

    /**
     * 不确定进度：除了更新文字，<b>还必须把 busy 置起来</b>。
     *
     * <p>有些任务（例如 Mod 单文件下载，见 {@code LaunchController.downloadResource}）
     * 只调 showIndeterminate、不走 {@link #begin(String)}；以前这里不动 busy，
     * 外层 {@code AppShell.updateBusy()} 的 busyAll 就一直是 false，
     * 用户此时点「启动游戏」会先把左栏切到「正在启动…」，但 controller 的
     * CAS 又失败，AccountPane 永远收不到 showFinished —— 左栏永久卡死。
     * 所以这里把 busy 置起来。</p>
     *
     * <p><b>但这里不触发 onTaskStarted</b>：启动游戏流程内部也大量调用
     * showIndeterminate（"正在组装启动参数…"），如果补发「任务开始」，
     * 点「启动游戏」时右侧下载抽屉会自己弹出来。抽屉的自动展开只由
     * {@link #begin(String)}（安装/下载流程）驱动；这里的进度只更新已展开的抽屉。</p>
     */
    @Override
    public void showIndeterminate(String text) {
        showDrawer();
        running.set(false);
        busy.set(true);
        progress.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
        percent.setText("…");
        status.setText(text);
        listener.onProgress(ProgressBar.INDETERMINATE_PROGRESS, text);
    }

    @Override
    public void showProgress(double fraction, String text) {
        showDrawer();
        progress.setProgress(fraction);
        percent.setText(Math.round(fraction * 100) + "%");
        status.setText(text);
        listener.onProgress(fraction, text);
    }

    /**
     * 游戏已在运行：保持 busy（按钮禁用、不允许重复启动），进度条归零，
     * 不触发 onIdle —— 否则状态文字会被刷回「点击启动」，让人误以为没启动。
     */
    @Override
    public void showRunning(String text) {
        running.set(true);
        busy.set(true);
        progress.setProgress(0);
        percent.setText("");
        status.setText(text);
        showDrawer();
        // 运行态不需要进度条，展开也没意义，保持折叠提示即可
        if (expanded) {
            toggleExpanded();
        }
    }

    @Override
    public void showFinished(String text, boolean success) {
        running.set(false);
        busy.set(false);
        progress.setProgress(success ? 1.0 : 0.0);
        percent.setText(success ? "100%" : "0%");
        status.setText(text);
        showDrawer();
        // 让「完成 / 失败」停留 2 秒再收起，避免用户完全没看到结果
        autoHide.setOnFinished(e -> hideDrawer());
        autoHide.playFromStart();
        listener.onFinished(text, success);
        onIdle.run();
    }
}
