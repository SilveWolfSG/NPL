package com.yjx.launcher.loader;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.yjx.launcher.net.Http;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * OptiFine 版本源（BMCLAPI 镜像）：查某个 MC 版本可用的 OptiFine 列表。
 *
 * <p>接口：{@code https://bmclapi2.bangbang93.com/optifine/<mcversion>/} 返回数组，
 * 每条含 {@code type}（HD_U 等）、{@code patch}（J1 / pre10 等）、{@code filename}；
 * 下载地址：{@code /optifine/<mcversion>/<type>/<patch>}。</p>
 *
 * <p>注意：新版 OptiFine（1.13+）的下载物是<b>官方安装器</b>（GUI 程序，会 patch 原版 jar），
 * 启动器负责下载并拉起它，安装动作由用户在安装器里完成（与 PCL 新版行为一致）。</p>
 */
public final class OptiFineSource {

    public static final String BASE = "https://bmclapi2.bangbang93.com";

    /** 一个 OptiFine 版本。 */
    public record Entry(String mcVersion, String type, String patch, String filename, boolean preview) {

        /** 展示用的版本字符串：{@code HD_U_J1} 之类。 */
        public String displayVersion() {
            return type + "_" + patch;
        }
    }

    private OptiFineSource() {
    }

    /** 查某个 MC 版本的 OptiFine 列表（新→旧；接口失败抛 IOException）。 */
    public static List<Entry> list(Http http, String mcVersion) throws IOException {
        String json = http.getString(BASE + "/optifine/" + mcVersion + "/");
        JsonArray array = JsonParser.parseString(json).getAsJsonArray();
        List<Entry> out = new ArrayList<>();
        for (JsonElement element : array) {
            if (!element.isJsonObject()) {
                continue;
            }
            var obj = element.getAsJsonObject();
            String type = str(obj, "type");
            String patch = str(obj, "patch");
            String filename = str(obj, "filename");
            String mc = str(obj, "mcversion");
            if (type == null || patch == null || mc == null) {
                continue;
            }
            boolean preview = patch.toLowerCase(Locale.ROOT).startsWith("pre")
                    || (filename != null && filename.contains("preview"));
            out.add(new Entry(mc, type, patch, filename, preview));
        }
        return out;
    }

    /** 安装器下载地址。 */
    public static String downloadUrl(Entry entry) {
        return BASE + "/optifine/" + entry.mcVersion() + "/" + entry.type() + "/" + entry.patch();
    }

    private static String str(com.google.gson.JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        String value = obj.get(key).getAsString();
        return value == null || value.isBlank() ? null : value.strip();
    }
}
