package com.yjx.launcher.ui;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.install.Installer;
import javafx.application.Platform;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * UI 与 core 的唯一接线点。
 *
 * <p>线程模型：内部持有一条 daemon 单线程 worker，所有阻塞的 core 调用
 * （列版本、安装、启动）都在这里串行执行；任何界面更新一律通过
 * {@link Platform#runLater} 回到 JavaFX Application Thread。
 * daemon 线程不会阻止 JVM 退出。</p>
 *
 * <p>节流：{@link LauncherService.Listener#onProgress} 由下载器线程池并发调用
 * （assets 阶段 3600 次），这里用 {@link AtomicLong} + 100ms 时间窗只放行
 * 窗口内的第一次更新；每个阶段切换时清空时间戳，保证首帧立刻可见。</p>
 */
public final class LaunchController implements AutoCloseable {

    /** 默认最大堆内存（MB）。 */
    public static final int DEFAULT_MEMORY_MB = 4096;

    /** 进度更新的最小间隔。 */
    private static final long PROGRESS_INTERVAL_NANOS = 100_000_000L;

    /** 界面回调：实现者（LaunchBar）保证在 JavaFX Application Thread 上被调用。 */
    public interface LaunchUi {

        /** 不确定进度：显示 Indeterminate 进度条 + 状态文字。 */
        void showIndeterminate(String text);

        /** 确定进度：0..1 + 状态文字。 */
        void showProgress(double fraction, String text);

        /** 流程结束：复位/填满进度条、恢复按钮，显示最终状态。 */
        void showFinished(String text, boolean success);
    }

    private final Path gameDir;
    private final String username;
    private final int memoryMb;
    private final LauncherService service;
    private final ExecutorService worker;
    private final AtomicLong lastProgressAt = new AtomicLong();
    private final AtomicBoolean busy = new AtomicBoolean();

    public LaunchController(Path gameDir) {
        this(gameDir, System.getProperty("user.name", "Player"), DEFAULT_MEMORY_MB);
    }

    public LaunchController(Path gameDir, String username, int memoryMb) {
        this.gameDir = gameDir.toAbsolutePath().normalize();
        this.username = (username == null || username.isBlank()) ? "Player" : username;
        this.memoryMb = memoryMb;
        this.service = new LauncherService(this.gameDir);
        this.worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "ylauncher-ui-worker");
            t.setDaemon(true);
            return t;
        });
    }

    public Path gameDir() {
        return gameDir;
    }

    public String username() {
        return username;
    }

    public int memoryMb() {
        return memoryMb;
    }

    /** 确保游戏目录存在（阻塞，后台线程调用）。 */
    private void ensureGameDir() throws IOException {
        Files.createDirectories(gameDir);
    }

    /**
     * 后台拉取官方版本清单。成功/失败回调都在 JavaFX 线程执行。
     */
    public void loadVersions(Consumer<List<LauncherService.VersionEntry>> onLoaded,
                             Consumer<String> onError) {
        worker.execute(() -> {
            try {
                ensureGameDir();
                List<LauncherService.VersionEntry> versions = service.listVersions();
                fx(() -> onLoaded.accept(versions));
            } catch (Throwable t) {
                String message = describe(t);
                fx(() -> onError.accept(message));
            }
        });
    }

    /**
     * 后台安装并启动指定版本。整个流程不会阻塞 JavaFX 线程，异常统一转成中文状态文字。
     */
    public void launch(String versionId, LaunchUi ui) {
        if (!busy.compareAndSet(false, true)) {
            return;
        }
        lastProgressAt.set(0L);
        worker.execute(() -> runJob(versionId, ui));
    }

    private void runJob(String versionId, LaunchUi ui) {
        final AtomicReference<String> stageText = new AtomicReference<>("准备中…");
        try {
            ensureGameDir();

            LauncherService.Listener listener = new LauncherService.Listener() {
                @Override
                public void onStage(String stage, String detail) {
                    String text = stageLabel(stage) + (detail == null || detail.isBlank() ? "" : " · " + detail);
                    stageText.set(text);
                    lastProgressAt.set(0L);
                    fx(() -> ui.showIndeterminate(text));
                }

                @Override
                public void onProgress(int done, int total, String current) {
                    pushProgress(ui, stageText.get(), done, total, current);
                }
            };

            Installer.Installed installed = service.install(versionId, listener);

            // Java 大版本校验：core 会自动挑选满足要求的 JRE，这里只检查本机是否存在。
            int required = safeRequiredJava(versionId);
            if (required > 0) {
                var runtimes = service.availableRuntimes();
                boolean hasRuntime = runtimes.stream().anyMatch(r -> r.majorVersion() >= required);
                if (!hasRuntime) {
                    String available = runtimes.stream()
                            .map(r -> "Java " + r.majorVersion())
                            .distinct()
                            .reduce((x, y) -> x + "/" + y)
                            .orElse("无");
                    finish(ui, "该版本需要 Java " + required + "，但本机只有 " + available
                            + "，已跳过启动（游戏已下载完成）", true);
                    return;
                }
            }

            fx(() -> ui.showIndeterminate("正在组装启动参数并启动游戏…"));
            Process process = service.launch(installed, username, memoryMb);
            finish(ui, "游戏已启动 (pid=" + process.pid() + ")", true);
        } catch (Throwable t) {
            String message = describe(t);
            finish(ui, "启动失败：" + message, false);
        } finally {
            busy.set(false);
        }
    }

    private int safeRequiredJava(String versionId) {
        try {
            return service.requiredJavaMajor(versionId);
        } catch (Exception e) {
            return -1;
        }
    }

    /**
     * 节流后的进度推送。下载器线程池会并发调用本方法。
     */
    private void pushProgress(LaunchUi ui, String stageText, int done, int total, String current) {
        if (total <= 0) {
            return;
        }
        boolean complete = done >= total;
        long now = System.nanoTime();
        long last = lastProgressAt.get();
        if (!complete) {
            if (now - last < PROGRESS_INTERVAL_NANOS) {
                return;
            }
            if (!lastProgressAt.compareAndSet(last, now)) {
                return;
            }
        } else {
            lastProgressAt.set(now);
        }

        double fraction = Math.min(1.0, Math.max(0.0, (double) done / total));
        int percent = (int) Math.round(fraction * 100);
        StringBuilder text = new StringBuilder(stageText)
                .append(' ').append(percent).append("% (")
                .append(done).append('/').append(total).append(')');
        if (current != null && !current.isBlank()) {
            text.append(" · ").append(shorten(current));
        }
        String statusText = text.toString();
        fx(() -> ui.showProgress(fraction, statusText));
    }

    private static void finish(LaunchUi ui, String text, boolean success) {
        fx(() -> ui.showFinished(text, success));
    }

    private static String stageLabel(String stage) {
        if (stage == null) {
            return "安装";
        }
        return switch (stage) {
            case "manifest" -> "获取版本清单";
            case "version" -> "获取版本文件";
            case "libraries" -> "下载依赖库";
            case "client" -> "下载客户端";
            case "natives" -> "解压本地库";
            case "assets" -> "下载资源文件";
            case "done" -> "安装完成";
            default -> stage;
        };
    }

    private static String shorten(String value) {
        return value.length() > 60 ? value.substring(0, 57) + "..." : value;
    }

    /** 取异常链里第一条非空消息，便于状态栏显示可读原因。 */
    private static String describe(Throwable t) {
        Throwable current = t;
        while (current != null) {
            String message = current.getMessage();
            if (message != null && !message.isBlank()) {
                return shorten(message);
            }
            current = current.getCause();
        }
        return t.getClass().getSimpleName();
    }

    private static void fx(Runnable action) {
        if (Platform.isFxApplicationThread()) {
            action.run();
        } else {
            Platform.runLater(action);
        }
    }

    @Override
    public void close() {
        worker.shutdownNow();
        service.close();
    }
}
