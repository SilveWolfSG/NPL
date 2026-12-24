package com.yjx.launcher.net;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 下载器行为测试：全部请求都发往本机临时 HttpServer，不依赖外网。
 */
@Timeout(40)
class DownloaderTest {

    @TempDir
    Path tempDir;

    private HttpServer server;
    private ExecutorService serverExecutor;
    private String baseUrl;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        // 处理线程全部是守护线程，测试结束即使有 handler 还卡着也不会挂住 JVM
        serverExecutor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "test-http-server");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(serverExecutor);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
        if (serverExecutor != null) {
            serverExecutor.shutdownNow();
        }
    }

    @FunctionalInterface
    private interface Handler {
        void handle(HttpExchange exchange) throws Exception;
    }

    private void route(String path, Handler handler) {
        server.createContext(path, exchange -> {
            try {
                handler.handle(exchange);
            } catch (Exception ignored) {
                // 客户端取消/关流时服务端写响应会抛异常，测试里直接忽略
            } finally {
                exchange.close();
            }
        });
    }

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** 生成可重复的测试数据，内容随偏移变化，拼错位置很容易看出来。 */
    private static byte[] pattern(int length) {
        byte[] data = new byte[length];
        for (int i = 0; i < length; i++) {
            data[i] = (byte) ((i * 31 + 7) & 0xFF);
        }
        return data;
    }

    private static String sha1(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(data));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void writeBody(HttpExchange exchange, int status, byte[] data) throws IOException {
        exchange.sendResponseHeaders(status, data.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(data);
        }
    }

    private static long sizeQuietly(Path path) {
        try {
            return Files.size(path);
        } catch (IOException e) {
            return -1;
        }
    }

    private static void awaitCondition(java.util.function.BooleanSupplier condition, long timeoutMs)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(20);
        }
        fail("等待条件超时");
    }

    private static final class CallResult {
        final AtomicReference<Throwable> error = new AtomicReference<>();
        final AtomicReference<Integer> fetched = new AtomicReference<>();
        final AtomicLong elapsedMs = new AtomicLong();
    }

    private static Thread startDownload(Downloader downloader, List<Downloader.Task> tasks, CallResult result) {
        Thread caller = new Thread(() -> {
            long start = System.nanoTime();
            try {
                result.fetched.set(downloader.downloadAll(tasks, null));
            } catch (Throwable e) {
                result.error.set(e);
            } finally {
                result.elapsedMs.set(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
            }
        }, "test-download-caller");
        caller.setDaemon(true);
        caller.start();
        return caller;
    }

    // ===== 正常下载 =====

    @Test
    void downloadsFileAndReturnsFetchedCount() throws Exception {
        byte[] data = pattern(4096);
        route("/normal.bin", ex -> writeBody(ex, 200, data));
        Path target = tempDir.resolve("normal.bin");
        AtomicInteger progress = new AtomicInteger();
        try (Downloader dl = new Downloader(new Http(), 2)) {
            int fetched = dl.downloadAll(
                    List.of(new Downloader.Task("normal", baseUrl + "/normal.bin", target, sha1(data), data.length)),
                    (completed, total, label) -> progress.incrementAndGet());
            assertEquals(1, fetched);
        }
        assertEquals(1, progress.get());
        assertArrayEquals(data, Files.readAllBytes(target));
        assertFalse(Files.exists(tempDir.resolve("normal.bin.part")));
    }

    // ===== 取消 =====

    @Test
    @Timeout(15)
    void cancelDuringBodyTransferStopsQuicklyAndKeepsExistingTarget() throws Exception {
        byte[] old = utf8("已存在的完整文件");
        byte[] data = pattern(2 * 1024 * 1024);
        CountDownLatch firstChunkSent = new CountDownLatch(1);
        CountDownLatch releaseHandler = new CountDownLatch(1);
        AtomicInteger requests = new AtomicInteger();
        route("/slow-body.bin", ex -> {
            requests.incrementAndGet();
            ex.sendResponseHeaders(200, data.length);
            OutputStream out = ex.getResponseBody();
            out.write(data, 0, 8192);
            out.flush();
            firstChunkSent.countDown();
            releaseHandler.await(20, TimeUnit.SECONDS);
        });
        Path target = tempDir.resolve("slow-body.bin");
        Files.write(target, old);
        Path part = tempDir.resolve("slow-body.bin.part");

        CallResult result = new CallResult();
        Downloader dl = new Downloader(new Http(), 1);
        try {
            Thread caller = startDownload(dl,
                    List.of(new Downloader.Task("slow", baseUrl + "/slow-body.bin", target, sha1(data), data.length)),
                    result);
            assertTrue(firstChunkSent.await(10, TimeUnit.SECONDS));
            awaitCondition(() -> Files.exists(part) && sizeQuietly(part) > 0, 5000);
            // 再等一下，让工作线程真正阻塞在下一块 read 上
            Thread.sleep(150);

            long start = System.nanoTime();
            dl.cancel();
            long cancelMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            caller.join(5000);

            assertFalse(caller.isAlive(), "取消后下载线程应很快结束");
            assertTrue(cancelMs < 2000, "cancel 本身不能长时间阻塞，实际 " + cancelMs + "ms");
            assertTrue(result.elapsedMs.get() < 5000, "取消后整体应及时返回，实际 " + result.elapsedMs.get() + "ms");
            assertNotNull(result.error.get());
            assertTrue(result.error.get() instanceof InterruptedException,
                    "应抛 InterruptedException，实际 " + result.error.get());
            assertNull(result.fetched.get());
            assertArrayEquals(old, Files.readAllBytes(target), "不完整的内容不能替换已有 target");
            assertTrue(Files.exists(part), "取消不是失败，应保留 .part 供下次续传");
            assertEquals(1, requests.get(), "取消后不应重试");
        } finally {
            releaseHandler.countDown();
            dl.close();
        }
    }

    @Test
    @Timeout(15)
    void cancelWhileWaitingForResponseHeadersFinishesPromptly() throws Exception {
        CountDownLatch handlerEntered = new CountDownLatch(1);
        CountDownLatch releaseHandler = new CountDownLatch(1);
        route("/hang-headers.bin", ex -> {
            handlerEntered.countDown();
            releaseHandler.await(20, TimeUnit.SECONDS);
            writeBody(ex, 200, new byte[10]);
        });
        Path target = tempDir.resolve("hang-headers.bin");
        CallResult result = new CallResult();
        Downloader dl = new Downloader(new Http(), 1);
        try {
            Thread caller = startDownload(dl,
                    List.of(new Downloader.Task("hang", baseUrl + "/hang-headers.bin", target, null, 10)), result);
            assertTrue(handlerEntered.await(10, TimeUnit.SECONDS));
            Thread.sleep(100);

            long start = System.nanoTime();
            dl.cancel();
            long cancelMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            caller.join(5000);

            assertFalse(caller.isAlive(), "等响应头时取消也应很快结束，不能挂到读超时");
            assertTrue(cancelMs < 2000, "cancel 应快速返回，实际 " + cancelMs + "ms");
            assertNotNull(result.error.get());
            assertTrue(result.error.get() instanceof InterruptedException,
                    "实际 " + result.error.get());
            assertFalse(Files.exists(target));
        } finally {
            releaseHandler.countDown();
            dl.close();
        }
    }

    @Test
    @Timeout(15)
    void cancelDuringRetryBackoffStopsPromptlyAndDoesNotRetryAgain() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        CountDownLatch firstRequest = new CountDownLatch(1);
        route("/fail-500.bin", ex -> {
            requests.incrementAndGet();
            ex.sendResponseHeaders(500, -1);
            firstRequest.countDown();
        });
        Path target = tempDir.resolve("fail-500.bin");
        CallResult result = new CallResult();
        Downloader dl = new Downloader(new Http(), 1);
        try {
            Thread caller = startDownload(dl,
                    List.of(new Downloader.Task("f500", baseUrl + "/fail-500.bin", target, null, 10)), result);
            assertTrue(firstRequest.await(10, TimeUnit.SECONDS));
            // 等它进入 800ms 的退避等待再取消
            Thread.sleep(250);

            long start = System.nanoTime();
            dl.cancel();
            long cancelMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            caller.join(3000);

            assertFalse(caller.isAlive(), "退避等待期间取消应立即结束");
            assertTrue(cancelMs < 2000);
            assertTrue(result.elapsedMs.get() < 3000, "实际耗时 " + result.elapsedMs.get() + "ms");
            assertNotNull(result.error.get());
            assertTrue(result.error.get() instanceof InterruptedException,
                    "实际 " + result.error.get());
        } finally {
            dl.close();
        }
        assertEquals(1, requests.get(), "取消后不应再发起重试请求");
        assertFalse(Files.exists(target));
    }

    @Test
    void cancelBeforeStartAndRepeatedCancelAreIdempotent() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        route("/never.bin", ex -> {
            requests.incrementAndGet();
            writeBody(ex, 200, new byte[16]);
        });
        Path target = tempDir.resolve("never.bin");
        try (Downloader dl = new Downloader(new Http(), 2)) {
            dl.cancel();
            dl.cancel();
            dl.cancel();
            assertTrue(dl.isCancelled());
            assertThrows(InterruptedException.class, () -> dl.downloadAll(
                    List.of(new Downloader.Task("never", baseUrl + "/never.bin", target, null, 16)), null));
            // 取消之后再取消一次也不应有副作用
            dl.cancel();
        }
        assertEquals(0, requests.get(), "开始前已取消就不该发请求");
        assertFalse(Files.exists(target));
    }

    @Test
    @Timeout(20)
    void cancelAcrossMultipleWorkersLeavesNoStuckThreadsOrTargets() throws Exception {
        byte[] data = pattern(512 * 1024);
        int workers = 4;
        CountDownLatch allStarted = new CountDownLatch(workers);
        CountDownLatch releaseHandlers = new CountDownLatch(1);
        AtomicInteger requests = new AtomicInteger();
        route("/stress.bin", ex -> {
            requests.incrementAndGet();
            ex.sendResponseHeaders(200, data.length);
            OutputStream out = ex.getResponseBody();
            out.write(data, 0, 4096);
            out.flush();
            allStarted.countDown();
            releaseHandlers.await(20, TimeUnit.SECONDS);
        });
        List<Downloader.Task> tasks = new ArrayList<>();
        List<Path> targets = new ArrayList<>();
        for (int i = 0; i < workers; i++) {
            Path target = tempDir.resolve("stress-" + i + ".bin");
            targets.add(target);
            tasks.add(new Downloader.Task("stress-" + i, baseUrl + "/stress.bin", target, sha1(data), data.length));
        }
        CallResult result = new CallResult();
        Downloader dl = new Downloader(new Http(), workers);
        try {
            Thread caller = startDownload(dl, tasks, result);
            assertTrue(allStarted.await(10, TimeUnit.SECONDS));
            Thread.sleep(150);

            long start = System.nanoTime();
            dl.cancel();
            long cancelMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            caller.join(6000);

            assertFalse(caller.isAlive(), "多线程同时取消后应尽快全部收尾");
            assertTrue(cancelMs < 2000, "cancel 应快速返回，实际 " + cancelMs + "ms");
            assertNotNull(result.error.get());
            assertTrue(result.error.get() instanceof InterruptedException,
                    "实际 " + result.error.get());
            assertNull(result.fetched.get());
            for (Path target : targets) {
                assertFalse(Files.exists(target), "取消后不能留下半截 target: " + target.getFileName());
            }
            assertEquals(workers, requests.get(), "取消后不应重试或换源");
        } finally {
            releaseHandlers.countDown();
            dl.close();
        }
    }

    @Test
    @Timeout(15)
    void cancelledDownloadDoesNotPenaliseHealthySource() throws Exception {
        String candidate = baseUrl + "/healthy-source.bin";
        String fallback = "https://unsampled-net-test.example.test/a.jar";
        byte[] data = pattern(512 * 1024);
        CountDownLatch sent = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger requests = new AtomicInteger();
        route("/healthy-source.bin", ex -> {
            requests.incrementAndGet();
            ex.sendResponseHeaders(200, data.length);
            OutputStream out = ex.getResponseBody();
            out.write(data, 0, 4096);
            out.flush();
            sent.countDown();
            release.await(20, TimeUnit.SECONDS);
        });
        // 先把该 host 记为健康且有采样：清掉本进程里别的用例可能留下的冷却状态
        DownloadSource.recordSourceSuccess(candidate, 10);
        assertEquals(candidate, DownloadSource.orderCandidates(candidate, fallback).get(0),
                "前置条件：健康源应排在未采样源前面");

        Path target = tempDir.resolve("healthy-source.bin");
        CallResult result = new CallResult();
        Downloader dl = new Downloader(new Http(), 1);
        try {
            Thread caller = startDownload(dl, List.of(Downloader.Task.withFallback(
                    "healthy", candidate, fallback, target, sha1(data), data.length)), result);
            assertTrue(sent.await(10, TimeUnit.SECONDS));
            Thread.sleep(150);

            dl.cancel();
            caller.join(5000);
            assertFalse(caller.isAlive());
            assertNotNull(result.error.get());
            assertTrue(result.error.get() instanceof InterruptedException,
                    "实际 " + result.error.get());
        } finally {
            release.countDown();
            dl.close();
        }
        List<String> after = DownloadSource.orderCandidates(candidate, fallback);
        assertEquals(candidate, after.get(0),
                "用户取消不应把健康源记失败进入冷却，实际顺序: " + after);
        assertEquals(1, requests.get(), "取消后不应重试，也不应切到回退源");
    }

    // ===== 传输完整性 =====

    @Test
    @Timeout(25)
    void truncatedBodyIsRetriedAndFailsWithoutCreatingTarget() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        route("/truncated.bin", ex -> {
            requests.incrementAndGet();
            ex.sendResponseHeaders(200, 1000);
            OutputStream out = ex.getResponseBody();
            out.write(pattern(200));
            out.flush();
            // 只写 200 字节就关闭连接：声明的 Content-Length 是 1000
        });
        Path target = tempDir.resolve("truncated.bin");
        try (Downloader dl = new Downloader(new Http(), 1)) {
            // size=-1 且无 SHA1：期望大小只能从 Content-Length 推断
            Downloader.Task task = new Downloader.Task("truncated", baseUrl + "/truncated.bin", target, null, -1);
            IOException error = assertThrows(IOException.class, () -> dl.downloadAll(List.of(task), null));
            assertNotNull(error.getMessage());
        }
        assertEquals(3, requests.get(), "传输中断属于普通失败，应按原策略重试 3 次");
        assertFalse(Files.exists(target), "半截内容不能落盘成 target");
    }

    @Test
    @Timeout(20)
    void http416DiscardsPartAndRestartsFromScratch() throws Exception {
        byte[] data = pattern(100);
        Path target = tempDir.resolve("resume-416.bin");
        Path part = tempDir.resolve("resume-416.bin.part");
        Files.write(part, Arrays.copyOf(data, 10));
        AtomicInteger requests = new AtomicInteger();
        List<String> ranges = Collections.synchronizedList(new ArrayList<>());
        route("/resume-416.bin", ex -> {
            requests.incrementAndGet();
            String range = ex.getRequestHeaders().getFirst("Range");
            ranges.add(range == null ? "<none>" : range);
            if (range != null) {
                ex.sendResponseHeaders(416, -1);
            } else {
                writeBody(ex, 200, data);
            }
        });
        try (Downloader dl = new Downloader(new Http(), 1)) {
            int fetched = dl.downloadAll(
                    List.of(new Downloader.Task("r416", baseUrl + "/resume-416.bin", target, sha1(data), data.length)),
                    null);
            assertEquals(1, fetched);
        }
        assertEquals(2, requests.get());
        assertEquals("bytes=10-", ranges.get(0));
        assertEquals("<none>", ranges.get(1), "416 删掉 .part 后应不带 Range 从头下载");
        assertArrayEquals(data, Files.readAllBytes(target));
        assertFalse(Files.exists(part));
    }

    @Test
    void rangeIgnoredReturns200OverwritesPart() throws Exception {
        byte[] data = pattern(100);
        Path target = tempDir.resolve("range-ignored.bin");
        Path part = tempDir.resolve("range-ignored.bin.part");
        Files.write(part, Arrays.copyOf(data, 32));
        AtomicInteger requests = new AtomicInteger();
        AtomicReference<String> rangeSeen = new AtomicReference<>();
        route("/range-ignored.bin", ex -> {
            requests.incrementAndGet();
            rangeSeen.set(ex.getRequestHeaders().getFirst("Range"));
            writeBody(ex, 200, data);
        });
        try (Downloader dl = new Downloader(new Http(), 1)) {
            int fetched = dl.downloadAll(List.of(new Downloader.Task(
                    "ignored", baseUrl + "/range-ignored.bin", target, sha1(data), data.length)), null);
            assertEquals(1, fetched);
        }
        assertEquals("bytes=32-", rangeSeen.get());
        assertEquals(1, requests.get());
        assertArrayEquals(data, Files.readAllBytes(target), "200 必须从头覆盖 .part，不能把全量数据接在旧 .part 后面");
        assertFalse(Files.exists(part));
    }

    @Test
    void http206AppendsRemainingBytesToPart() throws Exception {
        byte[] data = pattern(100);
        Path target = tempDir.resolve("resume-206.bin");
        Path part = tempDir.resolve("resume-206.bin.part");
        Files.write(part, Arrays.copyOf(data, 40));
        AtomicInteger requests = new AtomicInteger();
        AtomicReference<String> rangeSeen = new AtomicReference<>();
        route("/resume-206.bin", ex -> {
            requests.incrementAndGet();
            rangeSeen.set(ex.getRequestHeaders().getFirst("Range"));
            ex.getResponseHeaders().add("Content-Range", "bytes 40-99/100");
            byte[] rest = Arrays.copyOfRange(data, 40, data.length);
            writeBody(ex, 206, rest);
        });
        try (Downloader dl = new Downloader(new Http(), 1)) {
            int fetched = dl.downloadAll(List.of(new Downloader.Task(
                    "r206", baseUrl + "/resume-206.bin", target, sha1(data), data.length)), null);
            assertEquals(1, fetched);
        }
        assertEquals("bytes=40-", rangeSeen.get());
        assertEquals(1, requests.get());
        assertArrayEquals(data, Files.readAllBytes(target));
        assertFalse(Files.exists(part));
    }

    @Test
    @Timeout(20)
    void contentRangeStartMismatchIsRejectedAndRedownloaded() throws Exception {
        byte[] data = pattern(100);
        byte[] wrong = new byte[60];
        Arrays.fill(wrong, (byte) 'X');
        Path target = tempDir.resolve("range-mismatch.bin");
        Path part = tempDir.resolve("range-mismatch.bin.part");
        Files.write(part, Arrays.copyOf(data, 40));
        AtomicInteger requests = new AtomicInteger();
        List<String> ranges = Collections.synchronizedList(new ArrayList<>());
        route("/range-mismatch.bin", ex -> {
            requests.incrementAndGet();
            String range = ex.getRequestHeaders().getFirst("Range");
            ranges.add(range == null ? "<none>" : range);
            if (range != null) {
                // 故意回错位的 206：起点 10 而不是请求的 40。60 字节错位数据追加到 40 字节后面
                // 恰好凑出 Task 期望的 100 字节，不校验 Content-Range 就会把错位数据当成完整文件。
                ex.getResponseHeaders().add("Content-Range", "bytes 10-69/70");
                writeBody(ex, 206, wrong);
            } else {
                writeBody(ex, 200, data);
            }
        });
        try (Downloader dl = new Downloader(new Http(), 1)) {
            // 没有 SHA1，只能靠 Content-Range 把错位数据拦下来
            int fetched = dl.downloadAll(List.of(new Downloader.Task(
                    "mismatch", baseUrl + "/range-mismatch.bin", target, null, 100)), null);
            assertEquals(1, fetched);
        }
        assertEquals(2, requests.get(), "错位的 206 应被拒绝并删掉 .part，随后从头重下");
        assertEquals("bytes=40-", ranges.get(0));
        assertEquals("<none>", ranges.get(1));
        assertArrayEquals(data, Files.readAllBytes(target), "最终文件必须来自重新下载的全量数据");
        assertFalse(Files.exists(part));
    }

    @Test
    @Timeout(25)
    void contentRangeMissingOrMalformedOn206IsRejected() throws Exception {
        byte[] data = pattern(100);
        byte[] old = utf8("OLD-TARGET-CONTENT");
        Path target = tempDir.resolve("range-broken.bin");
        Path part = tempDir.resolve("range-broken.bin.part");
        // .part 已有前 40 字节：第一次请求带 Range，被拒绝删掉 .part 后后续请求不再带 Range
        Files.write(part, Arrays.copyOf(data, 40));
        Files.write(target, old);
        AtomicInteger requests = new AtomicInteger();
        List<String> ranges = Collections.synchronizedList(new ArrayList<>());
        route("/range-broken.bin", ex -> {
            int n = requests.incrementAndGet();
            String range = ex.getRequestHeaders().getFirst("Range");
            ranges.add(range == null ? "<none>" : range);
            if (n == 1) {
                // 206 但完全没有 Content-Range：60 字节错位数据追加在 40 字节后面恰好凑够 100
                writeBody(ex, 206, new byte[60]);
            } else {
                // 206 但 Content-Range 格式非法：不带 Range 时从 0 覆盖写 100 字节也能凑够大小
                ex.getResponseHeaders().add("Content-Range", "bytes 0-99/not-a-number");
                writeBody(ex, 206, new byte[100]);
            }
        });
        try (Downloader dl = new Downloader(new Http(), 1)) {
            Downloader.Task task = new Downloader.Task(
                    "broken-range", baseUrl + "/range-broken.bin", target, null, 100);
            IOException error = assertThrows(IOException.class, () -> dl.downloadAll(List.of(task), null));
            assertTrue(error.getMessage().contains("Content-Range"), "实际消息: " + error.getMessage());
        }
        assertEquals(3, requests.get());
        assertEquals("bytes=40-", ranges.get(0));
        assertEquals("<none>", ranges.get(1), "被拒绝后应删掉 .part，后续不再带 Range");
        assertEquals("<none>", ranges.get(2));
        assertArrayEquals(old, Files.readAllBytes(target), "缺头或非法头的 206 数据不能拼进 target，也不能覆盖已有 target");
        assertFalse(Files.exists(part));
    }

    @Test
    @Timeout(25)
    void contentRangeTotalMismatchWithTaskSizeIsRejected() throws Exception {
        byte[] data = pattern(100);
        byte[] old = utf8("OLD-TARGET-CONTENT");
        Path target = tempDir.resolve("range-total.bin");
        Path part = tempDir.resolve("range-total.bin.part");
        Files.write(part, Arrays.copyOf(data, 40));
        Files.write(target, old);
        AtomicInteger requests = new AtomicInteger();
        List<String> ranges = Collections.synchronizedList(new ArrayList<>());
        route("/range-total.bin", ex -> {
            int n = requests.incrementAndGet();
            String range = ex.getRequestHeaders().getFirst("Range");
            ranges.add(range == null ? "<none>" : range);
            if (n == 1) {
                // 起点 40 与断点一致、格式也合法，但 total=120 与 Task.size=100 不一致；
                // 追加 60 字节恰好凑出 100，不校验 total 就会把 120 字节文件的前 100 字节当成功
                ex.getResponseHeaders().add("Content-Range", "bytes 40-119/120");
                writeBody(ex, 206, new byte[60]);
            } else {
                // 无 Range 时同样声明 total=120，却只发 100 字节；不校验 total 的代码会凑够 Task.size
                ex.getResponseHeaders().add("Content-Range", "bytes 0-119/120");
                writeBody(ex, 206, new byte[100]);
            }
        });
        try (Downloader dl = new Downloader(new Http(), 1)) {
            Downloader.Task task = new Downloader.Task(
                    "bad-total", baseUrl + "/range-total.bin", target, null, 100);
            IOException error = assertThrows(IOException.class, () -> dl.downloadAll(List.of(task), null));
            assertTrue(error.getMessage().contains("Content-Range"), "实际消息: " + error.getMessage());
        }
        assertEquals(3, requests.get());
        assertEquals("bytes=40-", ranges.get(0));
        assertEquals("<none>", ranges.get(1));
        assertArrayEquals(old, Files.readAllBytes(target), "total 与 Task.size 不符的 206 不能落盘");
        assertFalse(Files.exists(part));
    }

    @Test
    @Timeout(25)
    void partial206BodyShorterThanDeclaredTotalFailsSizeCheck() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        route("/partial-206.bin", ex -> {
            requests.incrementAndGet();
            // HTTP framing 完整（Content-Length=20，连接正常 EOF），但 Content-Range 声明 0-99/100：
            // 本次范围本应是 100 字节，只有利用 Content-Range 推断最终大小才能发现少了 80 字节
            ex.getResponseHeaders().add("Content-Range", "bytes 0-99/100");
            writeBody(ex, 206, pattern(20));
        });
        Path target = tempDir.resolve("partial-206.bin");
        try (Downloader dl = new Downloader(new Http(), 1)) {
            // size=-1 且无 SHA1、target 也不存在（否则 needsDownload 会直接跳过）：
            // 期望大小只能从 Content-Range 的 total 推断
            Downloader.Task task = new Downloader.Task(
                    "partial-206", baseUrl + "/partial-206.bin", target, null, -1);
            IOException error = assertThrows(IOException.class, () -> dl.downloadAll(List.of(task), null));
            assertTrue(error.getMessage().contains("Size mismatch"), "实际消息: " + error.getMessage());
        }
        assertEquals(3, requests.get());
        assertFalse(Files.exists(target), "截断的半截内容不能当成成功落盘");
        assertFalse(Files.exists(tempDir.resolve("partial-206.bin.part")));
    }

    @Test
    @Timeout(25)
    void sizeMismatchFailsAfterRetriesAndPreservesExistingTarget() throws Exception {
        byte[] old = utf8("OLD-TARGET-CONTENT");
        byte[] served = pattern(90);
        AtomicInteger requests = new AtomicInteger();
        route("/size-mismatch.bin", ex -> {
            requests.incrementAndGet();
            writeBody(ex, 200, served);
        });
        Path target = tempDir.resolve("size-mismatch.bin");
        Files.write(target, old);
        try (Downloader dl = new Downloader(new Http(), 1)) {
            Downloader.Task task = new Downloader.Task(
                    "size", baseUrl + "/size-mismatch.bin", target, null, 100);
            IOException error = assertThrows(IOException.class, () -> dl.downloadAll(List.of(task), null));
            assertTrue(error.getMessage().contains("Size mismatch"), "实际消息: " + error.getMessage());
        }
        assertEquals(3, requests.get());
        assertArrayEquals(old, Files.readAllBytes(target), "失败的下载不能覆盖已有的完整 target");
        assertFalse(Files.exists(tempDir.resolve("size-mismatch.bin.part")));
    }

    @Test
    @Timeout(25)
    void sha1MismatchFailsAndPreservesExistingTarget() throws Exception {
        byte[] old = utf8("OLD-TARGET-CONTENT");
        byte[] served = pattern(100);
        String wrongSha = sha1(utf8("completely different content"));
        AtomicInteger requests = new AtomicInteger();
        route("/sha-mismatch.bin", ex -> {
            requests.incrementAndGet();
            writeBody(ex, 200, served);
        });
        Path target = tempDir.resolve("sha-mismatch.bin");
        Files.write(target, old);
        try (Downloader dl = new Downloader(new Http(), 1)) {
            Downloader.Task task = new Downloader.Task(
                    "sha", baseUrl + "/sha-mismatch.bin", target, wrongSha, served.length);
            IOException error = assertThrows(IOException.class, () -> dl.downloadAll(List.of(task), null));
            assertTrue(error.getMessage().contains("SHA1 mismatch"), "实际消息: " + error.getMessage());
        }
        assertEquals(3, requests.get());
        assertArrayEquals(old, Files.readAllBytes(target), "校验失败不能覆盖已有的完整 target");
        assertFalse(Files.exists(tempDir.resolve("sha-mismatch.bin.part")));
    }

    @Test
    @Timeout(25)
    void failedDownloadKeepsExistingTargetAndLaterSuccessReplacesIt() throws Exception {
        byte[] old = utf8("OLD-TARGET-CONTENT");
        byte[] good = pattern(256);
        byte[] bad = pattern(256);
        bad[0] ^= 0x5A; // 同样大小、SHA1 不符
        String goodSha = sha1(good);
        AtomicBoolean serveGood = new AtomicBoolean(false);
        route("/replace.bin", ex -> writeBody(ex, 200, serveGood.get() ? good : bad));
        Path target = tempDir.resolve("replace.bin");
        Files.write(target, old);
        try (Downloader dl = new Downloader(new Http(), 1)) {
            Downloader.Task task = new Downloader.Task(
                    "replace", baseUrl + "/replace.bin", target, goodSha, good.length);
            assertThrows(IOException.class, () -> dl.downloadAll(List.of(task), null));
            assertArrayEquals(old, Files.readAllBytes(target), "校验失败时已有 target 必须原样保留");

            serveGood.set(true);
            assertEquals(1, dl.downloadAll(List.of(task), null));
            assertArrayEquals(good, Files.readAllBytes(target), "校验通过后应替换成新文件");
        }
    }

    @Test
    void existingTargetMatchingExpectationSkipsNetwork() throws Exception {
        byte[] data = pattern(128);
        AtomicInteger requests = new AtomicInteger();
        route("/skip.bin", ex -> {
            requests.incrementAndGet();
            writeBody(ex, 200, data);
        });
        Path withSha = tempDir.resolve("skip-sha.bin");
        Files.write(withSha, data);
        Path withSize = tempDir.resolve("skip-size.bin");
        Files.write(withSize, data);
        try (Downloader dl = new Downloader(new Http(), 2)) {
            int fetched = dl.downloadAll(List.of(
                    new Downloader.Task("skip-sha", baseUrl + "/skip.bin", withSha, sha1(data), data.length),
                    new Downloader.Task("skip-size", baseUrl + "/skip.bin", withSize, null, data.length)), null);
            assertEquals(0, fetched);
        }
        assertEquals(0, requests.get(), "已有文件符合期望时不应发起请求");
        assertArrayEquals(data, Files.readAllBytes(withSha));
        assertArrayEquals(data, Files.readAllBytes(withSize));
    }
}
