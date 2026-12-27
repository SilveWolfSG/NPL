package com.yjx.launcher.install;

import com.google.gson.JsonParseException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yjx.launcher.LauncherPaths;
import com.yjx.launcher.env.SystemEnvironment;
import com.yjx.launcher.net.DownloadSource;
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
import java.util.HexFormat;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 安装器的资源索引阶段测试：假版本 JSON、假索引和假资源都由本机临时 HttpServer 提供。
 * 通过 installLocal 走完整安装路径，统计索引与资源文件的实际请求次数。
 */
@Timeout(40)
class InstallerAssetIndexTest {

    @TempDir
    Path tempDir;

    private HttpServer server;
    private ExecutorService serverExecutor;
    private String baseUrl;
    private LauncherPaths paths;
    private DownloadSource.Mode savedMojangMode;
    private String savedMojangCustomBase;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        // 处理线程全部是守护线程，测试结束即使有 handler 还在等也不会挂住 JVM
        serverExecutor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "test-installer-http-server");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(serverExecutor);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        savedMojangMode = DownloadSource.mojangMode();
        savedMojangCustomBase = DownloadSource.mojangCustomBase();
        // 资源对象地址由 MojangSource.ASSETS_BASE 拼出来，这里把原版镜像指到本机假服务，
        // 安装器就会用同一套镜像重写规则去本机拉取资源文件，不碰外网
        DownloadSource.setMojangCustomBase(baseUrl);
        DownloadSource.setMojangMode(DownloadSource.Mode.CUSTOM);
        paths = new LauncherPaths(tempDir.resolve("game"));
    }

    @AfterEach
    void stopServer() throws IOException {
        DownloadSource.setMojangMode(savedMojangMode);
        DownloadSource.setMojangCustomBase(savedMojangCustomBase);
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

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] pattern(int length) {
        byte[] data = new byte[length];
        for (int i = 0; i < length; i++) {
            data[i] = (byte) ((i * 29 + 11) & 0xFF);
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

    private static String indexJson(String name, String hash, long size) {
        return "{\"objects\":{\"" + name + "\":{\"hash\":\"" + hash + "\",\"size\":" + size + "}}}";
    }

    /** 写一份最小版本 JSON 到 LauncherPaths，返回写入的原始文本，用于确认失败时没有被改写。 */
    private String writeVersion(String versionId, String indexId, String indexUrl, byte[] indexBytes)
            throws IOException {
        Path versionJson = paths.versionJson(versionId);
        Files.createDirectories(versionJson.getParent());
        String text = "{\"id\":\"" + versionId + "\",\"type\":\"release\","
                + "\"mainClass\":\"net.minecraft.client.main.Main\","
                + "\"assetIndex\":{\"id\":\"" + indexId + "\","
                + "\"sha1\":\"" + sha1(indexBytes) + "\","
                + "\"size\":" + indexBytes.length + ","
                + "\"totalSize\":" + indexBytes.length + ","
                + "\"url\":\"" + indexUrl + "\"}}";
        Files.writeString(versionJson, text, StandardCharsets.UTF_8);
        return text;
    }

    private Installer.Installed install(String versionId) throws Exception {
        try (Installer installer = new Installer(paths, SystemEnvironment.detect(), true)) {
            return installer.installLocal(versionId, null);
        }
    }

    // ===== 首次安装：索引只请求一次，后续坏响应/不同内容都不影响 =====

    @Test
    void firstInstallRequestsIndexOnceAndIgnoresLaterBadResponse() throws Exception {
        byte[] assetData = utf8("asset payload from the verified index");
        String assetHash = sha1(assetData);
        byte[] indexBytes = utf8(indexJson("minecraft/test.bin", assetHash, assetData.length));
        AtomicInteger indexRequests = new AtomicInteger();
        AtomicInteger assetRequests = new AtomicInteger();
        route("/indexes/test-assets.json", ex -> {
            int n = indexRequests.incrementAndGet();
            if (n == 1) {
                writeBody(ex, 200, indexBytes);
            } else {
                writeBody(ex, 200, utf8("invalid-index"));
            }
        });
        route("/assets/", ex -> {
            assetRequests.incrementAndGet();
            writeBody(ex, 200, assetData);
        });
        String versionId = "test-version";
        writeVersion(versionId, "test-assets",
                baseUrl + "/indexes/test-assets.json?token=secret-index", indexBytes);

        Installer.Installed installed = install(versionId);

        assertEquals(1, indexRequests.get(), "首次安装只应请求索引一次");
        assertEquals(1, assetRequests.get(), "应使用本地索引里声明的资源对象");
        assertEquals(1, installed.assetCount());
        assertEquals(1, installed.downloadedFiles(), "资源文件下载一次（索引下载不计入返回的已下载数量）");
        Path cachedIndex = paths.assetIndexes().resolve("test-assets.json");
        assertArrayEquals(indexBytes, Files.readAllBytes(cachedIndex), "磁盘上的索引应是通过校验的合法内容");
        assertArrayEquals(assetData, Files.readAllBytes(paths.assetObject(assetHash)),
                "资源文件应按本地索引里的 hash 落盘");
    }

    @Test
    void secondValidIndexResponseIsNeverRequestedOrUsed() throws Exception {
        byte[] firstAsset = utf8("first asset from verified index");
        String firstHash = sha1(firstAsset);
        byte[] secondAsset = pattern(48);
        String secondHash = sha1(secondAsset);
        byte[] indexBytes = utf8(indexJson("minecraft/first.bin", firstHash, firstAsset.length));
        byte[] alternativeIndex = utf8("{\"objects\":{"
                + "\"minecraft/first.bin\":{\"hash\":\"" + firstHash + "\",\"size\":" + firstAsset.length + "},"
                + "\"minecraft/second.bin\":{\"hash\":\"" + secondHash + "\",\"size\":" + secondAsset.length + "}}}");
        AtomicInteger indexRequests = new AtomicInteger();
        AtomicInteger assetRequests = new AtomicInteger();
        route("/indexes/alt-assets.json", ex -> {
            int n = indexRequests.incrementAndGet();
            writeBody(ex, 200, n == 1 ? indexBytes : alternativeIndex);
        });
        route("/assets/", ex -> {
            assetRequests.incrementAndGet();
            writeBody(ex, 200, firstAsset);
        });
        String versionId = "alt-version";
        writeVersion(versionId, "alt-assets", baseUrl + "/indexes/alt-assets.json", indexBytes);

        Installer.Installed installed = install(versionId);

        assertEquals(1, indexRequests.get(), "即使第二次会返回另一份合法 JSON，也不应再请求");
        assertEquals(1, installed.assetCount(), "下载列表只能来自已经校验过的本地索引");
        assertEquals(1, assetRequests.get(), "第二份索引里额外的资源对象不应被下载");
        assertArrayEquals(firstAsset, Files.readAllBytes(paths.assetObject(firstHash)));
        assertFalse(Files.exists(paths.assetObject(secondHash)), "未校验的第二份索引内容不能产生资源文件");
    }

    // ===== 缓存命中与缓存损坏 =====

    @Test
    void validCacheMakesZeroIndexAndAssetRequestsOnSecondInstall() throws Exception {
        byte[] assetData = utf8("cached asset payload");
        String assetHash = sha1(assetData);
        byte[] indexBytes = utf8(indexJson("minecraft/cached.bin", assetHash, assetData.length));
        AtomicInteger indexRequests = new AtomicInteger();
        AtomicInteger assetRequests = new AtomicInteger();
        route("/indexes/cached-assets.json", ex -> {
            indexRequests.incrementAndGet();
            writeBody(ex, 200, indexBytes);
        });
        route("/assets/", ex -> {
            assetRequests.incrementAndGet();
            writeBody(ex, 200, assetData);
        });
        String versionId = "cached-version";
        writeVersion(versionId, "cached-assets", baseUrl + "/indexes/cached-assets.json", indexBytes);

        Installer.Installed first = install(versionId);
        assertEquals(1, first.downloadedFiles(), "首次只计资源文件下载一次（索引不计入）");
        assertEquals(1, indexRequests.get());
        assertEquals(1, assetRequests.get());

        Installer.Installed second = install(versionId);

        assertEquals(0, second.downloadedFiles(), "缓存都正确时应全部跳过");
        assertEquals(1, second.assetCount());
        assertEquals(1, indexRequests.get(), "已有正确索引缓存时该 URL 应为 0 请求");
        assertEquals(1, assetRequests.get(), "已有正确资源缓存时也不应再请求");
        assertArrayEquals(indexBytes, Files.readAllBytes(paths.assetIndexes().resolve("cached-assets.json")));
        assertArrayEquals(assetData, Files.readAllBytes(paths.assetObject(assetHash)));
    }

    @Test
    void corruptedIndexCacheIsRedownloadedAndNewLocalContentIsUsed() throws Exception {
        byte[] assetA = utf8("asset from the first index");
        String hashA = sha1(assetA);
        byte[] indexA = utf8(indexJson("minecraft/a.bin", hashA, assetA.length));
        byte[] assetB = pattern(40);
        String hashB = sha1(assetB);
        byte[] indexB = utf8(indexJson("minecraft/b.bin", hashB, assetB.length));
        AtomicInteger indexRequests = new AtomicInteger();
        AtomicInteger assetRequests = new AtomicInteger();
        route("/indexes/shared-assets.json", ex -> {
            int n = indexRequests.incrementAndGet();
            writeBody(ex, 200, n == 1 ? indexA : indexB);
        });
        route("/assets/", ex -> {
            assetRequests.incrementAndGet();
            String path = ex.getRequestURI().getPath();
            if (path.endsWith("/" + hashA)) {
                writeBody(ex, 200, assetA);
            } else if (path.endsWith("/" + hashB)) {
                writeBody(ex, 200, assetB);
            } else {
                ex.sendResponseHeaders(404, -1);
            }
        });

        writeVersion("cache-v1", "shared-assets", baseUrl + "/indexes/shared-assets.json", indexA);
        Installer.Installed first = install("cache-v1");
        assertEquals(1, first.assetCount());
        assertEquals(1, indexRequests.get());
        assertArrayEquals(assetA, Files.readAllBytes(paths.assetObject(hashA)));

        // 把索引缓存写坏：内容换成坏 JSON，长度也和版本 JSON 声明的不一样
        Path cachedIndex = paths.assetIndexes().resolve("shared-assets.json");
        Files.write(cachedIndex, utf8("{broken-cache"));

        // 新版本 JSON 仍引用同一个索引 id，但声明的是修正后的 indexB
        writeVersion("cache-v2", "shared-assets", baseUrl + "/indexes/shared-assets.json", indexB);
        Installer.Installed second = install("cache-v2");

        assertEquals(2, indexRequests.get(), "缓存损坏时应重新请求一次索引");
        assertEquals(1, second.assetCount());
        assertEquals(1, second.downloadedFiles(), "第二次只应下载索引，资源文件此前未落盘");
        assertArrayEquals(indexB, Files.readAllBytes(cachedIndex), "缓存应被重新下载的合法索引覆盖");
        assertArrayEquals(assetB, Files.readAllBytes(paths.assetObject(hashB)),
                "资源下载列表应来自重新下载后的本地索引");
        assertEquals(2, assetRequests.get(), "第一次下载资源 A，第二次下载资源 B");
    }

    // ===== 坏 JSON、空 JSON、下载失败 =====

    @Test
    void malformedIndexJsonFailsWithRedactedIoExceptionAndKeepsVersionJsonUnchanged() throws Exception {
        byte[] bad = utf8("invalid-index");
        AtomicInteger indexRequests = new AtomicInteger();
        route("/indexes/bad-assets.json", ex -> {
            indexRequests.incrementAndGet();
            writeBody(ex, 200, bad);
        });
        String versionId = "bad-version";
        String original = writeVersion(versionId, "bad-assets",
                baseUrl + "/indexes/bad-assets.json?token=secret-token-123", bad);

        IOException error = assertThrows(IOException.class, () -> install(versionId));

        assertTrue(error.getMessage().contains("bad-assets"), "消息应带索引 id: " + error.getMessage());
        assertTrue(error.getMessage().contains("/indexes/bad-assets.json"),
                "消息应带脱敏地址: " + error.getMessage());
        assertFalse(error.getMessage().contains("secret-token-123"),
                "消息不能泄露查询串: " + error.getMessage());
        assertTrue(error.getCause() instanceof JsonParseException,
                "应保留 JSON 解析异常作为 cause，实际: " + error.getCause());
        assertEquals(1, indexRequests.get(), "损坏的 JSON 已通过下载校验，不应重新联网");
        assertArrayEquals(bad, Files.readAllBytes(paths.assetIndexes().resolve("bad-assets.json")));
        assertEquals(original, Files.readString(paths.versionJson(versionId)),
                "解析失败不能把版本 JSON 改写成已安装状态");
    }

    @Test
    void emptyIndexJsonFailsWithRedactedIoExceptionAndKeepsVersionJsonUnchanged() throws Exception {
        byte[] empty = new byte[0];
        AtomicInteger indexRequests = new AtomicInteger();
        route("/indexes/empty-assets.json", ex -> {
            indexRequests.incrementAndGet();
            ex.sendResponseHeaders(200, -1);
        });
        String versionId = "empty-version";
        String original = writeVersion(versionId, "empty-assets",
                baseUrl + "/indexes/empty-assets.json?token=secret-empty", empty);

        IOException error = assertThrows(IOException.class, () -> install(versionId));

        assertTrue(error.getMessage().contains("空响应"), "实际消息: " + error.getMessage());
        assertTrue(error.getMessage().contains("empty-assets"), "消息应带索引 id: " + error.getMessage());
        assertTrue(error.getMessage().contains("/indexes/empty-assets.json"),
                "消息应带脱敏地址: " + error.getMessage());
        assertFalse(error.getMessage().contains("secret-empty"),
                "消息不能泄露查询串: " + error.getMessage());
        assertEquals(1, indexRequests.get(), "显式 size==0 的空索引只下载一次，解析失败后不应重试联网");
        Path cachedIndex = paths.assetIndexes().resolve("empty-assets.json");
        assertTrue(Files.isRegularFile(cachedIndex));
        assertEquals(0, Files.size(cachedIndex));
        assertEquals(original, Files.readString(paths.versionJson(versionId)),
                "解析失败不能把版本 JSON 改写成已安装状态");
    }

    @Test
    void indexDownloadFailureFailsInstallAndKeepsVersionJsonUnchanged() throws Exception {
        byte[] expected = utf8("{\"objects\":{}}");
        AtomicInteger indexRequests = new AtomicInteger();
        route("/indexes/missing-assets.json", ex -> {
            indexRequests.incrementAndGet();
            ex.sendResponseHeaders(404, -1);
        });
        String versionId = "missing-version";
        String original = writeVersion(versionId, "missing-assets",
                baseUrl + "/indexes/missing-assets.json?token=secret-missing", expected);

        IOException error = assertThrows(IOException.class, () -> install(versionId));

        assertTrue(error.getMessage().contains("404"), "实际消息: " + error.getMessage());
        assertFalse(error.getMessage().contains("secret-missing"),
                "错误消息不能泄露查询串: " + error.getMessage());
        assertEquals(3, indexRequests.get(), "下载失败按原策略重试 3 次");
        Path indexFile = paths.assetIndexes().resolve("missing-assets.json");
        assertFalse(Files.exists(indexFile), "下载失败不能生成索引文件");
        assertFalse(Files.exists(indexFile.resolveSibling("missing-assets.json.part")));
        assertEquals(original, Files.readString(paths.versionJson(versionId)),
                "下载失败不能把版本 JSON 改写成已安装状态");
    }
}
