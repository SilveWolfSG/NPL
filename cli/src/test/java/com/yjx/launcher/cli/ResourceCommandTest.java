package com.yjx.launcher.cli;

import com.sun.net.httpserver.HttpServer;
import com.yjx.launcher.net.Http;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** resource 子命令的下载地址脱敏测试：Modrinth API 走内存假响应，实际下载只连本机回环 HttpServer。 */
class ResourceCommandTest {

    private static final byte[] JAR_CONTENT = "fake-jar-bytes-for-cli-test".getBytes(StandardCharsets.UTF_8);
    private static final String JAR_SHA1 = sha1Hex(JAR_CONTENT);

    @Test
    void displayUrlKeepsSchemeHostPortAndPathOnly() {
        assertEquals("https://cdn.example.test/files/fake-mod.jar",
                ResourceCommand.displayUrl(
                        "https://user:pass@cdn.example.test/files/fake-mod.jar?token=SECRET&sig=abc#frag"));
        assertEquals("https://cdn.example.test/files/fake-mod.jar",
                ResourceCommand.displayUrl("https://cdn.example.test/files/fake-mod.jar"));
        assertEquals("http://127.0.0.1:8080/files/a.jar",
                ResourceCommand.displayUrl("http://127.0.0.1:8080/files/a.jar?token=SECRET&sig=x#part"));
        assertEquals("-", ResourceCommand.displayUrl(null));
        assertEquals("-", ResourceCommand.displayUrl("   "));
        assertEquals("-", ResourceCommand.displayUrl("?token=SECRET#frag"));
    }

    @Test
    void versionsCommandPrintsRedactedDownloadUrl() throws Exception {
        String rawUrl = "https://user:pass@cdn.example.test/files/fake-mod.jar?token=SECRET&sig=abc#frag";
        FakeModrinthHttpClient fake = new FakeModrinthHttpClient(
                versionsJson(rawUrl, JAR_CONTENT.length, JAR_SHA1));
        String out = captureStdout(() -> ResourceCommand.run(
                List.of("versions", "--project", "mr:fake", "--mc", "1.20.1", "--loader", "fabric"),
                httpWith(fake)));

        assertTrue(out.contains("Fake Mod 1.0"), out);
        assertTrue(out.contains("地址=https://cdn.example.test/files/fake-mod.jar"), out);
        assertFalse(out.contains("SECRET"), out);
        assertFalse(out.contains("token="), out);
        assertFalse(out.contains("sig="), out);
        assertFalse(out.contains("#frag"), out);
        assertFalse(out.contains("user:pass"), out);
        assertFalse(out.contains("pass@"), out);
        assertEquals(1, fake.apiRequests.size(), "应实际请求过一次 Modrinth 版本接口");
        assertEquals("api.modrinth.com", fake.apiRequests.get(0).uri().getHost());
        assertTrue(fake.apiRequests.get(0).uri().getPath().endsWith("/project/fake/version"));
    }

    @Test
    void downloadCommandPrintsRedactedUrlWhileRequestKeepsOriginalQuery(@TempDir Path tempDir) throws Exception {
        AtomicReference<String> receivedPath = new AtomicReference<>();
        AtomicReference<String> receivedQuery = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            receivedPath.set(exchange.getRequestURI().getRawPath());
            receivedQuery.set(exchange.getRequestURI().getRawQuery());
            if ("GET".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().add("Content-Type", "application/java-archive");
                exchange.sendResponseHeaders(200, JAR_CONTENT.length);
                try (OutputStream body = exchange.getResponseBody()) {
                    body.write(JAR_CONTENT);
                }
            } else {
                exchange.sendResponseHeaders(405, -1);
            }
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            String rawUrl = "http://127.0.0.1:" + port
                    + "/files/fake-mod.jar?token=SECRET&sig=abc#frag";
            FakeModrinthHttpClient fake = new FakeModrinthHttpClient(
                    versionsJson(rawUrl, JAR_CONTENT.length, JAR_SHA1));
            Path outDir = tempDir.resolve("downloads");
            String out = captureStdout(() -> ResourceCommand.run(
                    List.of("download", "--project", "mr:fake", "--out", outDir.toString(), "--keep"),
                    httpWith(fake)));

            assertTrue(out.contains("地址: http://127.0.0.1:" + port + "/files/fake-mod.jar"), out);
            assertFalse(out.contains("SECRET"), out);
            assertFalse(out.contains("token="), out);
            assertFalse(out.contains("sig="), out);
            assertFalse(out.contains("#frag"), out);
            assertTrue(out.contains("[完成]"), out);
            assertTrue(out.contains("SHA1 校验: 通过"), out);

            Path saved = outDir.resolve("fake-mod.jar");
            assertTrue(Files.isRegularFile(saved), "下载完成后应保留文件（--keep）");
            assertArrayEquals(JAR_CONTENT, Files.readAllBytes(saved));
            assertEquals("/files/fake-mod.jar", receivedPath.get());
            assertEquals("token=SECRET&sig=abc", receivedQuery.get(),
                    "实际下载请求必须保留原始签名查询参数");
        } finally {
            server.stop(0);
        }
    }

    private static String versionsJson(String fileUrl, long size, String sha1) {
        return """
                [
                  {
                    "id": "ver-1",
                    "project_id": "proj-1",
                    "name": "Fake Mod 1.0",
                    "version_number": "1.0.0",
                    "game_versions": ["1.20.1"],
                    "loaders": ["fabric"],
                    "files": [
                      {
                        "url": "%s",
                        "filename": "fake-mod.jar",
                        "size": %d,
                        "hashes": {"sha1": "%s"}
                      }
                    ],
                    "dependencies": []
                  }
                ]
                """.formatted(fileUrl, size, sha1);
    }

    private static String sha1Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(data));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static Http httpWith(FakeModrinthHttpClient fake) throws Exception {
        Http http = new Http();
        Field client = Http.class.getDeclaredField("client");
        client.setAccessible(true);
        client.set(http, fake);
        return http;
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static String captureStdout(ThrowingRunnable action) throws Exception {
        PrintStream original = System.out;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        PrintStream capture = new PrintStream(buffer, true, StandardCharsets.UTF_8);
        System.setOut(capture);
        try {
            action.run();
        } finally {
            capture.flush();
            System.setOut(original);
        }
        return buffer.toString(StandardCharsets.UTF_8);
    }

    /** 只拦截 Modrinth API 的内存假响应；本机回环地址的下载请求交给真实 HttpClient。 */
    private static final class FakeModrinthHttpClient extends HttpClient {
        private final String apiBody;
        private final List<HttpRequest> apiRequests = new ArrayList<>();
        private final HttpClient delegate = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();

        FakeModrinthHttpClient(String apiBody) {
            this.apiBody = apiBody;
        }

        @Override
        public Optional<CookieHandler> cookieHandler() {
            return Optional.empty();
        }

        @Override
        public Optional<Duration> connectTimeout() {
            return Optional.empty();
        }

        @Override
        public Redirect followRedirects() {
            return Redirect.NEVER;
        }

        @Override
        public Optional<ProxySelector> proxy() {
            return Optional.empty();
        }

        @Override
        public Optional<Authenticator> authenticator() {
            return Optional.empty();
        }

        @Override
        public Version version() {
            return Version.HTTP_1_1;
        }

        @Override
        public Optional<Executor> executor() {
            return Optional.empty();
        }

        @Override
        public SSLContext sslContext() {
            throw new UnsupportedOperationException();
        }

        @Override
        public SSLParameters sslParameters() {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler)
                throws IOException, InterruptedException {
            if ("api.modrinth.com".equals(request.uri().getHost())) {
                throw new AssertionError("API 请求不应走同步 send");
            }
            return delegate.send(request, handler);
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request,
                                                                HttpResponse.BodyHandler<T> handler,
                                                                HttpResponse.PushPromiseHandler<T> pushHandler) {
            return delegate.sendAsync(request, handler, pushHandler);
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request,
                                                                HttpResponse.BodyHandler<T> handler) {
            if ("api.modrinth.com".equals(request.uri().getHost())) {
                apiRequests.add(request);
                return CompletableFuture.completedFuture(
                        response(200, apiBody.getBytes(StandardCharsets.UTF_8)));
            }
            return delegate.sendAsync(request, handler);
        }

        @SuppressWarnings("unchecked")
        private static <T> HttpResponse<T> response(int status, byte[] body) {
            return (HttpResponse<T>) Proxy.newProxyInstance(FakeModrinthHttpClient.class.getClassLoader(),
                    new Class<?>[]{HttpResponse.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "statusCode" -> status;
                        case "body" -> body;
                        case "toString" -> "FakeHttpResponse[" + status + "]";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> null;
                    });
        }
    }
}
