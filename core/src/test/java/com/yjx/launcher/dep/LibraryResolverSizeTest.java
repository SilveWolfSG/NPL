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
 * 依赖大小元数据测试：JSON 缺少 size 表示长度未知，显式 size:0 才是明确的零字节。
 */
class LibraryResolverSizeTest {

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
    void mavenCoordinateLibraryGetsUnknownSizeTaskAndExplicitZeroKeepsZero() {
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
        assertNull(maven.sha1());
        assertEquals("http://127.0.0.1:9/repo/sample/dep/1/dep-1.jar", maven.url());
        assertEquals(paths.library("sample/dep/1/dep-1.jar").normalize(), maven.target());

        Downloader.Task zero = tasks.get("zero-1.jar");
        assertEquals(0L, zero.size(), "显式零字节的依赖任务必须保留 size == 0");
        assertEquals("da39a3ee5e6b4b0d3255bfef95601890afd80709", zero.sha1().toLowerCase());

        Downloader.Task known = tasks.get("known-1.jar");
        assertEquals(321L, known.size());
        assertTrue(resolved.classpath().contains(paths.library("sample/dep/1/dep-1.jar").normalize()));
    }
}
