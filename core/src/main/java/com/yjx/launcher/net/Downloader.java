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
import java.nio.file.StandardOpenOption;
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

    /**
     * 单个下载项。sha1/size 可为 null（不校验）。
     *
     * <p>{@code fallbackUrl} 是「镜像优先」时的官方回退地址：首选 URL 三次重试都失败后，
     * 换它再下两次（见 {@link #fetch(Task)}）。为 null 表示没有回退（仅官方 / 非镜像资源）。</p>
     */
    public record Task(String label, String url, Path target, String sha1, long size,
                       String fallbackUrl) {

        /** 兼容旧写法：没有回退地址。 */
        public Task(String label, String url, Path target, String sha1, long size) {
            this(label, url, target, sha1, size, null);
        }

        public static Task of(String label, String url, Path target, String sha1) {
            return new Task(label, url, target, sha1, -1);
        }

        /** 首选 URL + 官方回退 URL（下载源重写后的那一对）。 */
        public static Task withFallback(String label, String url, String fallbackUrl,
                                        Path target, String sha1, long size) {
            return new Task(label, url, target, sha1, size, fallbackUrl);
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

    /** 正在执行任务的线程（取消时打断阻塞在连接/响应头等待上的线程）。 */
    private final java.util.Set<Thread> workers = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 正在读取的响应体（取消时立刻关流，不必等 30 秒空闲看门狗或下一个分块）。 */
    private final java.util.Set<InputStream> activeBodies = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 取消下载：在途任务读到下一个分块就会抛 {@link InterruptedException}。
     * 同时打断阻塞在 HTTP 建连 / 响应头等待上的工作线程，并关闭正在读取的响应体，
     * 这样取消不需要等连接超时（最长 5 分钟）或空闲看门狗（30 秒）才生效。
     */
    public void cancel() {
        cancelled = true;
        for (Thread t : workers) {
            t.interrupt();
        }
        for (InputStream in : activeBodies) {
            try {
                in.close();
            } catch (IOException ignored) {
                // 关流失败不影响取消标志，工作线程下一个分块仍会检查 cancelled
            }
        }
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
                Thread worker = Thread.currentThread();
                workers.add(worker);
                try {
                    if (cancelled) {
                        return null;
                    }
                    if (needsDownload(t)) {
                        fetch(t);
                        fetched.incrementAndGet();
                    }
                } finally {
                    workers.remove(worker);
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
            // 没有 SHA1 但有大小：至少挡住下载中断留下的半截文件
            long expected = t.size();
            if (expected > 0) {
                try {
                    return Files.size(target) != expected;
                } catch (IOException e) {
                    return true;
                }
            }
            return false;
        }
        try {
            return !t.sha1().equalsIgnoreCase(sha1Of(target));
        } catch (IOException e) {
            return true;
        }
    }

    /**
     * 带重试的下载：连接被重置、读超时、SHA1 不符都会重试。
     *
     * <p>首选 URL（自动模式下是镜像）三次都失败后，如果 Task 带了不同的
     * {@code fallbackUrl}（官方地址），换官方再下两次——这就是「镜像失败自动回退官方」。
     * 用户取消抛的是 InterruptedException，不在这里捕获，所以取消不会被当成「源失败」。</p>
     *
     * <p>候选源按 {@link DownloadSource#orderCandidates} 排序：失败过的源冷却 15 秒排后面，
     * 响应慢的源也排后面（学习式多源选择）。</p>
     */
    private void fetch(Task t) throws IOException, InterruptedException {
        IOException last = null;
        for (String candidate : DownloadSource.orderCandidates(t.url(), t.fallbackUrl())) {
            // 首选 URL 三次重试，回退 URL 两次——与以前的语义一致
            int attempts = candidate.equals(t.url()) ? 3 : 2;
            for (int attempt = 1; attempt <= attempts; attempt++) {
                try {
                    long headMs = fetchOnce(t, candidate);
                    DownloadSource.recordSourceSuccess(candidate, headMs);
                    return;
                } catch (IOException e) {
                    last = e;
                    DownloadSource.recordSourceFailure(candidate);
                    if (cancelled) {
                        // 取消时关闭响应体会让 read 抛 IOException；这不是源失败，不要继续重试
                        throw new InterruptedException("下载已取消");
                    }
                    if (attempt < attempts) {
                        Thread.sleep(800L * attempt);
                    }
                }
            }
        }
        throw last == null ? new IOException("download failed: " + t.url()) : last;
    }

    /** 单个 URL 的一次下载尝试；成功返回「从发起到拿到响应头」的耗时（毫秒），用于源性能学习。 */
    private long fetchOnce(Task t, String url) throws IOException, InterruptedException {
        if (cancelled) {
            throw new InterruptedException("下载已取消");
        }
        Path parent = t.target().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path part = t.target().resolveSibling(t.target().getFileName() + ".part");
        // ===== 断点续传：已有的 .part 不丢，用 Range 请求从断点继续 =====
        long existing = Files.isRegularFile(part) ? Files.size(part) : 0;
        long expected = t.size();
        if (existing > 0 && expected > 0 && existing == expected) {
            // .part 已经完整（上次下完但没来得及改名）：直接校验复用，不再请求网络
            if (t.sha1() == null || t.sha1().equalsIgnoreCase(sha1Of(part))) {
                Files.move(part, t.target(), StandardCopyOption.REPLACE_EXISTING);
                return 1;
            }
            Files.deleteIfExists(part);
            existing = 0;
        }
        if (existing > 0 && (expected <= 0 || existing > expected)) {
            // 没有大小信息、或 .part 比预期还大：断点不可信，清掉重下
            Files.deleteIfExists(part);
            existing = 0;
        }
        boolean resumed = existing > 0;

        HttpResponse<InputStream> resp;
        long started = System.nanoTime();
        try {
            HttpRequest.Builder requestBuilder = HttpRequest.newBuilder(URI.create(url))
                    .version(java.net.http.HttpClient.Version.HTTP_1_1)
                    .timeout(java.time.Duration.ofMinutes(5))
                    .header("User-Agent", "NullPointerLauncher/0.1.1 (self-use launcher)");
            if (resumed) {
                requestBuilder.header("Range", "bytes=" + existing + "-");
            }
            HttpRequest req = requestBuilder.GET().build();
            resp = http.raw().send(req, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            throw e;
        } catch (IOException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IOException("请求失败: " + url + " (" + e + ")", e);
        }
        // 说明：上面的 RuntimeException 兜底覆盖两类情况：
        // 1) URL 本身不合法（含未编码空格/中文等，URI.create 抛 IllegalArgumentException）；
        // 2) 重定向 Location 里带未编码空格（实测 mod.mcimirror.top 对
        //    "Chat Reporting Helper.zip" 返回的 Location 就带空格），JDK 的 RedirectFilter
        //    会抛 IllegalArgumentException。它不是 IOException，不转成 IOException 的话
        //    fetch() 的「重试 3 次 + 官方回退」全都接不住，整个安装会被未检查异常直接中断。
        long headMs = Math.max(1, (System.nanoTime() - started) / 1_000_000);
        if (resp.statusCode() / 100 != 2) {
            // ofInputStream 的 body 是一条活着的连接：非 2xx 分支也必须关掉，
            // 否则每个 404/403 资源 ×3 次重试都会漏一条连接，最终把连接池耗光
            // （表现为后续请求无限挂起）。close 失败不影响抛给调用方的错误。
            try (InputStream body = resp.body()) {
                // 不读响应体：错误页内容没用，关掉让连接释放即可
            } catch (IOException ignored) {
                // 关闭失败就算了，不能让清理异常盖掉真正的 HTTP 错误
            }
            if (resp.statusCode() == 416 && resumed) {
                // 本地 .part 长度让服务器无法满足 Range（例如远端文件比版本 JSON 声明的小）：
                // 断点作废，删掉 .part 让下一次重试从 0 开始；否则会一直带着 Range 撞 416。
                Files.deleteIfExists(part);
                throw new IOException("HTTP 416 for " + url + "（断点失效，将从头重下）");
            }
            throw new IOException("HTTP " + resp.statusCode() + " for " + url);
        }
        // ===== 响应体读超时守卫 =====
        // HttpRequest.timeout 只覆盖到「响应头返回」；响应体读取本身没有超时，网络卡住时
        // read() 会永久阻塞（表现为安装卡死、取消也停不下来的假象）。这里用守护线程监控
        // 「最后读到数据」的时间：超过 30 秒没新数据就关闭流，read 抛 IOException 后
        // 走 fetch() 的重试/回退逻辑。
        final long idleTimeoutNanos = 30_000_000_000L;
        final java.util.concurrent.atomic.AtomicLong lastReadAt =
                new java.util.concurrent.atomic.AtomicLong(System.nanoTime());
        final java.util.concurrent.atomic.AtomicBoolean readFinished =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final InputStream body = resp.body();
        activeBodies.add(body);
        if (cancelled) {
            // cancel() 可能刚好发生在响应头拿到之后、登记之前：这里补一次检查，
            // 避免刚登记的响应体被 cancel() 漏掉而一直卡在读上
            activeBodies.remove(body);
            try {
                body.close();
            } catch (IOException ignored) {
                // 交给下面的取消异常
            }
            throw new InterruptedException("下载已取消");
        }
        Thread watchdog = new Thread(() -> {
            try {
                while (!readFinished.get()) {
                    Thread.sleep(5_000L);
                    if (readFinished.get()) {
                        return;
                    }
                    if (System.nanoTime() - lastReadAt.get() >= idleTimeoutNanos) {
                        try {
                            // 关闭流会让阻塞中的 read() 抛 IOException，由上层重试
                            body.close();
                        } catch (IOException ignored) {
                            // 关不掉也拦不住读线程，交给上层超时重试
                        }
                        return;
                    }
                }
            } catch (InterruptedException ignored) {
                // 下载结束时会 interrupt 收尾
            }
        }, "npl-download-idle-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
        // 分块拷贝（而不是 in.transferTo）：每个分块检查一次取消，
        // 否则几百 MB 的资源包要等整个文件下完才停得下来。
        // 206 = 服务器接受了 Range，追加写；200 = 不支持续传，从头覆盖写。
        boolean append = resumed && resp.statusCode() == 206;
        try (InputStream in = body;
             OutputStream out = append
                     ? Files.newOutputStream(part, StandardOpenOption.APPEND)
                     : Files.newOutputStream(part)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                lastReadAt.set(System.nanoTime());
                if (cancelled) {
                    throw new InterruptedException("下载已取消");
                }
                out.write(buffer, 0, read);
            }
        } finally {
            readFinished.set(true);
            watchdog.interrupt();
            activeBodies.remove(body);
        }

        if (cancelled) {
            // 保留 .part：取消不是失败，下次可以从断点继续
            throw new InterruptedException("下载已取消");
        }
        long actualSize = Files.size(part);
        if (expected > 0 && actualSize != expected) {
            // 没有 SHA1 的资源（例如 installer jar）以前完全不校验，连接提前断开时
            // read 正常返回 -1，半截文件会被当成下载成功落盘。大小不符一律算失败重下。
            Files.deleteIfExists(part);
            throw new IOException("Size mismatch for " + url + " expected=" + expected
                    + " actual=" + actualSize);
        }
        if (t.sha1() != null) {
            String actual = sha1Of(part);
            if (!t.sha1().equalsIgnoreCase(actual)) {
                Files.deleteIfExists(part);
                throw new IOException("SHA1 mismatch for " + url
                        + " expected=" + t.sha1() + " actual=" + actual);
            }
        }
        Files.move(part, t.target(), StandardCopyOption.REPLACE_EXISTING);
        return headMs;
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
