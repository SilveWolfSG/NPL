package com.yjx.launcher.remote;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.yjx.launcher.net.Http;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 远程投送配置：公告 + 新版本提示（KAMUCL 式，不做自动更新）。
 *
 * <p>启动器从公开地址拉一份 JSON（失败静默、不影响离线使用），缓存到本地，
 * 下次离线也能显示上次的公告。JSON 形如：</p>
 *
 * <pre>{@code
 * {
 *   "announcements": [
 *     { "id": "a1", "title": "测试版发布", "content": "有问题请反馈", "level": "info",
 *       "until": "2026-12-31", "link": "" }
 *   ],
 *   "update": {
 *     "latest": "0.1.0", "min": "0.1.0", "downloadUrl": "https://github.com/SilveWolfSG/NPL",
 *     "notes": "", "force": false
 *   }
 * }
 * }</pre>
 */
public final class RemoteConfig {

    /** 一条公告。{@code until} 是可选过期日期（yyyy-MM-dd），过期后不显示。 */
    public record Announcement(String id, String title, String content, String level,
                               String until, String link) {

        public boolean expired() {
            if (until == null || until.isBlank()) {
                return false;
            }
            try {
                return LocalDate.now().isAfter(LocalDate.parse(until.strip()));
            } catch (RuntimeException e) {
                // 日期格式不对就当没有过期
                return false;
            }
        }
    }

    /** 新版本信息：只在「发现比当前版本新」时提示，不自动下载。 */
    public record UpdateInfo(String latest, String min, String downloadUrl, String notes, boolean force) {
    }

    public record Config(List<Announcement> announcements, UpdateInfo update) {
    }

    private static final String CACHE_FILE = "remote-config.json";

    private RemoteConfig() {
    }

    /** 从远程地址拉配置；网络/解析失败返回 null。 */
    public static Config fetch(Http http, String url) {
        if (http == null || url == null || url.isBlank()) {
            return null;
        }
        try {
            String json = http.getString(url);
            if (json == null || json.isBlank()) {
                return null;
            }
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            List<Announcement> announcements = new ArrayList<>();
            if (root.has("announcements") && root.get("announcements").isJsonArray()) {
                for (var element : root.getAsJsonArray("announcements")) {
                    if (!element.isJsonObject()) {
                        continue;
                    }
                    JsonObject item = element.getAsJsonObject();
                    announcements.add(new Announcement(str(item, "id"), str(item, "title"),
                            str(item, "content"), str(item, "level"), str(item, "until"),
                            str(item, "link")));
                }
            }
            UpdateInfo update = null;
            if (root.has("update") && root.get("update").isJsonObject()) {
                JsonObject item = root.getAsJsonObject("update");
                update = new UpdateInfo(str(item, "latest"), str(item, "min"),
                        str(item, "downloadUrl"), str(item, "notes"),
                        item.has("force") && item.get("force").isJsonPrimitive()
                                && item.get("force").getAsBoolean());
            }
            return new Config(announcements, update);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 读本地缓存（离线用）；没有/损坏返回 null。 */
    public static Config loadCache(Path configDir) {
        if (configDir == null) {
            return null;
        }
        Path file = configDir.resolve(CACHE_FILE);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            return new com.google.gson.Gson().fromJson(json, Config.class);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 写本地缓存（原子写，失败忽略）。 */
    public static void saveCache(Path configDir, Config config) {
        if (configDir == null || config == null) {
            return;
        }
        try {
            String json = new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(config);
            com.yjx.launcher.util.AtomicFile.writeString(configDir.resolve(CACHE_FILE), json);
        } catch (Throwable ignored) {
            // 缓存写不进去不影响本次会话
        }
    }

    /** 当前版本是否需要提示更新（latest 比 current 新）。 */
    public static boolean needsUpdate(String current, UpdateInfo update) {
        return update != null && update.latest() != null
                && compareVersions(current, update.latest()) < 0;
    }

    /** 版本号比较：按点分段逐段比数字，缺段补 0（0.9 < 0.10）。 */
    public static int compareVersions(String a, String b) {
        String[] pa = (a == null ? "0" : a).split("\\.");
        String[] pb = (b == null ? "0" : b).split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length ? numberPart(pa[i]) : 0;
            int vb = i < pb.length ? numberPart(pb[i]) : 0;
            if (va != vb) {
                return Integer.compare(va, vb);
            }
        }
        return 0;
    }

    private static int numberPart(String text) {
        try {
            return Integer.parseInt(text.replaceAll("[^0-9].*$", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String str(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) {
            return null;
        }
        if (!object.get(key).isJsonPrimitive()) {
            // 单个字段类型不对（例如误写成对象/数组）只忽略该字段，不让整份公告解析失败
            return null;
        }
        String value = object.get(key).getAsString();
        return value == null || value.isBlank() ? null : value.strip();
    }
}
