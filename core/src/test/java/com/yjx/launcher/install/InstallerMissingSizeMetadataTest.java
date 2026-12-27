package com.yjx.launcher.install;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yjx.launcher.LauncherPaths;
import com.yjx.launcher.env.SystemEnvironment;
import com.yjx.launcher.model.AssetIndex;
import com.yjx.launcher.model.VersionJson;
import com.yjx.launcher.net.DownloadSource;
import com.yjx.launcher.net.Http;
import com.yjx.launcher.net.MojangSource;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 安装器处理缺省 size 的元数据：自定义版本 JSON 省略 assetIndex / logging file 的 size，
 * 资源索引里的对象也省略 size。缺失长度应保持未知，正常非空内容必须能下载成功并在第二次安装时命中缓存。
 */
@Timeout(40)
class InstallerMissingSizeMetadataTest {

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
        serverExecutor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "test-missing-size-http-server");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(serverExecutor);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        savedMojangMode = DownloadSource.mojangMode();
        savedMojangCustomBase = DownloadSource.mojangCustomBase();
        // 资源对象地址由 MojangSource.ASSETS_BASE 拼出来，把原版重写指到本机假服务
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

    private Installer.Installed install(String versionId) throws Exception {
        try (Installer installer = new Installer(paths, SystemEnvironment.detect(), true)) {
            return installer.installLocal(versionId, null);
        }
    }

    @Test
    void missingSizeMetadataDownloadsNonEmptyIndexAssetsAndLogConfig() throws Exception {
        byte[] assetData = utf8("non-empty asset without declared size");
        String assetHash = sha1(assetData);
        byte[] indexBytes = utf8("{\"objects\":{\"minecraft/no-size.bin\":{\"hash\":\""
                + assetHash + "\"}}}");
        byte[] logConfig = utf8("<Configuration>non-empty log4j config</Configuration>");
        AtomicInteger indexRequests = new AtomicInteger();
        AtomicInteger assetRequests = new AtomicInteger();
        AtomicInteger logRequests = new AtomicInteger();
        route("/indexes/no-size-index.json", ex -> {
            indexRequests.incrementAndGet();
            writeBody(ex, 200, indexBytes);
        });
        route("/assets/", ex -> {
            assetRequests.incrementAndGet();
            writeBody(ex, 200, assetData);
        });
        route("/log4j/client-no-size.xml", ex -> {
            logRequests.incrementAndGet();
            writeBody(ex, 200, logConfig);
        });

        String versionId = "missing-size-meta";
        Path versionJson = paths.versionJson(versionId);
        Files.createDirectories(versionJson.getParent());
        // 三个 size 字段全部省略，也没有 sha1：都应按未知长度处理，而不是明确零字节
        String versionText = "{\"id\":\"" + versionId + "\",\"type\":\"release\","
                + "\"mainClass\":\"net.minecraft.client.main.Main\","
                + "\"assetIndex\":{\"id\":\"no-size-index\","
                + "\"url\":\"" + baseUrl + "/indexes/no-size-index.json\"},"
                + "\"logging\":{\"client\":{\"argument\":\"-Dlog4j.configurationFile=${path}\","
                + "\"type\":\"log4j2-xml\",\"file\":{\"id\":\"client-no-size.xml\","
                + "\"url\":\"" + baseUrl + "/log4j/client-no-size.xml\"}}}}";
        Files.writeString(versionJson, versionText, StandardCharsets.UTF_8);

        // 先确认解析出来的元数据确实是未知长度（安装器会把这些值原样传进下载任务）
        MojangSource source = new MojangSource(new Http());
        VersionJson parsedVersion = source.gson().fromJson(versionText, VersionJson.class);
        assertNotNull(parsedVersion.assetIndex);
        assertNotNull(parsedVersion.logging.client.file);
        assertEquals(-1L, parsedVersion.assetIndex.size);
        assertEquals(-1L, parsedVersion.logging.client.file.size);
        AssetIndex parsedIndex = source.gson().fromJson(new String(indexBytes, StandardCharsets.UTF_8),
                AssetIndex.class);
        assertEquals(-1L, parsedIndex.objects.get("minecraft/no-size.bin").size);

        Installer.Installed first = install(versionId);

        assertEquals(1, indexRequests.get(), "缺省 size 的索引应正常下载一次");
        assertEquals(1, assetRequests.get(), "缺省 size 的资源对象应正常下载一次");
        assertEquals(1, logRequests.get(), "缺省 size 的 log4j 配置应正常下载一次");
        assertEquals(1, first.assetCount());
        assertEquals(1, first.downloadedFiles(), "资源对象下载计 1 次，索引与日志配置不计入返回数量");
        Path cachedIndex = paths.assetIndexes().resolve("no-size-index.json");
        Path assetFile = paths.assetObject(assetHash);
        Path logFile = paths.assets().resolve("log_configs").resolve("client-no-size.xml");
        assertArrayEquals(indexBytes, Files.readAllBytes(cachedIndex), "非空索引内容必须完整落盘");
        assertArrayEquals(assetData, Files.readAllBytes(assetFile), "非空资源对象内容必须完整落盘");
        assertArrayEquals(logConfig, Files.readAllBytes(logFile), "非空 log4j 配置内容必须完整落盘");
        assertFalse(Files.exists(cachedIndex.resolveSibling(cachedIndex.getFileName() + ".part")));
        assertFalse(Files.exists(assetFile.resolveSibling(assetFile.getFileName() + ".part")));
        assertFalse(Files.exists(logFile.resolveSibling(logFile.getFileName() + ".part")));

        Installer.Installed second = install(versionId);

        assertEquals(0, second.downloadedFiles(), "第二次安装应全部命中缓存");
        assertEquals(1, second.assetCount());
        assertEquals(1, indexRequests.get(), "已有非空索引缓存时不应再请求");
        assertEquals(1, assetRequests.get(), "已有摘要匹配的资源缓存时不应再请求");
        assertEquals(1, logRequests.get(), "已有非空日志配置缓存时不应再请求");
        assertArrayEquals(indexBytes, Files.readAllBytes(cachedIndex));
        assertArrayEquals(assetData, Files.readAllBytes(assetFile));
        assertArrayEquals(logConfig, Files.readAllBytes(logFile));
        assertTrue(Files.size(assetFile) > 0);
    }
}
