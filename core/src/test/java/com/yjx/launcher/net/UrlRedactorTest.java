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
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * URL 脱敏与异常文本检查：只连本机临时 HttpServer，查询串里放一个一眼能查出来的假 token。
 */
@Timeout(40)
class UrlRedactorTest {

    private static final String SECRET = "SECRET_TOKEN";

    @TempDir
    Path tempDir;

    private HttpServer server;
    private ExecutorService serverExecutor;
    private String baseUrl;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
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
                // 客户端超时/取消后服务端写响应会失败，测试里忽略
            } finally {
                exchange.close();
            }
        });
    }

    private static void assertNoSecret(Throwable error) {
        StringWriter sw = new StringWriter();
        error.printStackTrace(new PrintWriter(sw));
        String text = sw.toString();
        assertFalse(text.contains(SECRET), "异常文本泄漏了查询参数值:\n" + text);
        assertFalse(text.contains("token="), "异常文本不应包含查询参数:\n" + text);
        assertFalse(text.contains("user:pass"), "异常文本泄漏了 userinfo:\n" + text);
    }

    // ===== 纯函数 =====

    @Test
    void redactKeepsSchemeHostPortPathAndDropsSensitiveParts() {
        assertEquals("https://example.com/path",
                UrlRedactor.redact("https://example.com/path?a=1&b=2#frag"));
        assertEquals("https://example.com:8443/a/b.jar",
                UrlRedactor.redact("https://example.com:8443/a/b.jar?token=" + SECRET + "&sig=abc#frag"));
        assertEquals("https://example.com/a/b.jar",
                UrlRedactor.redact("https://user:pass@example.com/a/b.jar?token=" + SECRET));
        assertEquals("http://127.0.0.1:8080/x",
                UrlRedactor.redact("http://user@127.0.0.1:8080/x?token=" + SECRET));
        // 无查询串的正常地址原样保留
        assertEquals("https://example.com/a/b.jar", UrlRedactor.redact("https://example.com/a/b.jar"));
        assertEquals("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json",
                UrlRedactor.redact("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"));
    }

    @Test
    void redactHandlesMalformedAndEmptyUrls() {
        String chineseAndSpaces = "https://user:pass@example.com/文件 with space/路径?token=" + SECRET + "&x=1#frag";
        String redacted = UrlRedactor.redact(chineseAndSpaces);
        assertEquals("https://example.com/文件 with space/路径", redacted);
        assertFalse(redacted.contains(SECRET));

        assertEquals("not a url", UrlRedactor.redact("not a url?token=" + SECRET + "#frag"));
        assertEquals("", UrlRedactor.redact("?token=" + SECRET));
        assertEquals("", UrlRedactor.redact("#frag-" + SECRET));
        assertEquals("", UrlRedactor.redact(null));
        assertEquals("", UrlRedactor.redact(""));
        assertEquals("", UrlRedactor.redact("   "));
        assertEquals("https://example.com/onlypath", UrlRedactor.redact("https://example.com/onlypath?"));
        // fragment 里的 '?' 不能把 query 当成路径留下来
        assertEquals("https://example.com/p", UrlRedactor.redact("https://example.com/p#frag?token=" + SECRET));
        // 没有 scheme:// 的畸形写法也要把 userinfo 去掉
        assertEquals("example.com/path", UrlRedactor.redact("user:pass@example.com/path?token=" + SECRET));
    }

    @Test
    void redactHandlesProtocolRelativeAndMalformedSchemeUserInfo() {
        String protocolRelative = "//user:pass@host/path?token=" + SECRET + "&x=1";
        String redactedRelative = UrlRedactor.redact(protocolRelative);
        assertEquals("//host/path", redactedRelative);
        assertFalse(redactedRelative.contains("user"));
        assertFalse(redactedRelative.contains("pass"));
        assertFalse(redactedRelative.contains(SECRET));

        String malformedScheme = "https:/user:pass@host/path?token=" + SECRET + "&x=1";
        String redactedMalformed = UrlRedactor.redact(malformedScheme);
        assertEquals("https:/host/path", redactedMalformed);
        assertFalse(redactedMalformed.contains("user"));
        assertFalse(redactedMalformed.contains("pass"));
        assertFalse(redactedMalformed.contains(SECRET));

        // 正常带 scheme 的地址行为不变
        assertEquals("https://host/path", UrlRedactor.redact("https://user:pass@host/path?token=" + SECRET));
        assertEquals("//host:8080/path", UrlRedactor.redact("//host:8080/path"));

        // safeCause / sanitize 对这类写法的 userinfo 与查询串同样能识别
        IOException withSecret = new IOException("failed: " + malformedScheme);
        assertNull(UrlRedactor.safeCause(malformedScheme, withSecret));
        IOException withUserInfo = new IOException("bad credentials user:pass");
        assertNull(UrlRedactor.safeCause(protocolRelative, withUserInfo));

        IOException sanitized = UrlRedactor.sanitize(withSecret, malformedScheme);
        assertTrue(sanitized.getMessage().contains("https:/host/path"), sanitized.getMessage());
        assertNoSecret(sanitized);
        assertFalse(sanitized.toString().contains("user:pass"), sanitized.toString());
    }

    @Test
    void causeHoldingRawUrlOrSecretIsDroppedAndSanitized() {
        String raw = "https://example.com/path?token=" + SECRET;

        IOException clean = new IOException("connection reset");
        assertSame(clean, UrlRedactor.safeCause(raw, clean), "不含敏感串的 cause 应原样保留");
        assertSame(clean, UrlRedactor.sanitize(clean, raw), "干净的 IOException 不需要改写");

        IOException withRawUrl = new IOException("GET " + raw + " failed");
        assertNull(UrlRedactor.safeCause(raw, withRawUrl), "消息里带原始 URL 的 cause 必须丢弃");

        IOException nested = new IOException("wrapper", new IOException("rejected token " + SECRET));
        assertNull(UrlRedactor.safeCause(raw, nested), "cause 链深层泄漏也要丢弃");

        IOException sanitized = UrlRedactor.sanitize(withRawUrl, raw);
        assertTrue(sanitized.getMessage().contains("example.com/path"), sanitized.getMessage());
        assertNoSecret(sanitized);

        IOException secretOnly = new IOException("server rejected " + SECRET);
        IOException sanitizedSecret = UrlRedactor.sanitize(secretOnly, raw);
        assertTrue(sanitizedSecret.getMessage().contains("example.com/path"), sanitizedSecret.getMessage());
        assertNoSecret(sanitizedSecret);
    }

    // ===== Http =====

    @Test
    @Timeout(20)
    void httpErrorRedactsQueryButRequestKeepsIt() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        AtomicReference<String> rawQuery = new AtomicReference<>();
        route("/missing", ex -> {
            requests.incrementAndGet();
            rawQuery.set(ex.getRequestURI().getRawQuery());
            ex.sendResponseHeaders(404, -1);
        });
        String url = baseUrl + "/missing?token=" + SECRET + "&sig=abc123#frag";
        Http http = new Http();
        IOException error = assertThrows(IOException.class, () -> http.getBytes(url));
        String message = error.getMessage();
        assertTrue(message.contains("404"), message);
        assertTrue(message.contains("127.0.0.1"), message);
        assertTrue(message.contains("/missing"), message);
        assertNoSecret(error);
        assertEquals("token=" + SECRET + "&sig=abc123", rawQuery.get(),
                "实际请求必须原样带查询参数，脱敏只影响展示文本");
        // Http 只在网络异常时重试；拿到 404 响应就原样交给调用方
        assertEquals(1, requests.get());
    }

    @Test
    void httpInvalidUrlIsRedactedWithoutLeakingCause() {
        String url = "http://127.0.0.1:1234/bad path/中文?token=" + SECRET + "&x=1#frag";
        Http http = new Http();
        IOException error = assertThrows(IOException.class, () -> http.getBytes(url));
        assertTrue(error.getMessage().contains("无效的请求地址"), error.getMessage());
        assertTrue(error.getMessage().contains("127.0.0.1:1234/bad path/中文"), error.getMessage());
        assertNull(error.getCause(), "原始 IllegalArgumentException 的消息里带完整 URL，不能作为 cause 暴露");
        assertNoSecret(error);
    }

    @Test
    @Timeout(20)
    void httpTimeoutMessageIsRedacted() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        route("/hang", ex -> release.await(20, TimeUnit.SECONDS));
        String url = baseUrl + "/hang?token=" + SECRET + "&sig=abc123";
        Http http = new Http(1);
        try {
            IOException error = assertThrows(IOException.class, () -> http.getBytes(url));
            assertTrue(error.getMessage().contains("超时"), error.getMessage());
            assertTrue(error.getMessage().contains("127.0.0.1"), error.getMessage());
            assertTrue(error.getMessage().contains("/hang"), error.getMessage());
            assertNoSecret(error);
        } finally {
            release.countDown();
        }
    }

    @Test
    void httpSuccessStillReturnsBodyWithOriginalQuery() throws Exception {
        byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        AtomicReference<String> rawQuery = new AtomicReference<>();
        route("/ok", ex -> {
            rawQuery.set(ex.getRequestURI().getRawQuery());
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        Http http = new Http();
        byte[] result = http.getBytes(baseUrl + "/ok?token=" + SECRET + "&x=1");
        assertEquals("{\"ok\":true}", new String(result, StandardCharsets.UTF_8));
        assertEquals("token=" + SECRET + "&x=1", rawQuery.get());
    }

    // ===== JsonPost =====

    @Test
    @Timeout(15)
    void jsonPostEmptyResponseRedactsQueryAndSendsOriginal() throws Exception {
        AtomicReference<String> rawQuery = new AtomicReference<>();
        route("/empty", ex -> {
            rawQuery.set(ex.getRequestURI().getRawQuery());
            ex.getRequestBody().readAllBytes();
            ex.sendResponseHeaders(204, -1);
        });
        String url = baseUrl + "/empty?token=" + SECRET + "&sig=abc123";
        Http http = new Http();
        IOException error = assertThrows(IOException.class, () -> JsonPost.postJson(http, url, "{}"));
        assertTrue(error.getMessage().contains("204"), error.getMessage());
        assertTrue(error.getMessage().contains("127.0.0.1"), error.getMessage());
        assertTrue(error.getMessage().contains("/empty"), error.getMessage());
        assertNoSecret(error);
        assertEquals("token=" + SECRET + "&sig=abc123", rawQuery.get());
    }

    @Test
    @Timeout(15)
    void jsonPostTimeoutMessageIsRedacted() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        route("/hang-json", ex -> {
            ex.getRequestBody().readAllBytes();
            release.await(20, TimeUnit.SECONDS);
        });
        String url = baseUrl + "/hang-json?token=" + SECRET + "&sig=abc123";
        Http http = new Http();
        try {
            IOException error = assertThrows(IOException.class,
                    () -> JsonPost.postJson(http, url, "{\"a\":1}", 1));
            assertTrue(error.getMessage().contains("超时"), error.getMessage());
            assertTrue(error.getMessage().contains("127.0.0.1"), error.getMessage());
            assertTrue(error.getMessage().contains("/hang-json"), error.getMessage());
            assertNoSecret(error);
        } finally {
            release.countDown();
        }
    }

    @Test
    void jsonPostInvalidUrlIsRedacted() {
        String url = "http://127.0.0.1:1234/bad path/json?token=" + SECRET + "&x=1";
        Http http = new Http();
        IOException error = assertThrows(IOException.class, () -> JsonPost.postJson(http, url, "{}"));
        assertTrue(error.getMessage().contains("无效的请求地址"), error.getMessage());
        assertTrue(error.getMessage().contains("127.0.0.1:1234/bad path/json"), error.getMessage());
        assertNull(error.getCause());
        assertNoSecret(error);
    }

    // ===== Downloader =====

    @Test
    @Timeout(20)
    void downloaderHttpErrorRedactsQueryButSendsIt() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        AtomicReference<String> rawQuery = new AtomicReference<>();
        route("/missing.jar", ex -> {
            requests.incrementAndGet();
            rawQuery.set(ex.getRequestURI().getRawQuery());
            ex.sendResponseHeaders(404, -1);
        });
        Path target = tempDir.resolve("missing.jar");
        String url = baseUrl + "/missing.jar?token=" + SECRET + "&sig=abc123";
        try (Downloader dl = new Downloader(new Http(), 1)) {
            Downloader.Task task = new Downloader.Task("missing", url, target, null, 100);
            IOException error = assertThrows(IOException.class, () -> dl.downloadAll(java.util.List.of(task), null));
            assertTrue(error.getMessage().contains("404"), error.getMessage());
            assertTrue(error.getMessage().contains("127.0.0.1"), error.getMessage());
            assertTrue(error.getMessage().contains("/missing.jar"), error.getMessage());
            assertNoSecret(error);
        }
        assertEquals(3, requests.get());
        assertEquals("token=" + SECRET + "&sig=abc123", rawQuery.get(),
                "下载请求必须带原始查询参数，脱敏只影响错误文本");
        assertFalse(Files.exists(target));
    }

    @Test
    @Timeout(25)
    void downloaderShaMismatchRedactsQuery() throws Exception {
        byte[] data = new byte[256];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) i;
        }
        AtomicReference<String> rawQuery = new AtomicReference<>();
        route("/sha.jar", ex -> {
            rawQuery.set(ex.getRequestURI().getRawQuery());
            ex.sendResponseHeaders(200, data.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(data);
            }
        });
        Path target = tempDir.resolve("sha.jar");
        String url = baseUrl + "/sha.jar?token=" + SECRET + "&sig=abc123";
        String wrongSha;
        try {
            wrongSha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest("other".getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        try (Downloader dl = new Downloader(new Http(), 1)) {
            Downloader.Task task = new Downloader.Task("sha", url, target, wrongSha, data.length);
            IOException error = assertThrows(IOException.class, () -> dl.downloadAll(java.util.List.of(task), null));
            assertNotNull(error.getMessage());
            assertTrue(error.getMessage().contains("SHA1 mismatch"), error.getMessage());
            assertTrue(error.getMessage().contains("127.0.0.1"), error.getMessage());
            assertTrue(error.getMessage().contains("/sha.jar"), error.getMessage());
            assertNoSecret(error);
        }
        assertEquals("token=" + SECRET + "&sig=abc123", rawQuery.get());
        assertFalse(Files.exists(target));
    }
}
