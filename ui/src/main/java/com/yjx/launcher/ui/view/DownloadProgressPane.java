package com.yjx.launcher.ui.view;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/**
 * 下载详情页（右侧内容区）：安装游戏 / 整合包时整块显示进度。
 *
 * <p>信息参考 PCL 的启动页下载区块（阶段 + 进度 + 速度），并补上「当前文件」和
 * 「还有多少个文件没下」——用户最关心的就是这两点：现在在干嘛、还剩多少。</p>
 *
 * <p>进度文字来自 {@code LaunchController} 的 {@code showProgress(fraction, text)}，
 * 形如 {@code "下载资源文件 1309/5149 · asset minecraft/sounds/..."}，这里拆成三行展示。</p>
 */
public final class DownloadProgressPane extends VBox {

    private final Label title = new Label("下载中");
    private final Label stage = new Label();
    private final Label current = new Label();
    private final Label count = new Label();
    private final Label result = new Label();
    private final Label percent = new Label("0%");
    private final ProgressBar progress = new ProgressBar(0);
    private final Button cancelButton = new Button("取消");
    private final Button collapseButton = new Button("收起 ▴");
    /** 三行详情（当前步骤 / 正在下载 / 文件进度），空闲态整组隐藏。 */
    private final HBox stageRow;
    private final HBox currentRow;
    private final HBox countRow;

    private Runnable onCancel = () -> {
    };
    private Runnable onCollapse = () -> {
    };
    /** 完成后点「返回主界面」：结束这次任务并清空记录（收起只是看一眼，不清空）。 */
    private Runnable onReturnHome = () -> {
    };
    /** 任务是否已结束（结束后底部按钮变成「返回主界面」）。 */
    private boolean finished;
    /**
     * 自上次 {@link #showIdle(String)} 以来是否写过任务内容（进度或结果）。
     *
     * <p>抽屉收起时进度/完成回调仍会更新这里；再展开时据此判断
     * 「真没内容」才写空闲提示，任务进行中/已完成时不能被空闲提示覆盖。</p>
     */
    private boolean hasContent;

    public DownloadProgressPane() {
        getStyleClass().add("download-progress-page");
        setSpacing(18);
        setPadding(new Insets(40, 48, 40, 48));
        setAlignment(Pos.TOP_LEFT);

        title.getStyleClass().add("page-title");
        title.setWrapText(true);

        // 抽屉式：右上角「收起」把详情收成底部的摘要条；点页面空白处也一样
        collapseButton.getStyleClass().add("ghost-button");
        collapseButton.setOnAction(e -> onCollapse.run());

        percent.getStyleClass().add("download-progress-percent");
        HBox progressRow = new HBox(14, progress, percent);
        progressRow.setAlignment(Pos.CENTER_LEFT);
        progress.setMaxWidth(Double.MAX_VALUE);
        progress.setPrefHeight(12);
        HBox.setHgrow(progress, Priority.ALWAYS);
        percent.setMinWidth(70);

        stage.getStyleClass().add("download-progress-line");
        current.getStyleClass().add("download-progress-line");
        count.getStyleClass().add("download-progress-line");
        current.setWrapText(true);
        stage.setWrapText(true);

        cancelButton.getStyleClass().add("terminate-button");
        cancelButton.setOnAction(e -> {
            if (finished) {
                // 「返回主界面」= 结束这次下载任务，清空记录
                onReturnHome.run();
            } else {
                onCancel.run();
            }
        });

        result.setWrapText(true);
        result.setVisible(false);
        result.setManaged(false);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox titleRow = new HBox(12, title, spacer, collapseButton);
        titleRow.setAlignment(Pos.CENTER_LEFT);

        Region bottomSpacer = new Region();
        VBox.setVgrow(bottomSpacer, Priority.ALWAYS);

        stageRow = infoRow("当前步骤", stage);
        currentRow = infoRow("正在下载", current);
        countRow = infoRow("文件进度", count);

        getChildren().addAll(titleRow, progressRow, result,
                stageRow, currentRow, countRow,
                bottomSpacer, cancelButton);

        // 点空白处收起（只认容器自己，不干扰按钮）
        setOnMouseClicked(e -> {
            if (e.getTarget() == this) {
                onCollapse.run();
            }
        });
    }

    private static HBox infoRow(String key, Label value) {
        Label keyLabel = new Label(key);
        keyLabel.getStyleClass().add("download-progress-key");
        keyLabel.setMinWidth(72);
        HBox row = new HBox(12, keyLabel, value);
        row.setAlignment(Pos.TOP_LEFT);
        HBox.setHgrow(value, Priority.ALWAYS);
        return row;
    }

    public void setOnCancel(Runnable action) {
        this.onCancel = action == null ? () -> {
        } : action;
    }

    /** 收起详情页（回到底部抽屉摘要）。 */
    public void setOnCollapse(Runnable action) {
        this.onCollapse = action == null ? () -> {
        } : action;
    }

    /** 完成后点「返回主界面」：结束这次任务并清空记录。 */
    public void setOnReturnHome(Runnable action) {
        this.onReturnHome = action == null ? () -> {
        } : action;
    }

    /** 当前是否有可显示的任务状态（进行中的进度，或刚刚留下的完成/失败结果）。 */
    public boolean hasContent() {
        return hasContent;
    }

    /** 清掉上一次的下载记录（「返回主界面」用；胶囊收起不调这里，保留记录）。 */
    public void clear() {
        finished = false;
        hasContent = false;
        title.setText("下载中");
        progress.setProgress(0);
        percent.setText("0%");
        stage.setText("");
        current.setText("");
        count.setText("");
        setInfoRowsVisible(true);
        result.setText("");
        result.setVisible(false);
        result.setManaged(false);
        result.getStyleClass().removeAll("download-result-ok", "download-result-fail");
        collapseButton.setVisible(true);
        collapseButton.setManaged(true);
        cancelButton.setText("取消");
        cancelButton.setVisible(true);
        cancelButton.setManaged(true);
    }

    /** 任务开始：重置并把页面切到「进行中」状态。 */
    public void begin(String text) {
        finished = false;
        hasContent = true;
        result.setVisible(false);
        result.setManaged(false);
        collapseButton.setVisible(true);
        collapseButton.setManaged(true);
        cancelButton.setVisible(true);
        cancelButton.setManaged(true);
        cancelButton.setText("取消");
        setInfoRowsVisible(true);
        title.setText(text == null || text.isBlank() ? "下载中" : text);
        stage.setText("准备中…");
        current.setText("");
        count.setText("");
        progress.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
        percent.setText("…");
    }

    /**
     * 空闲态：没有下载任务时（例如点右侧胶囊拉出抽屉），只显示一行提示，
     * 进度条、百分比、详情行全部清空，取消按钮藏起来（没任务可取消）。
     * 之后任务开始会由 {@link #begin(String)} 重新切回进度视图。
     */
    public void showIdle(String text) {
        finished = false;
        hasContent = false;
        title.setText(text == null || text.isBlank() ? "目前还没有下载内容" : text);
        progress.setProgress(0);
        percent.setText("0%");
        stage.setText("");
        current.setText("");
        count.setText("");
        setInfoRowsVisible(false);
        result.setText("");
        result.setVisible(false);
        result.setManaged(false);
        result.getStyleClass().removeAll("download-result-ok", "download-result-fail");
        // 空闲时「收起」没意义（点空白/胶囊都能收回），「取消」也没任务可取消
        collapseButton.setVisible(false);
        collapseButton.setManaged(false);
        cancelButton.setVisible(false);
        cancelButton.setManaged(false);
        cancelButton.setText("取消");
    }

    /** 三行详情整组显隐（空闲态藏掉，避免出现只有标题没有内容的三行空行）。 */
    private void setInfoRowsVisible(boolean visible) {
        for (HBox row : new HBox[]{stageRow, currentRow, countRow}) {
            row.setVisible(visible);
            row.setManaged(visible);
        }
    }

    /** 进度更新：text 形如「阶段 已/总 · 当前文件」，拆成三行。 */
    public void update(double fraction, String text) {
        hasContent = true;
        progress.setProgress(fraction);
        percent.setText(Math.round(fraction * 100) + "%");
        splitText(text);
    }

    public void updateIndeterminate(String text) {
        hasContent = true;
        progress.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
        percent.setText("…");
        splitText(text);
    }

    /**
     * 任务结束：不再自动跳走，把结果留在页面上让用户确认（「不确定到底有没有下」就出在这里）。
     * 底部按钮变成「返回主界面」。
     */
    public void finish(String text, boolean success) {
        finished = true;
        hasContent = true;
        cancelButton.setVisible(true);
        cancelButton.setManaged(true);
        progress.setProgress(success ? 1.0 : 0.0);
        percent.setText(success ? "100%" : "0%");
        stage.setText("");
        current.setText("");
        count.setText("");
        // 完成态只留结果，三行详情没值就不显示（避免「当前步骤 / 正在下载 / 文件进度」空行）
        setInfoRowsVisible(false);
        result.setText(success
                ? "✓ " + (text == null || text.isBlank() ? "安装完成" : text)
                : "✗ " + (text == null || text.isBlank() ? "已取消" : text));
        result.getStyleClass().removeAll("download-result-ok", "download-result-fail");
        result.getStyleClass().add(success ? "download-result-ok" : "download-result-fail");
        result.setVisible(true);
        result.setManaged(true);
        cancelButton.setText("返回主界面");
        // 完成后「收起」和「返回主界面」是同一件事，藏掉收起避免两个按钮重复
        collapseButton.setVisible(false);
        collapseButton.setManaged(false);
    }

    /** 拆 "下载资源文件 1309/5149 · asset minecraft/sounds/x.ogg"。 */
    private void splitText(String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        String body = text.strip();
        String tail = "";
        int dot = body.indexOf(" · ");
        if (dot > 0) {
            tail = body.substring(dot + 3).strip();
            body = body.substring(0, dot).strip();
        }
        // 末尾的 "123/456" 拆出来单独显示成「文件进度」
        String stageText = body;
        String countText = "";
        int space = body.lastIndexOf(' ');
        if (space > 0) {
            String last = body.substring(space + 1);
            if (last.matches("\\d+/\\d+")) {
                countText = last;
                stageText = body.substring(0, space).strip();
            }
        }
        stage.setText(stageText);
        current.setText(tail);
        count.setText(countText.isEmpty() ? "" : countText.replace("/", " / ") + formatRemaining(countText));
    }

    /** "1309/5149" → "（还有 3840 个文件）"。 */
    private static String formatRemaining(String countText) {
        String[] parts = countText.split("/");
        if (parts.length != 2) {
            return "";
        }
        try {
            int done = Integer.parseInt(parts[0].strip());
            int total = Integer.parseInt(parts[1].strip());
            int remaining = Math.max(0, total - done);
            return remaining > 0 ? "（还有 " + remaining + " 个文件）" : "（已完成）";
        } catch (NumberFormatException e) {
            return "";
        }
    }
}
