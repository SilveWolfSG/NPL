package com.yjx.launcher.net;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 多线程下载器：跳过已存在且 SHA1 正确的文件，下载到 .part 后校验再落盘。
 */
public final class Downloader implements AutoCloseable {

    /** 单个下载项。sha1/size 可为 null（不校验）。 */
    public record Task(String label, String url, Path target, String sha1, long size) {
        public static Task of(String label, String url, Path target, String sha1) {
            return new Task(label, url, target, sha1, -1);
        }
    }

    public interface ProgressListener {
        void onProgress(int completed, int total, String currentLabel);
    }

    private static final ProgressListener NOOP = (c, t, l) -> {
    };

    private final Http http;
    private final ExecutorService pool;
    private final int threads;

    public Downloader(Http http) {
        this(http, 8);
    }

    public Downloader(Http http, int threads) {
        this.http = http;
        this.threads = Math.max(1, threads);
        this.pool = Executors.newFixedThreadPool(this.threads, r -> {
            Thread t = new Thread(r, "npl-download");
            t.setDaemon(true);
            return t;
        });
    }

    public int threads() {
        return threads;
    }

    /** 用户取消标志：分块拷贝时检查，已经开下的任务会尽快停。 */
    private volatile boolean cancelled;

    /** 取消下载：在途任务读到下一个分块就会抛 {@link InterruptedException}。 */
    public void cancel() {
        cancelled = true;
    }

    public boolean isCancelled() {
        return cancelled;
    }

    /** 下载全部任务，返回实际下载（非跳过）的数量。 */
    public int downloadAll(List<Task> tasks, ProgressListener listener) throws Exception {
        if (tasks.isEmpty()) {
            return 0;
        }
        ProgressListener cb = listener == null ? NOOP : listener;
        AtomicInteger done = new AtomicInteger();
        AtomicInteger fetched = new AtomicInteger();
        int total = tasks.size();

        List<Future<?>> futures = new ArrayList<>(total);
        for (Task t : tasks) {
            futures.add(pool.submit(() -> {
                try {
                    if (cancelled) {
                        return null;
                    }
                    if (needsDownload(t)) {
                        fetch(t);
                        fetched.incrementAndGet();
                    }
                } finally {
                    int d = done.incrementAndGet();
                    cb.onProgress(d, total, t.label());
                }
                return null;
            }));
        }

        Exception firstError = null;
        for (Future<?> f : futures) {
            try {
                f.get();
            } catch (java.util.concurrent.ExecutionException e) {
                if (firstError == null) {
                    firstError = e.getCause() instanceof Exception ex ? ex : e;
                }
            }
        }
        if (cancelled) {
            throw new InterruptedException("下载已取消");
        }
        if (firstError != null) {
            throw firstError;
        }
        return fetched.get();
    }

    private boolean needsDownload(Task t) {
        Path target = t.target();
        if (!Files.isRegularFile(target)) {
            return true;
        }
        if (t.sha1() == null) {
            return false;
        }
        try {
            return !t.sha1().equalsIgnoreCase(sha1Of(target));
        } catch (IOException e) {
            return true;
        }
    }

    /** 带重试的下载：连接被重置、读超时、SHA1 不符都会重试。 */
    private void fetch(Task t) throws IOException, InterruptedException {
        IOException last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                fetchOnce(t);
                return;
            } catch (IOException e) {
                last = e;
                if (attempt < 3) {
                    Thread.sleep(800L * attempt);
                }
            }
        }
        throw last == null ? new IOException("download failed: " + t.url()) : last;
    }

    private void fetchOnce(Task t) throws IOException, InterruptedException {
        if (cancelled) {
            throw new InterruptedException("下载已取消");
        }
        Files.createDirectories(t.target().getParent());
        Path part = t.target().resolveSibling(t.target().getFileName() + ".part");
        Files.deleteIfExists(part);

        HttpRequest req = HttpRequest.newBuilder(URI.create(t.url()))
                .version(java.net.http.HttpClient.Version.HTTP_1_1)
                .timeout(java.time.Duration.ofMinutes(5))
                .header("User-Agent", "NullPointerLauncher/0.1.0 (self-use launcher)")
                .GET()
                .build();

        HttpResponse<InputStream> resp = http.raw().send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (resp.statusCode() / 100 != 2) {
            // ofInputStream 的 body 是一条活着的连接：非 2xx 分支也必须关掉，
            // 否则每个 404/403 资源 ×3 次重试都会漏一条连接，最终把连接池耗光
            // （表现为后续请求无限挂起）。close 失败不影响抛给调用方的错误。
            try (InputStream body = resp.body()) {
                // 不读响应体：错误页内容没用，关掉让连接释放即可
            } catch (IOException ignored) {
                // 关闭失败就算了，不能让清理异常盖掉真正的 HTTP 错误
            }
            throw new IOException("HTTP " + resp.statusCode() + " for " + t.url());
        }
        // 分块拷贝（而不是 in.transferTo）：每个分块检查一次取消，
        // 否则几百 MB 的资源包要等整个文件下完才停得下来
        try (InputStream in = resp.body(); OutputStream out = Files.newOutputStream(part)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                if (cancelled) {
                    throw new InterruptedException("下载已取消");
                }
                out.write(buffer, 0, read);
            }
        }

        if (cancelled) {
            Files.deleteIfExists(part);
            throw new InterruptedException("下载已取消");
        }
        if (t.sha1() != null) {
            String actual = sha1Of(part);
            if (!t.sha1().equalsIgnoreCase(actual)) {
                Files.deleteIfExists(part);
                throw new IOException("SHA1 mismatch for " + t.url()
                        + " expected=" + t.sha1() + " actual=" + actual);
            }
        }
        Files.move(part, t.target(), StandardCopyOption.REPLACE_EXISTING);
    }

    public static String sha1Of(Path file) throws IOException {
        MessageDigest md = newDigest();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(md.digest());
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() {
        pool.shutdownNow();
    }
}
