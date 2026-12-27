package com.yjx.launcher.install;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 旧版本目录补全测试：旧版本写回的版本 JSON 把依赖 artifact 的 size 写成了 0，
 * 但 libraries 里的依赖 JAR 必须非空。夹具取自已落盘的 versions/demo/demo.json，
 * 原始文件 187 字节，SHA-256 为
 * c66d183a531ffc3fc6daafde4dabcdc04daf01cdd1598c211b8dbafdb2479fcc，
 * 测试时只把其中的旧回环地址替换为本次临时 HttpServer 的地址。
 * 所有场景都通过真实的 Installer.installLocal 调用链，检查请求次数、文件字节与写回的版本 JSON。
 */
@Timeout(60)
class InstallerLegacyDependencySizeTest {

    private static final String FIXTURE_RESOURCE = "/fixtures/legacy-third-round-demo.json";
    private static final String FIXTURE_SHA256 =
            "c66d183a531ffc3fc6daafde4dabcdc04daf01cdd1598c211b8dbafdb2479fcc";
    private static final String LEGACY_URL = "http://127.0.0.1:50674/dep-1.jar";
    private static final String JAR_REL = "sample/dep/1/dep-1.jar";
    private static final String EMPTY_SHA1 = "da39a3ee5e6b4b0d3255bfef95601890afd80709";

    @TempDir
    Path tempDir;

    private HttpServer server;
    private ExecutorService serverExecutor;
    private String baseUrl;
    private LauncherPaths paths;
    private byte[] fixtureBytes;

    @BeforeEach
    void startServerAndLoadFixture() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        serverExecutor = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "test-legacy-dependency-http-server");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(serverExecutor);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        paths = new LauncherPaths(tempDir.resolve("game"));

        fixtureBytes = readFixtureBytes();
        assertEquals(FIXTURE_SHA256, sha256Hex(fixtureBytes),
                "夹具必须与旧版本实际写回的文件逐字节一致");
        assertEquals(187, fixtureBytes.length);

        // 先确认夹具本身就是会触发问题的旧记录：size 为 0、没有 sha1、path 与 url 齐全
        JsonObject root = JsonParser.parseString(new String(fixtureBytes, StandardCharsets.UTF_8))
                .getAsJsonObject();
        assertEquals("demo", root.get("id").getAsString());
        JsonObject library = root.getAsJsonArray("libraries").get(0).getAsJsonObject();
        assertEquals("sample:dep:1", library.get("name").getAsString());
        JsonObject artifact = library.getAsJsonObject("downloads").getAsJsonObject("artifact");
        assertEquals(JAR_REL, artifact.get("path").getAsString());
        assertEquals(0L, artifact.get("size").getAsLong(), "旧记录把缺失的大小写成了 0");
        assertEquals(LEGACY_URL, artifact.get("url").getAsString());
        assertFalse(artifact.has("sha1"), "旧记录没有摘要字段");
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

    private static byte[] readFixtureBytes() throws IOException {
        try (InputStream in = InstallerLegacyDependencySizeTest.class.getResourceAsStream(FIXTURE_RESOURCE)) {
            if (in == null) {
                throw new IOException("测试资源不存在: " + FIXTURE_RESOURCE);
            }
            return in.readAllBytes();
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

    /** 生成可重复的假 JAR 字节，长度与旧版本目录里那份 1299 字节示例文件一致。 */
    private static byte[] fakeJar(int length) {
        byte[] data = new byte[length];
        for (int i = 0; i < length; i++) {
            data[i] = (byte) ((i * 29 + 11) & 0xFF);
        }
        return data;
    }

    private static void writeBody(HttpExchange exchange, int status, byte[] data) throws IOException {
        exchange.sendResponseHeaders(status, data.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(data);
        }
    }

    private static String sha1(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(data));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 把夹具里的旧回环地址换成当前临时服务地址，其余内容（包括 size:0、无 sha1）保持不变。 */
    private String fixtureWithCurrentUrl() {
        String raw = new String(fixtureBytes, StandardCharsets.UTF_8);
        assertTrue(raw.contains("\"" + LEGACY_URL + "\""), "夹具应带旧的本地回环地址");
        return raw.replace(LEGACY_URL, baseUrl + "/dep-1.jar");
    }

    /** 在夹具原文基础上追加一个 sha1 字段，保留 size:0，用来模拟带摘要的旧记录。 */
    private String fixtureWithSha1(String digest) {
        String raw = new String(fixtureBytes, StandardCharsets.UTF_8);
        String withSha = raw.replace("\"size\":0,", "\"sha1\":\"" + digest + "\",\"size\":0,");
        assertTrue(withSha.contains("\"sha1\":\"" + digest + "\""));
        return withSha.replace(LEGACY_URL, baseUrl + "/dep-1.jar");
    }

    private String writeVersion(String versionId, String text) throws IOException {
        Path versionJson = paths.versionJson(versionId);
        Files.createDirectories(versionJson.getParent());
        Files.writeString(versionJson, text, StandardCharsets.UTF_8);
        return text;
    }

    private Installer.Installed install(String versionId) throws Exception {
        try (Installer installer = new Installer(paths, SystemEnvironment.detect(), false)) {
            return installer.installLocal(versionId, null);
        }
    }

    private JsonObject readArtifact(String versionId) throws IOException {
        JsonObject root = JsonParser.parseString(Files.readString(paths.versionJson(versionId), StandardCharsets.UTF_8))
                .getAsJsonObject();
        return root.getAsJsonArray("libraries").get(0).getAsJsonObject()
                .getAsJsonObject("downloads").getAsJsonObject("artifact");
    }

    private void assertNormalizedArtifact(String versionId) throws IOException {
        JsonObject artifact = readArtifact(versionId);
        assertEquals(-1L, artifact.get("size").getAsLong(),
                "补全成功后旧记录的 size:0 应写回未知长度 -1");
        assertEquals(JAR_REL, artifact.get("path").getAsString(), "path 不能被改写或丢失");
        assertEquals(baseUrl + "/dep-1.jar", artifact.get("url").getAsString(), "url 不能被改写或丢失");
        assertFalse(artifact.has("sha1"), "原记录没有摘要，写回时不应凭空添加");
    }

    private static void assertNoPart(Path jarPath) {
        assertFalse(Files.exists(jarPath.resolveSibling(jarPath.getFileName() + ".part")),
                "失败或成功后都不应残留 .part");
    }

    @Test
    void legacyZeroSizeWithValidNonEmptyCacheCompletesWithoutRequestsAndNormalizesJson() throws Exception {
        byte[] jar = fakeJar(1299);
        AtomicInteger requests = new AtomicInteger();
        route("/dep-1.jar", ex -> {
            requests.incrementAndGet();
            writeBody(ex, 200, jar);
        });
        writeVersion("demo", fixtureWithCurrentUrl());
        Path jarPath = paths.library(JAR_REL);
        Files.createDirectories(jarPath.getParent());
        Files.write(jarPath, jar);
        assertArrayEquals(jar, Files.readAllBytes(jarPath));

        Installer.Installed first = install("demo");
        assertEquals(0, requests.get(), "有效非空缓存应直接命中，不再请求服务器");
        assertEquals(0, first.downloadedFiles(), "缓存命中不计入下载数量");
        assertArrayEquals(jar, Files.readAllBytes(jarPath), "命中缓存不能改动原有 JAR 内容");
        assertEquals(1299, Files.size(jarPath));
        assertNormalizedArtifact("demo");
        assertNoPart(jarPath);

        Installer.Installed second = install("demo");
        assertEquals(0, requests.get(), "再次补全仍应保持零请求");
        assertEquals(0, second.downloadedFiles());
        assertArrayEquals(jar, Files.readAllBytes(jarPath));
        assertNormalizedArtifact("demo");
    }

    @Test
    void legacyZeroSizeWithoutCacheDownloadsOnceThenCachesAndNormalizesJson() throws Exception {
        byte[] jar = fakeJar(1299);
        AtomicInteger requests = new AtomicInteger();
        route("/dep-1.jar", ex -> {
            requests.incrementAndGet();
            writeBody(ex, 200, jar);
        });
        writeVersion("demo", fixtureWithCurrentUrl());
        Path jarPath = paths.library(JAR_REL);
        assertFalse(Files.exists(jarPath));

        Installer.Installed first = install("demo");
        assertEquals(1, requests.get(), "目标缺失时应重新请求一次非空 JAR");
        assertEquals(1, first.downloadedFiles());
        assertArrayEquals(jar, Files.readAllBytes(jarPath), "落盘内容必须与服务器的 1299 字节一致");
        assertEquals(1299, Files.size(jarPath));
        assertNormalizedArtifact("demo");
        assertNoPart(jarPath);

        Installer.Installed second = install("demo");
        assertEquals(1, requests.get(), "已有非空缓存后再次补全不应新增请求");
        assertEquals(0, second.downloadedFiles());
        assertArrayEquals(jar, Files.readAllBytes(jarPath));
        assertNormalizedArtifact("demo");
    }

    @Test
    void legacyZeroSizeWithZeroByteCacheRedownloadsValidJarAndNormalizesJson() throws Exception {
        byte[] jar = fakeJar(1299);
        AtomicInteger requests = new AtomicInteger();
        route("/dep-1.jar", ex -> {
            requests.incrementAndGet();
            writeBody(ex, 200, jar);
        });
        writeVersion("demo", fixtureWithCurrentUrl());
        Path jarPath = paths.library(JAR_REL);
        Files.createDirectories(jarPath.getParent());
        Files.write(jarPath, new byte[0]);
        assertEquals(0, Files.size(jarPath));

        Installer.Installed first = install("demo");
        assertEquals(1, requests.get(), "0 字节缓存不能当成有效 JAR，应重新请求");
        assertEquals(1, first.downloadedFiles());
        assertArrayEquals(jar, Files.readAllBytes(jarPath), "应替换为服务端的非空内容");
        assertEquals(1299, Files.size(jarPath));
        assertNormalizedArtifact("demo");
        assertNoPart(jarPath);

        Installer.Installed second = install("demo");
        assertEquals(1, requests.get(), "替换后的非空缓存应命中，不再新增请求");
        assertEquals(0, second.downloadedFiles());
        assertArrayEquals(jar, Files.readAllBytes(jarPath));
        assertNormalizedArtifact("demo");
    }

    @Test
    void legacyZeroSizeWithEmptyResponsesFailsRepeatedlyEvenWithZeroByteCacheThenRecovers() throws Exception {
        byte[] jar = fakeJar(1299);
        AtomicBoolean serveEmpty = new AtomicBoolean(true);
        AtomicInteger requests = new AtomicInteger();
        route("/dep-1.jar", ex -> {
            requests.incrementAndGet();
            if (serveEmpty.get()) {
                // 服务器持续返回 HTTP 200 空响应体
                ex.sendResponseHeaders(200, -1);
            } else {
                writeBody(ex, 200, jar);
            }
        });
        String original = writeVersion("demo", fixtureWithCurrentUrl());
        Path jarPath = paths.library(JAR_REL);
        assertFalse(Files.exists(jarPath));

        IOException noCacheError = assertThrows(IOException.class, () -> install("demo"));
        assertTrue(noCacheError.getMessage().contains("空响应"),
                "空响应应明确失败，实际消息: " + noCacheError.getMessage());
        assertEquals(3, requests.get(), "空响应按普通失败重试 3 次");
        assertFalse(Files.exists(jarPath), "空响应不能生成 0 字节 JAR");
        assertNoPart(jarPath);
        assertEquals(original, Files.readString(paths.versionJson("demo")),
                "安装失败不能把版本 JSON 写回成功状态");
        assertEquals(0L, readArtifact("demo").get("size").getAsLong(), "失败时旧记录的 size:0 保持原样");

        // 预置历史空缓存：仍必须重新请求，不能把 0 字节文件当有效缓存
        Files.createDirectories(jarPath.getParent());
        Files.write(jarPath, new byte[0]);
        IOException zeroCacheError = assertThrows(IOException.class, () -> install("demo"));
        assertTrue(zeroCacheError.getMessage().contains("空响应"),
                "空缓存遇到空响应仍应明确失败，实际消息: " + zeroCacheError.getMessage());
        assertEquals(6, requests.get(), "空缓存命中失败后应再次按 3 次重试请求，而不是零请求");
        assertEquals(0, Files.size(jarPath), "失败时旧的 0 字节文件可以保留，但不能被当成下载成功");
        assertNoPart(jarPath);
        assertEquals(original, Files.readString(paths.versionJson("demo")),
                "空缓存失败同样不能改写版本 JSON");

        serveEmpty.set(false);
        Installer.Installed recovered = install("demo");
        assertEquals(7, requests.get(), "服务器恢复非空后应只新增一次请求");
        assertEquals(1, recovered.downloadedFiles());
        assertArrayEquals(jar, Files.readAllBytes(jarPath), "恢复后必须替换为正确的非空 JAR");
        assertEquals(1299, Files.size(jarPath));
        assertNormalizedArtifact("demo");
        assertNoPart(jarPath);

        Installer.Installed cached = install("demo");
        assertEquals(7, requests.get(), "恢复后的非空缓存再次补全不应新增请求");
        assertEquals(0, cached.downloadedFiles());
        assertArrayEquals(jar, Files.readAllBytes(jarPath));
        assertNormalizedArtifact("demo");
    }

    @Test
    void legacyZeroSizeWithNonEmptySha1StillVerifiesDigestAndPreservesIt() throws Exception {
        byte[] jar = fakeJar(1299);
        AtomicInteger requests = new AtomicInteger();
        route("/dep-1.jar", ex -> {
            requests.incrementAndGet();
            writeBody(ex, 200, jar);
        });
        String goodDigest = sha1(jar);

        // 摘要正确：仍按 SHA1 校验并下载，成功后 size 规范化为 -1，摘要字段原样保留
        writeVersion("demo", fixtureWithSha1(goodDigest));
        Path jarPath = paths.library(JAR_REL);
        Installer.Installed first = install("demo");
        assertEquals(1, requests.get());
        assertEquals(1, first.downloadedFiles());
        assertArrayEquals(jar, Files.readAllBytes(jarPath), "摘要匹配的非空内容应落盘");
        JsonObject normalized = readArtifact("demo");
        assertEquals(-1L, normalized.get("size").getAsLong(), "成功后 size:0 应规范化为 -1");
        assertEquals(goodDigest, normalized.get("sha1").getAsString(), "原有 sha1 不能被丢失");
        assertEquals(JAR_REL, normalized.get("path").getAsString());
        assertEquals(baseUrl + "/dep-1.jar", normalized.get("url").getAsString());

        Installer.Installed second = install("demo");
        assertEquals(1, requests.get(), "摘要与内容都匹配的缓存应命中");
        assertEquals(0, second.downloadedFiles());
        assertArrayEquals(jar, Files.readAllBytes(jarPath));

        // 摘要错误：必须继续按 SHA1 拒绝，不能因为 size:0 被当成未知长度就跳过校验
        paths = new LauncherPaths(tempDir.resolve("game-bad-sha"));
        String wrongDigest = sha1("不是服务器实际返回的内容".getBytes(StandardCharsets.UTF_8));
        String badOriginal = writeVersion("demo", fixtureWithSha1(wrongDigest));
        Path badJarPath = paths.library(JAR_REL);
        IOException error = assertThrows(IOException.class, () -> install("demo"));
        assertTrue(error.getMessage().contains("SHA1 mismatch"),
                "摘要不符应报 SHA1 mismatch，实际消息: " + error.getMessage());
        assertEquals(4, requests.get(), "摘要不符按普通下载失败重试 3 次");
        assertFalse(Files.exists(badJarPath), "摘要不符的内容不能落盘");
        assertNoPart(badJarPath);
        assertEquals(badOriginal, Files.readString(paths.versionJson("demo")),
                "摘要校验失败不能改写版本 JSON");
        JsonObject failed = readArtifact("demo");
        assertEquals(0L, failed.get("size").getAsLong(), "失败时旧记录保持 size:0");
        assertEquals(wrongDigest, failed.get("sha1").getAsString(), "失败时原有 sha1 保持原样");
    }

    @Test
    void legacyZeroSizeWithEmptyContentDigestNeverAcceptsZeroByteJar() throws Exception {
        byte[] jar = fakeJar(1299);
        AtomicBoolean serveEmpty = new AtomicBoolean(false);
        AtomicInteger requests = new AtomicInteger();
        route("/dep-1.jar", ex -> {
            requests.incrementAndGet();
            if (serveEmpty.get()) {
                ex.sendResponseHeaders(200, -1);
            } else {
                writeBody(ex, 200, jar);
            }
        });
        // 旧记录同时写着 size:0 和空内容摘要：依赖 JAR 不能为空，空摘要不能放行 0 字节缓存或空响应
        String original = writeVersion("demo", fixtureWithSha1(EMPTY_SHA1));
        Path jarPath = paths.library(JAR_REL);
        Files.createDirectories(jarPath.getParent());
        Files.write(jarPath, new byte[0]);

        // 服务器返回非空内容：0 字节缓存不能因为摘要为空内容摘要而被当成已完成，必须重下并因摘要不符失败
        IOException digestError = assertThrows(IOException.class, () -> install("demo"));
        assertTrue(digestError.getMessage().contains("SHA1 mismatch"),
                "空内容摘要遇到非空缓存应重新请求并按摘要拒绝，实际消息: " + digestError.getMessage());
        assertEquals(3, requests.get(), "不能零请求命中 0 字节缓存，应实际发起请求并按 3 次重试");
        assertEquals(0, Files.size(jarPath), "失败的 0 字节旧文件可以保留，但不能写入非空内容");
        assertNoPart(jarPath);
        assertEquals(original, Files.readString(paths.versionJson("demo")),
                "失败不能改写版本 JSON");

        // 服务器返回空响应：即使元数据带空内容摘要，依赖 JAR 仍必须非空，空体不能算成功
        serveEmpty.set(true);
        IOException emptyError = assertThrows(IOException.class, () -> install("demo"));
        assertTrue(emptyError.getMessage().contains("空响应"),
                "空内容摘要不能放行空响应，实际消息: " + emptyError.getMessage());
        assertEquals(6, requests.get(), "空响应同样按 3 次重试");
        assertEquals(0, Files.size(jarPath));
        assertNoPart(jarPath);
        assertEquals(original, Files.readString(paths.versionJson("demo")),
                "空响应失败不能把 size:0 写回为 -1");
        assertEquals(0L, readArtifact("demo").get("size").getAsLong());
    }

    @Test
    void knownPositiveSizeKeepsExactSizeCheckAndIsNotNormalized() throws Exception {
        byte[] jar = fakeJar(1299);
        byte[] truncated = Arrays.copyOf(jar, 1298);
        AtomicBoolean serveTruncated = new AtomicBoolean(true);
        AtomicInteger requests = new AtomicInteger();
        route("/dep-1.jar", ex -> {
            requests.incrementAndGet();
            writeBody(ex, 200, serveTruncated.get() ? truncated : jar);
        });
        String raw = new String(fixtureBytes, StandardCharsets.UTF_8);
        String withKnownSize = raw.replace("\"size\":0,", "\"size\":1299,");
        assertTrue(withKnownSize.contains("\"size\":1299,"));
        String original = writeVersion("demo", withKnownSize.replace(LEGACY_URL, baseUrl + "/dep-1.jar"));
        Path jarPath = paths.library(JAR_REL);

        IOException error = assertThrows(IOException.class, () -> install("demo"));
        assertTrue(error.getMessage().contains("Size mismatch"),
                "已知正长度仍要按精确大小校验，实际消息: " + error.getMessage());
        assertEquals(3, requests.get(), "长度不符按普通下载失败重试 3 次");
        assertFalse(Files.exists(jarPath), "被截断的内容不能落盘");
        assertNoPart(jarPath);
        assertEquals(original, Files.readString(paths.versionJson("demo")),
                "长度校验失败不能改写版本 JSON");

        serveTruncated.set(false);
        Installer.Installed first = install("demo");
        assertEquals(4, requests.get(), "服务器返回完整长度后应只新增一次请求");
        assertEquals(1, first.downloadedFiles());
        assertArrayEquals(jar, Files.readAllBytes(jarPath));
        JsonObject artifact = readArtifact("demo");
        assertEquals(1299L, artifact.get("size").getAsLong(), "已知正长度不应被规范化为 -1");
        assertEquals(JAR_REL, artifact.get("path").getAsString());
        assertEquals(baseUrl + "/dep-1.jar", artifact.get("url").getAsString());
        assertFalse(artifact.has("sha1"));

        Installer.Installed second = install("demo");
        assertEquals(4, requests.get(), "长度与缓存一致时应命中，不再请求");
        assertEquals(0, second.downloadedFiles());
        assertArrayEquals(jar, Files.readAllBytes(jarPath));
    }

    @Test
    void missingSizeOriginalInputInstallsWritesMinusOneAndReusesCache() throws Exception {
        byte[] jar = fakeJar(1299);
        AtomicInteger requests = new AtomicInteger();
        route("/dep-1.jar", ex -> {
            requests.incrementAndGet();
            writeBody(ex, 200, jar);
        });
        String raw = new String(fixtureBytes, StandardCharsets.UTF_8);
        String missingSize = raw.replace("\"size\":0,", "");
        assertFalse(missingSize.contains("\"size\""), "对照输入应完全不含 size 字段");
        writeVersion("demo", missingSize.replace(LEGACY_URL, baseUrl + "/dep-1.jar"));
        Path jarPath = paths.library(JAR_REL);

        Installer.Installed first = install("demo");
        assertEquals(1, requests.get(), "缺失 size 的原始输入应正常下载一次");
        assertEquals(1, first.downloadedFiles());
        assertArrayEquals(jar, Files.readAllBytes(jarPath), "非空响应应完整落盘");
        JsonObject artifact = readArtifact("demo");
        assertEquals(-1L, artifact.get("size").getAsLong(), "缺失 size 写回未知长度 -1");
        assertEquals(JAR_REL, artifact.get("path").getAsString());
        assertEquals(baseUrl + "/dep-1.jar", artifact.get("url").getAsString());
        assertFalse(artifact.has("sha1"));
        assertNoPart(jarPath);

        Installer.Installed second = install("demo");
        assertEquals(1, requests.get(), "第二次应命中缓存不再请求");
        assertEquals(0, second.downloadedFiles());
        assertArrayEquals(jar, Files.readAllBytes(jarPath));
        assertEquals(-1L, readArtifact("demo").get("size").getAsLong());
    }
}
