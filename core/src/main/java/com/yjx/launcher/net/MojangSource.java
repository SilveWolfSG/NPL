package com.yjx.launcher.net;

import com.google.gson.Gson;
import com.yjx.launcher.model.AssetIndex;
import com.yjx.launcher.model.VersionJson;
import com.yjx.launcher.model.VersionManifest;

import java.io.IOException;

/**
 * 官方元数据源（piston-meta / piston-data / launchermeta）。
 *
 * <p>所有 JSON 请求都经 {@link DownloadSource#rewriteForMojang(String)} 重写：
 * 自动 / 自定义模式下先走镜像（BMCLAPI 或用户填的镜像根），失败由
 * {@link Http#getStringFirst(String...)} 按顺序回退到官方地址。OFFICIAL 模式下
 * 候选里只剩官方 URL，行为与改造前完全一致。</p>
 */
public final class MojangSource {

    /** 官方版本清单地址（同时用于错误提示，所以保留官方形态）。 */
    public static final String MANIFEST_URL =
            "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
    public static final String LIBRARY_BASE = "https://libraries.minecraft.net/";
    public static final String ASSETS_BASE = "https://resources.download.minecraft.net/";

    private final Http http;
    private final Gson gson = new Gson();

    public MojangSource(Http http) {
        this.http = http;
    }

    public VersionManifest fetchManifest() throws java.io.IOException {
        return gson.fromJson(fetchJsonText(MANIFEST_URL), VersionManifest.class);
    }

    public VersionJson fetchVersion(String versionUrl) throws java.io.IOException {
        return gson.fromJson(fetchJsonText(versionUrl), VersionJson.class);
    }

    public VersionJson fetchVersion(VersionManifest.Entry entry) throws java.io.IOException {
        return fetchVersion(entry.url);
    }

    public AssetIndex fetchAssetIndex(String indexUrl) throws java.io.IOException {
        return gson.fromJson(fetchJsonText(indexUrl), AssetIndex.class);
    }

    /** 元数据 URL 按下载源重写（镜像优先），失败自动回退官方。 */
    private String fetchJsonText(String officialUrl) throws IOException {
        return http.getStringFirst(
                DownloadSource.rewriteForMojang(officialUrl),
                DownloadSource.fallbackForMojang(officialUrl));
    }

    public Gson gson() {
        return gson;
    }
}
