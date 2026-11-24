package com.yjx.launcher.net;

import com.google.gson.Gson;
import com.yjx.launcher.model.AssetIndex;
import com.yjx.launcher.model.VersionJson;
import com.yjx.launcher.model.VersionManifest;

/** 官方元数据源（piston-meta / piston-data）。 */
public final class MojangSource {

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
        return gson.fromJson(http.getString(MANIFEST_URL), VersionManifest.class);
    }

    public VersionJson fetchVersion(String versionUrl) throws java.io.IOException {
        return gson.fromJson(http.getString(versionUrl), VersionJson.class);
    }

    public VersionJson fetchVersion(VersionManifest.Entry entry) throws java.io.IOException {
        return fetchVersion(entry.url);
    }

    public AssetIndex fetchAssetIndex(String indexUrl) throws java.io.IOException {
        return gson.fromJson(http.getString(indexUrl), AssetIndex.class);
    }

    public Gson gson() {
        return gson;
    }
}
