package com.yjx.launcher.install;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yjx.launcher.LauncherPaths;
import com.yjx.launcher.env.SystemEnvironment;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 安装器处理只给 Maven 坐标和仓库地址的依赖：假版本 JSON 与假 JAR 都由本机临时 HttpServer 提供，
 * 通过 installLocal 走真实调用链，检查空响应、历史空缓存与正常缓存的实际行为。
 */
@Timeout(40)
class InstallerMavenDependencyTest {

    private static final String JAR_REL = "sample/dep/1/dep-1.jar";

    @TempDir
    Path tempDir;

    private HttpServer server;
    private ExecutorService serverExecutor;
    private String baseUrl;
    private LauncherPaths paths;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        serverExecutor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "test-maven-http-server");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(serverExecutor);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        paths = new LauncherPaths(tempDir.resolve("game"));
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
                // 客户端关流时服务端写响应可能抛异常，测试里直接忽略
            } finally {
                exchange.close();
            }
        });
    }

    private static byte[] fakeJar(int length) {
        byte[] data = new byte[length];
        for (int i = 0; i < length; i++) {
            data[i] = (byte) ((i * 17 + 3) & 0xFF);
        }
        return data;
    }

    private static void writeBody(HttpExchange exchange, int status, byte[] data) throws IOException {
        exchange.sendResponseHeaders(status, data.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(data);
        }
    }

    /** 只写 Maven 坐标 + 仓库根地址的版本 JSON，返回原文用于确认失败时未被改写。 */
    private String writeMavenOnlyVersion(String versionId, String repoRoot) throws IOException {
        Path versionJson = paths.versionJson(versionId);
        Files.createDirectories(versionJson.getParent());
        String text = "{\"id\":\"" + versionId + "\",\"type\":\"release\","
                + "\"mainClass\":\"net.minecraft.client.main.Main\","
                + "\"libraries\":[{\"name\":\"sample:dep:1\",\"url\":\"" + repoRoot + "\"}]}";
        Files.writeString(versionJson, text, StandardCharsets.UTF_8);
        return text;
    }

    private Installer.Installed install(String versionId) throws Exception {
        try (Installer installer = new Installer(paths, SystemEnvironment.detect(), false)) {
            return installer.installLocal(versionId, null);
        }
    }

    @Test
    void emptyResponseFailsInstallThenRecoversWhenServerHasContent() throws Exception {
        byte[] jar = fakeJar(2048);
        AtomicBoolean serveEmpty = new AtomicBoolean(true);
        AtomicInteger requests = new AtomicInteger();
        route("/repo/", ex -> {
            requests.incrementAndGet();
            if (serveEmpty.get()) {
                // 首次只有 HTTP 200 空响应：没有长度也不能留下 0 字节 JAR
                ex.sendResponseHeaders(200, -1);
            } else {
                writeBody(ex, 200, jar);
            }
        });
        String versionId = "maven-empty";
        String original = writeMavenOnlyVersion(versionId, baseUrl + "/repo/");
        Path jarPath = paths.library(JAR_REL);

        IOException error = assertThrows(IOException.class, () -> install(versionId));
        assertTrue(error.getMessage().contains("空响应"), "实际消息: " + error.getMessage());
        assertEquals(3, requests.get(), "空响应按普通失败重试 3 次");
        assertFalse(Files.exists(jarPath), "空响应失败不能生成 0 字节 JAR");
        assertFalse(Files.exists(jarPath.resolveSibling(jarPath.getFileName() + ".part")));
        assertEquals(original, Files.readString(paths.versionJson(versionId)),
                "安装失败不能把版本 JSON 改写成已安装状态");

        serveEmpty.set(false);
        Installer.Installed recovered = install(versionId);
        assertEquals(1, recovered.downloadedFiles(), "服务器改成非空内容后应重新下载成功");
        assertEquals(4, requests.get(), "恢复时只应多请求一次");
        assertArrayEquals(jar, Files.readAllBytes(jarPath), "落盘内容必须与服务端的非空 JAR 一致");
        assertEquals(jar.length, Files.size(jarPath));
        assertTrue(recovered.classpath().contains(jarPath.normalize()));
        assertNotNull(Files.readString(paths.versionJson(versionId)));

        Installer.Installed cached = install(versionId);
        assertEquals(0, cached.downloadedFiles(), "非空缓存存在后应跳过下载");
        assertEquals(4, requests.get(), "缓存命中不应再请求");
        assertArrayEquals(jar, Files.readAllBytes(jarPath));
    }

    @Test
    void zeroByteCacheFromEarlierEmptyResponseIsRedownloadedAndReplaced() throws Exception {
        byte[] jar = fakeJar(1500);
        AtomicInteger requests = new AtomicInteger();
        route("/repo/", ex -> {
            requests.incrementAndGet();
            writeBody(ex, 200, jar);
        });
        String versionId = "maven-zero-cache";
        writeMavenOnlyVersion(versionId, baseUrl + "/repo/");
        Path jarPath = paths.library(JAR_REL);
        Files.createDirectories(jarPath.getParent());
        Files.write(jarPath, new byte[0]); // 历史空响应留下的 0 字节缓存

        Installer.Installed first = install(versionId);
        assertEquals(1, requests.get(), "0 字节缓存不可信，应重新请求一次");
        assertEquals(1, first.downloadedFiles());
        assertArrayEquals(jar, Files.readAllBytes(jarPath), "应替换为服务端的非空内容");
        assertEquals(jar.length, Files.size(jarPath));

        Installer.Installed second = install(versionId);
        assertEquals(0, second.downloadedFiles());
        assertEquals(1, requests.get(), "替换后的非空缓存应命中，不再请求");
        assertArrayEquals(jar, Files.readAllBytes(jarPath));
    }

    @Test
    void normalMavenDependencyDownloadsOnceAndIsCached() throws Exception {
        byte[] jar = fakeJar(4096);
        AtomicInteger requests = new AtomicInteger();
        route("/repo/", ex -> {
            requests.incrementAndGet();
            writeBody(ex, 200, jar);
        });
        String versionId = "maven-normal";
        writeMavenOnlyVersion(versionId, baseUrl + "/repo/");
        Path jarPath = paths.library(JAR_REL);

        Installer.Installed first = install(versionId);
        assertEquals(1, requests.get(), "长度未知的正常 Maven 依赖第一次只请求一次");
        assertEquals(1, first.downloadedFiles());
        assertArrayEquals(jar, Files.readAllBytes(jarPath), "落盘内容必须完整");
        assertEquals(jar.length, Files.size(jarPath));
        assertFalse(Files.exists(jarPath.resolveSibling(jarPath.getFileName() + ".part")));

        Installer.Installed second = install(versionId);
        assertEquals(0, second.downloadedFiles(), "已有非空缓存时第二次安装应跳过");
        assertEquals(1, requests.get(), "第二次安装不应重新下载");
        assertArrayEquals(jar, Files.readAllBytes(jarPath));
    }
}
