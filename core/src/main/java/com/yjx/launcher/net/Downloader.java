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
            throw new IOException("HTTP " + resp.statusCode() + " for " + t.url());
        }
        try (InputStream in = resp.body(); OutputStream out = Files.newOutputStream(part)) {
            in.transferTo(out);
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
