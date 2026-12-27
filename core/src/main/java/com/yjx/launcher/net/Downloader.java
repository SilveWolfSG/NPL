package com.yjx.launcher.net;

import java.io.IOException;
import java.io.InputStream;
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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 多线程下载器：跳过已存在且 SHA1 正确的文件，下载到 .part 后校验再落盘。
 */
public final class Downloader implements AutoCloseable {

    /**
     * 单个下载项。sha1 可为 null（不校验摘要）。
     *
     * <p>{@code size < 0} 表示长度未知（由响应头或自然 EOF 判断），{@code size == 0} 表示明确的
     * 零字节文件（只接受空响应体），{@code size > 0} 表示明确的文件大小。</p>
     *
     * <p>{@code requireNonEmpty} 用于必须非空的文件（依赖 JAR）：为 true 时已有 0 字节缓存不算命中、
     * 空响应体不被接受，即使元数据带着空内容的 SHA-1 也不行；历史版本把缺失长度写成的 {@code size == 0}
     * 在构造时按未知长度 {@code -1} 处理。通用任务默认 false，明确零字节的语义保持不变。</p>
     *
     * <p>{@code fallbackUrl} 是「镜像优先」时的官方回退地址：首选 URL 三次重试都失败后，
     * 换它再下两次（见 {@link #fetch(Task)}）。为 null 表示没有回退（仅官方 / 非镜像资源）。</p>
     */
    public record Task(String label, String url, Path target, String sha1, long size,
                       String fallbackUrl, boolean requireNonEmpty) {

        public Task {
            if (requireNonEmpty && size == 0) {
                // 必须非空的文件不存在「明确零字节」语义：旧版本写回的 size:0 是缺失长度的历史值
                size = -1;
            }
        }

        /** 兼容旧写法：没有回退地址，按通用下载语义允许合法空文件。 */
        public Task(String label, String url, Path target, String sha1, long size) {
            this(label, url, target, sha1, size, null, false);
        }

        /** 兼容旧写法：通用下载语义，允许合法空文件。 */
        public Task(String label, String url, Path target, String sha1, long size,
                    String fallbackUrl) {
            this(label, url, target, sha1, size, fallbackUrl, false);
        }

        public static Task of(String label, String url, Path target, String sha1) {
            return new Task(label, url, target, sha1, -1, null, false);
        }

        /** 首选 URL + 官方回退 URL（下载源重写后的那一对）。 */
        public static Task withFallback(String label, String url, String fallbackUrl,
                                        Path target, String sha1, long size) {
            return new Task(label, url, target, sha1, size, fallbackUrl, false);
        }

        /**
         * 必须非空的下载项（依赖 JAR）：历史 size:0 按未知长度处理，0 字节缓存与空响应都不算成功。
         */
        public static Task requiredNonEmpty(String label, String url, Path target, String sha1,
                                            long size, String fallbackUrl) {
            return new Task(label, url, target, sha1, size, fallbackUrl, true);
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
    /** 响应体空闲超时：超过这么久没读到新数据就关流，让上层按失败重试。 */
    private final long idleTimeoutNanos;

    /** 生产默认：30 秒没有新数据才关流。 */
    private static final long DEFAULT_IDLE_TIMEOUT_NANOS = 30_000_000_000L;

    /** 空内容的 SHA-1，用来识别「显式允许 0 字节」的任务。 */
    private static final String EMPTY_SHA1 = "da39a3ee5e6b4b0d3255bfef95601890afd80709";

    public Downloader(Http http) {
        this(http, 8);
    }

    public Downloader(Http http, int threads) {
        this(http, threads, DEFAULT_IDLE_TIMEOUT_NANOS);
    }

    /** 包内可见：本地测试用较短的空闲超时覆盖超时重试分支，生产构造仍默认 30 秒。 */
    Downloader(Http http, int threads, long idleTimeoutNanos) {
        if (idleTimeoutNanos <= 0) {
            throw new IllegalArgumentException("idleTimeoutNanos 必须大于 0");
        }
        this.http = http;
        this.threads = Math.max(1, threads);
        this.idleTimeoutNanos = idleTimeoutNanos;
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
     * 「置取消位」与「最终替换文件」共用的锁。临界区里只做一次本地的 rename，
     * 不会等网络，所以 cancel() 从这里经过时最多只等这一小下。
     */
    private final Object finishLock = new Object();

    /**
     * 取消下载：在途任务读到下一个分块就会抛 {@link InterruptedException}。
     * 同时打断阻塞在 HTTP 建连 / 响应头等待上的工作线程，并关闭正在读取的响应体，
     * 这样取消不需要等连接超时（最长 5 分钟）或空闲看门狗（30 秒）才生效。
     */
    public void cancel() {
        synchronized (finishLock) {
            cancelled = true;
        }
        // 打断和关流都放在锁外：这些操作可能涉及 IO，不能占着 finishLock 做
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

    /** 取消标志或线程中断位任意一个成立都按取消处理。 */
    private boolean cancelRequested() {
        return cancelled || Thread.currentThread().isInterrupted();
    }

    /** 校验通过后把 .part 换成正式文件；与 cancel() 串行，取消先生效时保留 .part、不动 target。 */
    private void promotePart(Path part, Path target) throws IOException, InterruptedException {
        synchronized (finishLock) {
            if (cancelRequested()) {
                throw new InterruptedException("下载已取消");
            }
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** 下载全部任务，返回实际下载（非跳过）的数量。 */
    public int downloadAll(List<Task> tasks, ProgressListener listener) throws Exception {
        if (cancelled) {
            // 开始前就已经取消：一个任务也不提交，直接按取消结束
            throw new InterruptedException("下载已取消");
        }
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
                // 线程池会复用线程：先清掉可能残留的中断位，免得刚开跑就以为自己被取消了
                Thread.interrupted();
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
                    // 取消可能刚好落在任务收尾阶段，还给线程池之前把中断位清掉
                    Thread.interrupted();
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
        if (t.requireNonEmpty()) {
            // 必须非空的文件：0 字节目标永远不能算有效缓存（包括元数据带着空内容 SHA-1 的情况）
            try {
                if (Files.size(target) == 0) {
                    return true;
                }
            } catch (IOException e) {
                return true;
            }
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
            if (expected < 0) {
                // 大小未知又没有 SHA1：0 字节目标不能证明是完整文件（旧版本收到 204 会留下这种空文件），重下
                try {
                    return Files.size(target) == 0;
                } catch (IOException e) {
                    return true;
                }
            }
            // 显式 size==0：只有 0 字节目标才是期望结果，非空缓存不能当成已完成
            try {
                return Files.size(target) != 0;
            } catch (IOException e) {
                return true;
            }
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
                    if (cancelRequested()) {
                        // 文件已经完整校验并落盘，这次成功照实记录；但整体仍按取消结束
                        throw new InterruptedException("下载已取消");
                    }
                    return;
                } catch (InterruptedException e) {
                    // 取消不是源失败：不记失败、不重试、不换候选源
                    throw e;
                } catch (IOException e) {
                    if (cancelRequested()) {
                        // 取消时关流或打断线程会让读/连接抛 IOException，不能把健康源记成失败
                        throw new InterruptedException("下载已取消");
                    }
                    last = e;
                    DownloadSource.recordSourceFailure(candidate);
                    if (attempt < attempts) {
                        try {
                            Thread.sleep(800L * attempt);
                        } catch (InterruptedException ie) {
                            // 退避等待期间被取消：立刻结束，不再继续下一次尝试
                            throw new InterruptedException("下载已取消");
                        }
                    }
                }
            }
        }
        throw last == null ? new IOException("download failed: " + UrlRedactor.redact(t.url())) : last;
    }

    /** Content-Range: bytes start-end/total；total 为 * 时记 -1。 */
    private record ContentRange(long start, long end, long total) {

        /** 本段声明的字节数，即 end-start+1。 */
        long length() {
            return end - start + 1;
        }

        static ContentRange parse(String header) {
            if (header == null) {
                return null;
            }
            java.util.regex.Matcher m = CONTENT_RANGE.matcher(header.strip());
            if (!m.matches()) {
                return null;
            }
            try {
                long start = Long.parseLong(m.group(1));
                long end = Long.parseLong(m.group(2));
                long total = "*".equals(m.group(3)) ? -1 : Long.parseLong(m.group(3));
                // 起点不能大于终点；总长已知时终点必须落在总长之内
                if (start > end || (total >= 0 && end >= total)) {
                    return null;
                }
                return new ContentRange(start, end, total);
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }

    private static final java.util.regex.Pattern CONTENT_RANGE =
            java.util.regex.Pattern.compile("(?i)bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)");

    /** 解析 Content-Length；缺失、非法或负数一律当作未知（-1）。 */
    private static long parseContentLength(HttpResponse<?> resp) {
        String raw = resp.headers().firstValue("Content-Length").orElse(null);
        if (raw == null) {
            return -1;
        }
        try {
            long len = Long.parseLong(raw.strip());
            return len >= 0 ? len : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * 这个任务是否允许空响应体（通用任务显式 size==0 或空内容的 SHA-1）。
     * 必须非空的任务一律不允许，哪怕元数据带着空内容摘要。
     */
    private static boolean allowsEmptyBody(Task t) {
        if (t.requireNonEmpty()) {
            return false;
        }
        if (t.size() == 0) {
            return true;
        }
        String sha1 = t.sha1();
        return sha1 != null && EMPTY_SHA1.equalsIgnoreCase(sha1.trim());
    }

    private static void closeQuietly(InputStream in) {
        if (in == null) {
            return;
        }
        try {
            in.close();
        } catch (IOException ignored) {
            // 清理失败不盖掉真正的错误
        }
    }

    /** 单个 URL 的一次下载尝试；成功返回「从发起到拿到响应头」的耗时（毫秒），用于源性能学习。 */
    private long fetchOnce(Task t, String url) throws IOException, InterruptedException {
        if (cancelRequested()) {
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
            // .part 已经等长（上次下完但没来得及改名）：只有带 SHA1 且校验通过才能直接复用。
            // 没有摘要时大小相同证明不了内容正确，丢弃后重新向服务器请求完整数据。
            if (t.sha1() != null && t.sha1().equalsIgnoreCase(sha1Of(part))) {
                promotePart(part, t.target());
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
            throw UrlRedactor.sanitize(e, url);
        } catch (RuntimeException e) {
            throw new IOException("请求失败: " + UrlRedactor.redact(url)
                    + " (" + e.getClass().getSimpleName() + ")",
                    UrlRedactor.safeCause(url, e));
        }
        // 说明：上面的 RuntimeException 兜底覆盖两类情况：
        // 1) URL 本身不合法（含未编码空格/中文等，URI.create 抛 IllegalArgumentException）；
        // 2) 重定向 Location 里带未编码空格（实测 mod.mcimirror.top 对
        //    "Chat Reporting Helper.zip" 返回的 Location 就带空格），JDK 的 RedirectFilter
        //    会抛 IllegalArgumentException。它不是 IOException，不转成 IOException 的话
        //    fetch() 的「重试 3 次 + 官方回退」全都接不住，整个安装会被未检查异常直接中断。
        // 注意：原始异常的消息里可能带完整 URL，所以只保留异常类型；cause 仅在确认不含敏感串时保留。
        long headMs = Math.max(1, (System.nanoTime() - started) / 1_000_000);
        int status = resp.statusCode();
        if (status != 200 && status != 206) {
            // ofInputStream 的 body 是一条活着的连接：被拒绝的状态码也必须关掉，
            // 否则每个 404/403 资源 ×3 次重试都会漏一条连接，最终把连接池耗光
            // （表现为后续请求无限挂起）。close 失败不影响抛给调用方的错误。
            try (InputStream body = resp.body()) {
                // 不读响应体：错误页内容没用，关掉让连接释放即可
            } catch (IOException ignored) {
                // 关闭失败就算了，不能让清理异常盖掉真正的 HTTP 错误
            }
            if (status == 416 && resumed) {
                // 本地 .part 长度让服务器无法满足 Range（例如远端文件比版本 JSON 声明的小）：
                // 断点作废，删掉 .part 让下一次重试从 0 开始；否则会一直带着 Range 撞 416。
                Files.deleteIfExists(part);
                throw new IOException("HTTP 416 for " + UrlRedactor.redact(url) + "（断点失效，将从头重下）");
            }
            throw new IOException("HTTP " + status + " for " + UrlRedactor.redact(url));
        }

        if (status == 206 && !resumed) {
            // 没带 Range 的请求只该收到 200；服务端擅自回 206 说明内容只是某个片段，不能当完整文件
            String header = resp.headers().firstValue("Content-Range").orElse(null);
            ContentRange declared = ContentRange.parse(header);
            long contentLength = parseContentLength(resp);
            closeQuietly(resp.body());
            Files.deleteIfExists(part);
            String shownRange = header == null ? "<缺失>" : header.strip();
            String shownLength = contentLength >= 0 ? String.valueOf(contentLength) : "<缺失>";
            if (declared != null && contentLength >= 0 && contentLength != declared.length()) {
                throw new IOException("Size mismatch for " + UrlRedactor.redact(url)
                        + "（未请求 Range 却收到 206 响应，Content-Range=" + shownRange
                        + " Content-Length=" + shownLength + "）: expected=" + declared.length()
                        + " actual=" + contentLength);
            }
            throw new IOException("未请求 Range 却收到 206 响应 for " + UrlRedactor.redact(url)
                    + "（Content-Range=" + shownRange + "）");
        }

        // 响应声明的大小：Task.size 未知（<0）时用它推断期望的最终文件大小，检测传输被截断
        long declaredTotal = -1;
        ContentRange range = null;
        // 本次响应体最多允许接收的字节数；-1 表示长度也未知，只能读到自然 EOF
        long expectedBytes = -1;
        long contentLength = parseContentLength(resp);
        if (status == 206) {
            String header = resp.headers().firstValue("Content-Range").orElse(null);
            range = ContentRange.parse(header);
            // 206 必须带合法的 Content-Range，且起点就是本次请求的断点，
            // 总长已知时还要和 Task.size 对得上，续上的还必须正好是剩余部分；
            // 否则数据会被拼到错误的偏移上，宁可删掉 .part 从头再来
            boolean valid = range != null
                    && range.start() == existing
                    && (expected <= 0 || range.total() < 0 || range.total() == expected)
                    && (expected <= 0 || range.end() + 1 == expected);
            if (!valid) {
                closeQuietly(resp.body());
                Files.deleteIfExists(part);
                throw new IOException("Content-Range 与本地断点不匹配: " + UrlRedactor.redact(url)
                        + " existing=" + existing + " header=" + (header == null ? "<缺失>" : header.strip()));
            }
            long segmentLength = range.length();
            if (contentLength >= 0 && contentLength != segmentLength) {
                // 头已经自相矛盾：分段长度和 Content-Length 对不上。此时尚未写入任何响应字节，
                // 直接拒绝这次响应并丢弃不可信的续传点，绝不把这段数据拼进 .part 或覆盖目标
                closeQuietly(resp.body());
                Files.deleteIfExists(part);
                throw new IOException("Size mismatch for " + UrlRedactor.redact(url)
                        + "（206 响应 Content-Length 与分段长度不符 Content-Range=" + header.strip()
                        + " Content-Length=" + contentLength + "）: expected=" + segmentLength
                        + " actual=" + contentLength);
            }
            expectedBytes = segmentLength;
            // total 已知用 total；为 * 时用「终点 + 1」作为至少应有的最终大小
            declaredTotal = range.total() >= 0 ? range.total() : range.end() + 1;
        } else if (status == 200) {
            declaredTotal = contentLength;
            if (expected > 0) {
                if (contentLength >= 0 && contentLength != expected) {
                    // 200 会从头覆盖整份文件：声明长度与任务大小不符时，在写入前就拒绝
                    closeQuietly(resp.body());
                    Files.deleteIfExists(part);
                    throw new IOException("Size mismatch for " + UrlRedactor.redact(url)
                            + "（200 响应 Content-Length 与任务大小不符）: expected=" + expected
                            + " actual=" + contentLength);
                }
                expectedBytes = expected;
            } else if (expected == 0) {
                if (contentLength > 0) {
                    // 明确零字节的任务只接受空响应体，声明非零长度直接拒绝
                    closeQuietly(resp.body());
                    Files.deleteIfExists(part);
                    throw new IOException("Size mismatch for " + UrlRedactor.redact(url)
                            + "（明确零长度任务收到非空响应）: expected=0 actual=" + contentLength);
                }
                expectedBytes = 0;
            } else if (contentLength >= 0) {
                // 长度未知：用 Content-Length 推断最终大小，接收量也不能超过它
                expectedBytes = contentLength;
            }
        }
        // ===== 响应体读超时守卫 =====
        // HttpRequest.timeout 只覆盖到「响应头返回」；响应体读取本身没有超时，网络卡住时
        // read() 会永久阻塞（表现为安装卡死、取消也停不下来的假象）。这里用守护线程监控
        // 「最后读到数据」的时间：超过 30 秒没新数据就关闭流，read 抛 IOException 后
        // 走 fetch() 的重试/回退逻辑。
        final java.util.concurrent.atomic.AtomicLong lastReadAt =
                new java.util.concurrent.atomic.AtomicLong(System.nanoTime());
        final java.util.concurrent.atomic.AtomicBoolean readFinished =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        // 默认 30 秒时仍每 5 秒醒一次；测试传入很短的超时时间时跟着缩短检查间隔
        final long watchdogSleepMs = Math.min(5_000L,
                Math.max(10L, TimeUnit.NANOSECONDS.toMillis(idleTimeoutNanos) / 4));
        final InputStream body = resp.body();
        activeBodies.add(body);
        if (cancelRequested()) {
            // cancel() 可能刚好发生在响应头拿到之后、登记之前：这里补一次检查，
            // 避免刚登记的响应体被 cancel() 漏掉而一直卡在读上
            activeBodies.remove(body);
            closeQuietly(body);
            throw new InterruptedException("下载已取消");
        }
        Thread watchdog = new Thread(() -> {
            try {
                while (!readFinished.get()) {
                    Thread.sleep(watchdogSleepMs);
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
        try {
            watchdog.start();
        } catch (RuntimeException | Error e) {
            // 看门狗没起来也要把响应流归还给连接池，不能让 activeBodies 里留一条没人管的连接
            activeBodies.remove(body);
            closeQuietly(body);
            throw e;
        }
        // 分块拷贝（而不是 in.transferTo）：每个分块检查一次取消，
        // 否则几百 MB 的资源包要等整个文件下完才停得下来。
        // 206 = 服务器接受了 Range，追加写；200 = 不支持续传，从头覆盖写。
        boolean append = resumed && status == 206;
        long received = 0;
        boolean overflow = false;
        try (InputStream in = body) {
            // 直接按偏移写文件：206 只从 existing 之后追加，200 从头写；写入的每一块都先通过长度和取消检查
            try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(part.toFile(), "rw")) {
                if (append) {
                    raf.seek(existing);
                } else {
                    raf.setLength(0);
                    raf.seek(0);
                }
                byte[] buffer = new byte[8192];
                while (true) {
                    int want = buffer.length;
                    if (expectedBytes >= 0) {
                        long remaining = expectedBytes - received;
                        if (remaining <= 0) {
                            // 已读满声明长度：再尝试读 1 字节确认服务器确实结束，而不是继续多发数据
                            int extra = in.read(buffer, 0, 1);
                            if (extra > 0) {
                                overflow = true;
                            }
                            break;
                        }
                        if (remaining < want) {
                            want = (int) remaining;
                        }
                    }
                    int read = in.read(buffer, 0, want);
                    if (read < 0) {
                        break;
                    }
                    if (read == 0) {
                        continue;
                    }
                    lastReadAt.set(System.nanoTime());
                    if (cancelRequested()) {
                        throw new InterruptedException("下载已取消");
                    }
                    raf.write(buffer, 0, read);
                    received += read;
                }
            }
        } finally {
            readFinished.set(true);
            watchdog.interrupt();
            activeBodies.remove(body);
            if (overflow) {
                // 响应体超出声明长度：本次尝试写入的数据不可信，回滚到尝试前的可信状态
                // （206 截断回原有 existing 前缀；200 删除本次生成的 .part）
                try {
                    if (append) {
                        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(part.toFile(), "rw")) {
                            raf.setLength(existing);
                        }
                    } else {
                        Files.deleteIfExists(part);
                    }
                } catch (IOException rollbackError) {
                    // 截断失败就整个丢掉，至少不能留下可能被下次当成可信前缀的坏文件
                    try {
                        Files.deleteIfExists(part);
                    } catch (IOException ignored) {
                        // 清理失败不盖掉真正的矛盾响应错误
                    }
                }
            }
        }

        if (overflow) {
            throw new IOException("Size mismatch for " + UrlRedactor.redact(url)
                    + "（响应体超出声明长度）: expected=" + expectedBytes + " actual>"
                    + expectedBytes);
        }

        if (cancelRequested()) {
            // 保留 .part：取消不是失败，下次可以从断点继续
            throw new InterruptedException("下载已取消");
        }
        // 200 却是 0 字节：只有任务明确期望空文件（size==0 或空内容 SHA-1）才算合法，否则按空响应失败。
        // 未知长度且没有空内容摘要时，空体同样不能证明是完整文件；204 等其它状态在上面已经拒绝。
        if (status == 200 && received == 0 && !allowsEmptyBody(t)) {
            Files.deleteIfExists(part);
            throw new IOException("空响应（Empty response）：HTTP 200 响应体为 0 字节 for "
                    + UrlRedactor.redact(url));
        }
        if (status == 206 && range != null && received != range.length()) {
            // 正常读到 EOF，但实际字节数和 Content-Range 声明的分段长度不一致：
            // 内容不完整或自相矛盾，删掉断点从头再来
            Files.deleteIfExists(part);
            throw new IOException("Size mismatch for " + UrlRedactor.redact(url)
                    + "（206 分段长度不符 Content-Range=" + range.start() + "-" + range.end() + "/"
                    + (range.total() < 0 ? "*" : range.total()) + "）: expected=" + range.length()
                    + " actual=" + received);
        }
        long actualSize = Files.size(part);
        if (t.requireNonEmpty() && actualSize == 0) {
            // 兜底：必须非空的文件绝不让 0 字节内容进入缓存
            Files.deleteIfExists(part);
            throw new IOException("空文件（Empty file）：依赖文件必须非空 for " + UrlRedactor.redact(url));
        }
        // 任务声明了大小（含明确的 0）就以任务为准；长度未知时才用响应头推断的最终大小
        long verifySize = expected >= 0 ? expected : declaredTotal;
        if (verifySize >= 0 && actualSize != verifySize) {
            // 没有 SHA1 的资源（例如 installer jar）以前完全不校验，连接提前断开时
            // read 正常返回 -1，半截文件会被当成下载成功落盘。大小不符一律算失败重下。
            Files.deleteIfExists(part);
            throw new IOException("Size mismatch for " + UrlRedactor.redact(url) + " expected=" + verifySize
                    + " actual=" + actualSize);
        }
        if (t.sha1() != null) {
            String actual = sha1Of(part);
            if (!t.sha1().equalsIgnoreCase(actual)) {
                Files.deleteIfExists(part);
                throw new IOException("SHA1 mismatch for " + UrlRedactor.redact(url)
                        + " expected=" + t.sha1() + " actual=" + actual);
            }
        }
        promotePart(part, t.target());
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
