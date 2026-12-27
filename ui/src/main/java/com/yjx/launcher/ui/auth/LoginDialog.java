package com.yjx.launcher.ui.auth;

import com.yjx.launcher.auth.AccountInfo;
import com.yjx.launcher.auth.MicrosoftAuth;
import com.yjx.launcher.auth.MicrosoftToken;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;
import javafx.util.Duration;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 微软账号登录对话框：设备码流程。
 *
 * <p>流程（全部在对话框自己的 daemon 线程里跑，不占用 {@code LaunchController} 的单线程 worker）：</p>
 * <pre>
 * requestDeviceCode() → 显示 userCode / verificationUri → 按 interval 轮询 pollToken()
 *   → Pending：状态「等待授权…」继续轮询
 *   → Authorized：completeMicrosoftLogin() 换 MC 账号 → 回调 onSuccess → 自动关窗
 *   → Failed：状态显示原因，停轮询（窗口留着让用户重试或取消）
 * </pre>
 *
 * <p>取消用 {@link AtomicBoolean} 标志 + interrupt 唤醒 sleep，不碰 Thread.stop；
 * 关窗（onHidden）也会置位并中断线程，daemon 线程不会拖住 JVM。</p>
 */
public final class LoginDialog {

    /** 登录流程抽象：真实实现走 {@code LaunchController}，预览脚本用 mock 出假设备码。 */
    public interface Flow {
        MicrosoftAuth.DeviceCode requestDeviceCode() throws Exception;

        MicrosoftAuth.PollResult poll(MicrosoftAuth.DeviceCode code) throws Exception;

        AccountInfo complete(MicrosoftAuth.DeviceCode code, MicrosoftToken token) throws Exception;
    }

    private final Stage stage = new Stage();
    private final Flow flow;
    private final Consumer<AccountInfo> onSuccess;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private double dragX;
    private double dragY;
    private Thread worker;
    private MicrosoftAuth.DeviceCode deviceCode;

    private final Label titleLabel = new Label("微软账号登录");
    private final Label hintLabel = new Label("正在连接微软服务器…");
    private final Label codeLabel = new Label("------");
    private final Label copiedLabel = new Label();
    private final Button copyButton = new Button("复制代码");
    private final Label statusLabel = new Label("正在获取设备码…");
    private final Label detailLabel = new Label();
    private final Button openButton = new Button("打开浏览器");
    private final Button cancelButton = new Button("取消");
    /** 「已复制」提示的消失计时器（连续点击时重置）。 */
    private PauseTransition copiedTimer;

    public LoginDialog(Window owner, Flow flow, Consumer<AccountInfo> onSuccess) {
        this.flow = flow;
        this.onSuccess = onSuccess == null ? account -> {
        } : onSuccess;

        buildUi();

        stage.initOwner(owner);
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.initStyle(StageStyle.UNDECORATED);
        stage.setTitle("微软账号登录");
        stage.setResizable(false);

        Scene scene = new Scene(buildRoot(), 520, 340);
        var css = LoginDialog.class.getResource("/com/yjx/launcher/ui/launcher.css");
        if (css != null) {
            scene.getStylesheets().add(css.toExternalForm());
        }
        stage.setScene(scene);
        // 主题变量跟随全局（浅色 / 深色都能跟主窗口一致）
        com.yjx.launcher.ui.config.UiTheme.decorate(scene.getRoot());

        // 没有系统标题栏：拖标题那行移动窗口
        titleLabel.setOnMousePressed(e -> {
            dragX = e.getScreenX() - stage.getX();
            dragY = e.getScreenY() - stage.getY();
        });
        titleLabel.setOnMouseDragged(e -> {
            stage.setX(e.getScreenX() - dragX);
            stage.setY(e.getScreenY() - dragY);
        });

        // 关窗：停止轮询（标志位 + 唤醒），不做 Thread.stop
        stage.setOnHidden(e -> cancelPolling());
        scene.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                cancel();
                e.consume();
            }
        });
    }

    // ===== 对外 =====

    /** 打开对话框并开始真实登录（后台线程请求设备码 + 轮询）。 */
    public void show() {
        stage.show();
        if (worker != null) {
            return;
        }
        worker = new Thread(this::runFlow, "ylauncher-msa-login");
        worker.setDaemon(true);
        worker.start();
    }

    /** 预览脚本用：直接展示给定的设备码，不发起任何网络请求。 */
    public void showForPreview(MicrosoftAuth.DeviceCode code) {
        deviceCode = code;
        renderCode(code);
        statusLabel.setText("等待授权…");
        detailLabel.setText("请勿关闭本窗口，授权完成后会自动继续");
        stage.show();
    }

    public Stage stage() {
        return stage;
    }

    public boolean isShowing() {
        return stage.isShowing();
    }

    public String statusText() {
        return statusLabel.getText();
    }

    /** 停止轮询并关窗。 */
    public void cancel() {
        cancelPolling();
        if (stage.isShowing()) {
            stage.close();
        }
    }

    /** 同 {@link #cancel()}，供预览/外部收尾使用。 */
    public void close() {
        cancel();
    }

    // ===== UI =====

    private void buildUi() {
        titleLabel.getStyleClass().add("login-title");

        hintLabel.getStyleClass().add("login-hint");
        hintLabel.setWrapText(true);
        hintLabel.setMaxWidth(460);

        codeLabel.getStyleClass().add("login-code");
        codeLabel.setTooltip(new Tooltip("点击复制设备码"));
        codeLabel.setOnMouseClicked(e -> copyCode());

        copiedLabel.getStyleClass().add("login-copied");
        copiedLabel.setVisible(false);
        copiedLabel.setManaged(false);

        copyButton.getStyleClass().add("ghost-button");
        copyButton.setOnAction(e -> copyCode());

        statusLabel.getStyleClass().add("login-status");
        statusLabel.setWrapText(true);
        statusLabel.setMaxWidth(460);

        detailLabel.getStyleClass().add("login-detail");
        detailLabel.setWrapText(true);
        detailLabel.setMaxWidth(460);

        openButton.getStyleClass().add("ghost-button");
        openButton.setDisable(true);
        openButton.setOnAction(e -> openVerificationPage());

        cancelButton.getStyleClass().add("login-cancel-button");
        cancelButton.setOnAction(e -> cancel());
    }

    private VBox buildRoot() {
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox buttons = new HBox(10, openButton, spacer, cancelButton);
        buttons.setAlignment(Pos.CENTER_LEFT);

        // 设备码 + 「复制代码」按钮同一行；「已复制」提示单独一行，轮询状态覆盖不到它
        HBox codeRow = new HBox(10, codeLabel, copyButton);
        codeRow.setAlignment(Pos.CENTER_LEFT);
        HBox copiedRow = new HBox(10, copiedLabel);
        copiedRow.setAlignment(Pos.CENTER_LEFT);

        VBox root = new VBox(14, titleLabel, hintLabel, codeRow, copiedRow, statusLabel, detailLabel, buttons);
        root.getStyleClass().add("login-root");
        root.setPadding(new Insets(24));
        return root;
    }

    private void renderCode(MicrosoftAuth.DeviceCode code) {
        String userCode = code.userCode() == null ? "" : code.userCode();
        codeLabel.setText(userCode.isBlank() ? "------" : userCode);
        hintLabel.setText("浏览器已自动打开，请在网页中输入上面的代码。\n"
                + "若网页一直加载不出来，可以用手机或另一台设备访问 "
                + code.verificationUri() + " 输入同样的代码。");
        openButton.setDisable(false);
    }

    /** 设备码就绪后：自动复制到剪贴板 + 自动打开浏览器（省掉用户两步操作）。 */
    private void autoCopyAndOpen(MicrosoftAuth.DeviceCode code) {
        try {
            if (code.userCode() != null && !code.userCode().isBlank()) {
                ClipboardContent content = new ClipboardContent();
                content.putString(code.userCode());
                Clipboard.getSystemClipboard().setContent(content);
                showCopied("设备码已自动复制到剪贴板");
            }
        } catch (RuntimeException ignored) {
            // 剪贴板不可用不影响主流程
        }
        openVerificationPage();
    }

    private void copyCode() {
        MicrosoftAuth.DeviceCode code = deviceCode;
        if (code == null || code.userCode() == null) {
            return;
        }
        ClipboardContent content = new ClipboardContent();
        content.putString(code.userCode());
        Clipboard.getSystemClipboard().setContent(content);
        showCopied("已复制到剪贴板");
    }

    /** 显示「已复制」绿色提示，2 秒后自动隐藏（连续复制会重置计时）。 */
    private void showCopied(String text) {
        copiedLabel.setText(text);
        copiedLabel.setVisible(true);
        copiedLabel.setManaged(true);
        if (copiedTimer != null) {
            copiedTimer.stop();
        }
        copiedTimer = new PauseTransition(Duration.seconds(2));
        copiedTimer.setOnFinished(e -> {
            copiedLabel.setVisible(false);
            copiedLabel.setManaged(false);
        });
        copiedTimer.play();
    }

    private void openVerificationPage() {
        MicrosoftAuth.DeviceCode code = deviceCode;
        if (code == null || code.verificationUri() == null) {
            return;
        }
        String uri = code.verificationUri();
        Thread opener = new Thread(() -> {
            try {
                if (java.awt.Desktop.isDesktopSupported()) {
                    java.awt.Desktop.getDesktop().browse(java.net.URI.create(uri));
                    return;
                }
            } catch (Exception ignored) {
                // 落到下面的提示
            }
            Platform.runLater(() -> detailLabel.setText("打开浏览器失败，请手动访问 " + uri));
        }, "ylauncher-msa-browse");
        opener.setDaemon(true);
        opener.start();
    }

    // ===== 轮询 =====

    private void runFlow() {
        try {
            updateStatus("正在获取设备码…", "");
            MicrosoftAuth.DeviceCode code = flow.requestDeviceCode();
            if (cancelled.get()) {
                return;
            }
            deviceCode = code;
            Platform.runLater(() -> {
                renderCode(code);
                autoCopyAndOpen(code);
            });

            long deadlineNanos = System.nanoTime() + Math.max(30, code.expiresIn()) * 1_000_000_000L;
            int intervalSeconds = Math.max(1, code.interval());

            while (!cancelled.get() && System.nanoTime() < deadlineNanos) {
                MicrosoftAuth.PollResult result = flow.poll(code);
                if (cancelled.get()) {
                    return;
                }
                if (result instanceof MicrosoftAuth.Authorized authorized) {
                    updateStatus("授权成功，正在获取 Minecraft 账号…", "");
                    // flow.complete 正常返回 account 就说明服务已经完成提交：即使窗口刚好被关闭、
                    // cancelled 已置位，也不能丢弃这个结果，仍要回调 onSuccess 让界面与磁盘一致。
                    // 取消先赢时 flow.complete 会抛 login_cancelled，走下面的 catch 按取消忽略。
                    AccountInfo account = flow.complete(code, authorized.token());
                    Platform.runLater(() -> finishSuccess(account));
                    return;
                }
                if (result instanceof MicrosoftAuth.Failed failed) {
                    updateStatus("登录失败：" + failed.reason(), "");
                    return;
                }
                String detail = result instanceof MicrosoftAuth.Pending pending && pending.reason() != null
                        ? pending.reason() : "";
                updateStatus("等待授权…", detail);
                Thread.sleep(intervalSeconds * 1000L);
            }
            if (!cancelled.get()) {
                updateStatus("设备码已过期，请重新登录", "");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            if (!cancelled.get()) {
                updateStatus("登录失败：" + describe(e), "");
            }
        }
    }

    private void finishSuccess(AccountInfo account) {
        if (account == null) {
            statusLabel.setText("登录失败：没能获取账号信息");
            return;
        }
        statusLabel.setText("登录成功：" + account.username());
        detailLabel.setText("账号信息已保存，正在关闭窗口…");
        onSuccess.accept(account);
        PauseTransition delay = new PauseTransition(Duration.millis(1200));
        delay.setOnFinished(e -> {
            if (stage.isShowing()) {
                stage.close();
            }
        });
        delay.play();
    }

    private void updateStatus(String status, String detail) {
        Platform.runLater(() -> {
            if (cancelled.get()) {
                return;
            }
            statusLabel.setText(status);
            detailLabel.setText(detail == null ? "" : detail);
        });
    }

    private void cancelPolling() {
        cancelled.set(true);
        Thread current = worker;
        if (current != null) {
            current.interrupt();
        }
    }

    private static String describe(Throwable t) {
        Throwable current = t;
        while (current != null) {
            String message = current.getMessage();
            if (message != null && !message.isBlank()) {
                return message.length() > 120 ? message.substring(0, 117) + "..." : message;
            }
            current = current.getCause();
        }
        return t.getClass().getSimpleName();
    }
}
