package com.yjx.launcher.model;

import com.yjx.launcher.net.Http;
import com.yjx.launcher.net.MojangSource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 版本元数据与资源索引里的 size 字段约定测试：
 * JSON 缺少 size 时是未知长度（-1），显式 size:0 才是明确的零字节。
 */
class ModelSizeDefaultsTest {

    private static <T> T parse(String json, Class<T> type) {
        // 与安装器读取版本 JSON、资源索引用的是同一种 Gson 配置
        return new MojangSource(new Http()).gson().fromJson(json, type);
    }

    @Test
    void assetIndexAndLoggingFileSizeFollowMissingUnknownExplicitZeroRules() {
        VersionJson missing = parse("{\"id\":\"v-missing\","
                + "\"assetIndex\":{\"id\":\"a1\",\"url\":\"http://127.0.0.1:9/a1.json\"},"
                + "\"logging\":{\"client\":{\"file\":{\"id\":\"log1\","
                + "\"url\":\"http://127.0.0.1:9/log1.xml\"}}}}", VersionJson.class);
        assertNotNull(missing.assetIndex);
        assertNotNull(missing.logging.client.file);
        assertEquals(-1L, missing.assetIndex.size, "assetIndex 缺少 size 应为未知长度");
        assertEquals(-1L, missing.logging.client.file.size, "logging file 缺少 size 应为未知长度");

        VersionJson explicitZero = parse("{\"id\":\"v-zero\","
                + "\"assetIndex\":{\"id\":\"a2\",\"url\":\"http://127.0.0.1:9/a2.json\",\"size\":0},"
                + "\"logging\":{\"client\":{\"file\":{\"id\":\"log2\","
                + "\"url\":\"http://127.0.0.1:9/log2.xml\",\"size\":0}}}}", VersionJson.class);
        assertEquals(0L, explicitZero.assetIndex.size, "assetIndex 显式 size:0 必须保留为 0");
        assertEquals(0L, explicitZero.logging.client.file.size, "logging file 显式 size:0 必须保留为 0");

        VersionJson known = parse("{\"id\":\"v-known\","
                + "\"assetIndex\":{\"id\":\"a3\",\"url\":\"http://127.0.0.1:9/a3.json\",\"size\":123},"
                + "\"logging\":{\"client\":{\"file\":{\"id\":\"log3\","
                + "\"url\":\"http://127.0.0.1:9/log3.xml\",\"size\":456}}}}", VersionJson.class);
        assertEquals(123L, known.assetIndex.size);
        assertEquals(456L, known.logging.client.file.size);

        assertEquals(-1L, new VersionJson.AssetIndexInfo().size);
        assertEquals(-1L, new VersionJson.Logging.LoggingFile().size);
    }

    @Test
    void assetObjectSizeFollowsMissingUnknownExplicitZeroRules() {
        AssetIndex index = parse("{\"objects\":{"
                + "\"minecraft/missing.bin\":{\"hash\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"},"
                + "\"minecraft/zero.bin\":{\"hash\":\"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb\",\"size\":0},"
                + "\"minecraft/known.bin\":{\"hash\":\"cccccccccccccccccccccccccccccccccccccccc\",\"size\":123}}}",
                AssetIndex.class);
        assertNotNull(index.objects);
        assertEquals(-1L, index.objects.get("minecraft/missing.bin").size, "资源对象缺少 size 应为未知长度");
        assertEquals(0L, index.objects.get("minecraft/zero.bin").size, "资源对象显式 size:0 必须保留为 0");
        assertEquals(123L, index.objects.get("minecraft/known.bin").size);

        assertEquals(-1L, new AssetIndex.AssetObject().size);
    }
}
