package com.yjx.launcher.dep;

import com.yjx.launcher.LauncherPaths;
import com.yjx.launcher.env.FeatureSet;
import com.yjx.launcher.env.SystemEnvironment;
import com.yjx.launcher.model.Library;
import com.yjx.launcher.model.VersionJson;
import com.yjx.launcher.net.Downloader;
import com.yjx.launcher.net.Http;
import com.yjx.launcher.net.MojangSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 依赖大小元数据测试：JSON 缺少 size 表示长度未知；旧版本把缺失值写回成 0 的依赖记录
 * 在生成下载任务时按未知长度且必须非空处理，已知正长度保持不变。
 */
class LibraryResolverSizeTest {

    private static final String EMPTY_SHA1 = "da39a3ee5e6b4b0d3255bfef95601890afd80709";

    @TempDir
    Path tempDir;

    private static VersionJson parse(String json) {
        // 与安装器读取 version JSON 用的是同一种 Gson 配置
        return new MojangSource(new Http()).gson().fromJson(json, VersionJson.class);
    }

    private static Map<String, Downloader.Task> tasksByFileName(LibraryResolver.Resolved resolved) {
        Map<String, Downloader.Task> byName = new HashMap<>();
        for (Downloader.Task task : resolved.downloads()) {
            byName.put(task.target().getFileName().toString(), task);
        }
        return byName;
    }

    @Test
    void missingSizeParsesAsUnknownWhileExplicitZeroStaysZero() {
        String json = "{\"id\":\"size-meta\",\"libraries\":["
                + "{\"name\":\"g:missing:1\",\"downloads\":{\"artifact\":{"
                + "\"path\":\"g/missing/1/missing-1.jar\",\"url\":\"http://127.0.0.1:9/missing.jar\"}}},"
                + "{\"name\":\"g:zero:1\",\"downloads\":{\"artifact\":{"
                + "\"path\":\"g/zero/1/zero-1.jar\",\"url\":\"http://127.0.0.1:9/zero.jar\",\"size\":0}}},"
                + "{\"name\":\"g:known:1\",\"downloads\":{\"artifact\":{"
                + "\"path\":\"g/known/1/known-1.jar\",\"url\":\"http://127.0.0.1:9/known.jar\",\"size\":123}}}"
                + "]}";
        VersionJson version = parse(json);
        Library.Artifact missing = version.libraries.get(0).downloads.artifact;
        Library.Artifact zero = version.libraries.get(1).downloads.artifact;
        Library.Artifact known = version.libraries.get(2).downloads.artifact;

        assertEquals(-1L, missing.size, "JSON 缺少 size 必须是未知长度，不能当成 0");
        assertEquals(0L, zero.size, "JSON 显式写 size:0 必须保留为明确的零字节");
        assertEquals(123L, known.size);

        // fromMaven 新建的 Artifact 没有声明长度，也必须是未知
        assertEquals(-1L, new Library.Artifact().size);
    }

    @Test
    void mavenCoordinateLibraryGetsUnknownSizeTaskAndLegacyZeroBecomesRequiredNonEmpty() {
        VersionJson version = parse("{\"id\":\"maven-meta\",\"libraries\":["
                + "{\"name\":\"sample:dep:1\",\"url\":\"http://127.0.0.1:9/repo/\"},"
                + "{\"name\":\"sample:zero:1\",\"downloads\":{\"artifact\":{"
                + "\"path\":\"sample/zero/1/zero-1.jar\",\"url\":\"http://127.0.0.1:9/zero-1.jar\","
                + "\"size\":0,\"sha1\":\"da39a3ee5e6b4b0d3255bfef95601890afd80709\"}}},"
                + "{\"name\":\"sample:known:1\",\"downloads\":{\"artifact\":{"
                + "\"path\":\"sample/known/1/known-1.jar\",\"url\":\"http://127.0.0.1:9/known-1.jar\","
                + "\"size\":321}}}"
                + "]}");
        LauncherPaths paths = new LauncherPaths(tempDir.resolve("game"));
        LibraryResolver.Resolved resolved = LibraryResolver.resolve(
                version, paths, new SystemEnvironment("windows", "x86_64", "10.0", "amd64"),
                FeatureSet.defaults());

        assertEquals(3, resolved.downloads().size());
        Map<String, Downloader.Task> tasks = tasksByFileName(resolved);

        Downloader.Task maven = tasks.get("dep-1.jar");
        assertEquals(-1L, maven.size(), "Maven 坐标拼出来的依赖长度未知，应传 -1");
        assertTrue(maven.requireNonEmpty(), "依赖 JAR 必须非空");
        assertNull(maven.sha1());
        assertEquals("http://127.0.0.1:9/repo/sample/dep/1/dep-1.jar", maven.url());
        assertEquals(paths.library("sample/dep/1/dep-1.jar").normalize(), maven.target());

        Downloader.Task zero = tasks.get("zero-1.jar");
        assertEquals(-1L, zero.size(), "旧版本写回的 size:0 在依赖任务里按未知长度处理");
        assertTrue(zero.requireNonEmpty(), "旧记录里的依赖 JAR 仍必须非空");
        assertEquals(EMPTY_SHA1, zero.sha1().toLowerCase(), "原有摘要字段要保留，空内容摘要也不能放行空文件");
        Library.Artifact normalized = version.libraries.get(1).downloads.artifact;
        assertEquals(-1L, normalized.size, "规范化要原地写回元数据对象，安装成功后 JSON 才会写出 -1");
        assertEquals("sample/zero/1/zero-1.jar", normalized.path);
        assertEquals("http://127.0.0.1:9/zero-1.jar", normalized.url);

        Downloader.Task known = tasks.get("known-1.jar");
        assertEquals(321L, known.size());
        assertTrue(known.requireNonEmpty());
        assertTrue(resolved.classpath().contains(paths.library("sample/dep/1/dep-1.jar").normalize()));
    }

    @Test
    void legacyZeroSizeNativeClassifierArtifactsAlsoBecomeRequiredNonEmptyUnknownLength() {
        String classifierSha1 = "1111111111111111111111111111111111111111";
        VersionJson version = parse("{\"id\":\"native-meta\",\"libraries\":["
                + "{\"name\":\"sample:native:1\",\"natives\":{\"windows\":\"natives-windows\"},"
                + "\"downloads\":{"
                + "\"artifact\":{\"path\":\"sample/native/1/native-1.jar\","
                + "\"url\":\"http://127.0.0.1:9/native-1.jar\",\"size\":0},"
                + "\"classifiers\":{\"natives-windows\":{\"path\":\"sample/native/1/native-1-natives-windows.jar\","
                + "\"url\":\"http://127.0.0.1:9/native-1-natives-windows.jar\",\"size\":0,"
                + "\"sha1\":\"" + classifierSha1 + "\"}}}}]}");
        LauncherPaths paths = new LauncherPaths(tempDir.resolve("game-native"));
        LibraryResolver.Resolved resolved = LibraryResolver.resolve(
                version, paths, new SystemEnvironment("windows", "x86_64", "10.0", "amd64"),
                FeatureSet.defaults());

        assertEquals(2, resolved.downloads().size());
        assertEquals(1, resolved.natives().size());
        Map<String, Downloader.Task> tasks = tasksByFileName(resolved);

        Downloader.Task main = tasks.get("native-1.jar");
        assertEquals(-1L, main.size(), "旧版本把主 artifact 的缺失长度写成 0，也要按未知长度处理");
        assertTrue(main.requireNonEmpty(), "主 artifact 是依赖 JAR，必须非空");
        assertEquals(paths.library("sample/native/1/native-1.jar").normalize(), main.target());

        Downloader.Task nativeJar = tasks.get("native-1-natives-windows.jar");
        assertEquals(-1L, nativeJar.size(), "旧 classifiers 里的 size:0 同样按未知长度处理");
        assertTrue(nativeJar.requireNonEmpty(), "natives 分类器 JAR 也必须非空");
        assertEquals(classifierSha1, nativeJar.sha1(), "已有摘要要保留校验");
        assertTrue(resolved.natives().get(0).task().requireNonEmpty());
        assertEquals(-1L, resolved.natives().get(0).task().size());

        Library.LibraryDownloads downloads = version.libraries.get(0).downloads;
        assertEquals(-1L, downloads.artifact.size, "主 artifact 元数据原地规范化");
        assertEquals(-1L, downloads.classifiers.get("natives-windows").size, "classifiers 元数据原地规范化");
        assertEquals("sample/native/1/native-1-natives-windows.jar",
                downloads.classifiers.get("natives-windows").path);
        assertEquals(classifierSha1, downloads.classifiers.get("natives-windows").sha1);
    }
}
