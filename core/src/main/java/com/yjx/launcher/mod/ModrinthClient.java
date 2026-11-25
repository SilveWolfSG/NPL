package com.yjx.launcher.mod;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.yjx.launcher.loader.LoaderType;
import com.yjx.launcher.net.Downloader;
import com.yjx.launcher.net.Http;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Modrinth 模组仓库客户端（公开 API，无需 key）。
 *
 * <p>搜索时用 facets 把「MC 版本 + 加载器」一起约束住，这样用户选了 1.20.1 + Fabric
 * 就不会搜出 1.19 或 Forge 的模组——这就是所谓「版本自动对齐」。</p>
 */
public final class ModrinthClient {

    private static final String API = "https://api.modrinth.com/v2";

    /** 搜索结果条目。 */
    public record ModHit(String projectId,
                         String slug,
                         String title,
                         String description,
                         String iconUrl,
                         long downloads,
                         String author,
                         List<String> categories,
                         List<String> versions) {
    }

    /** 搜索分页结果。 */
    public record SearchResult(List<ModHit> hits, int totalHits) {
    }

    /** 某个版本里的一个可下载文件。 */
    public record ModFile(String url, String filename, long size, String sha1) {
    }

    /** 模组的一个发布版本。 */
    public record ModVersion(String id,
                             String projectId,
                             String name,
                             String versionNumber,
                             List<String> gameVersions,
                             List<String> loaders,
                             List<ModFile> files,
                             String datePublished) {
        /** 主文件（Modrinth 通常只有一个，标 primary）。 */
        public ModFile primaryFile() {
            return files.isEmpty() ? null : files.get(0);
        }
    }

    private final Http http;

    public ModrinthClient(Http http) {
        this.http = http;
    }

    /**
     * 搜索模组。
     *
     * @param mcVersion MC 版本（如 1.20.1），null 表示不限
     * @param loader    加载器，null 表示不限（原版没有模组，所以一般都会传）
     * @param offset    分页偏移
     * @param limit     每页数量（Modrinth 上限 100）
     */
    public SearchResult search(String query, String mcVersion, LoaderType loader, int offset, int limit)
            throws IOException {
        List<String> facets = new ArrayList<>();
        facets.add("[\"project_type:mod\"]");
        if (mcVersion != null && !mcVersion.isBlank()) {
            facets.add("[\"versions:" + mcVersion + "\"]");
        }
        if (loader != null) {
            facets.add("[\"categories:" + loader.idPrefix() + "\"]");
        }
        String facetJson = "[" + String.join(",", facets) + "]";

        StringBuilder url = new StringBuilder(API)
                .append("/search?query=").append(enc(query == null ? "" : query))
                .append("&limit=").append(Math.max(1, Math.min(100, limit)))
                .append("&offset=").append(Math.max(0, offset))
                .append("&facets=").append(enc(facetJson));

        JsonObject json = parse(http.getString(url.toString()));
        List<ModHit> hits = new ArrayList<>();
        JsonArray arr = json.has("hits") ? json.getAsJsonArray("hits") : new JsonArray();
        for (JsonElement el : arr) {
            JsonObject o = el.getAsJsonObject();
            hits.add(new ModHit(
                    str(o, "project_id"),
                    str(o, "slug"),
                    str(o, "title"),
                    str(o, "description"),
                    str(o, "icon_url"),
                    o.has("downloads") ? o.get("downloads").getAsLong() : 0L,
                    str(o, "author"),
                    strList(o, "categories"),
                    strList(o, "versions")
            ));
        }
        int total = json.has("total_hits") ? json.get("total_hits").getAsInt() : hits.size();
        return new SearchResult(hits, total);
    }

    /** 查某个模组在指定 MC 版本 + 加载器下的可用版本，按发布时间倒序。 */
    public List<ModVersion> versions(String projectId, String mcVersion, LoaderType loader) throws IOException {
        StringBuilder url = new StringBuilder(API)
                .append("/project/").append(enc(projectId)).append("/version");
        List<String> params = new ArrayList<>();
        if (mcVersion != null && !mcVersion.isBlank()) {
            params.add("game_versions=" + enc("[\"" + mcVersion + "\"]"));
        }
        if (loader != null) {
            params.add("loaders=" + enc("[\"" + loader.idPrefix() + "\"]"));
        }
        if (!params.isEmpty()) {
            url.append('?').append(String.join("&", params));
        }

        JsonArray arr = JsonParser.parseString(http.getString(url.toString())).getAsJsonArray();
        List<ModVersion> out = new ArrayList<>();
        for (JsonElement el : arr) {
            JsonObject o = el.getAsJsonObject();
            List<ModFile> files = new ArrayList<>();
            if (o.has("files")) {
                for (JsonElement f : o.getAsJsonArray("files")) {
                    JsonObject fo = f.getAsJsonObject();
                    String sha1 = null;
                    if (fo.has("hashes") && fo.getAsJsonObject("hashes").has("sha1")) {
                        sha1 = fo.getAsJsonObject("hashes").get("sha1").getAsString();
                    }
                    files.add(new ModFile(
                            str(fo, "url"),
                            str(fo, "filename"),
                            fo.has("size") ? fo.get("size").getAsLong() : -1,
                            sha1
                    ));
                }
            }
            out.add(new ModVersion(
                    str(o, "id"),
                    str(o, "project_id"),
                    str(o, "name"),
                    str(o, "version_number"),
                    strList(o, "game_versions"),
                    strList(o, "loaders"),
                    files,
                    str(o, "date_published")
            ));
        }
        return out;
    }

    /** 下载模组文件到目标目录（通常是版本隔离下的 mods/），返回落地路径。 */
    public Path download(ModFile file, Path targetDir, Downloader.ProgressListener listener)
            throws Exception {
        if (file == null || file.url() == null) {
            throw new IOException("该版本没有可下载的文件");
        }
        Path target = targetDir.resolve(file.filename());
        try (Downloader dl = new Downloader(http, 2)) {
            dl.downloadAll(List.of(new Downloader.Task(
                    file.filename(), file.url(), target, file.sha1(), file.size())), listener);
        }
        return target;
    }

    // ===== 工具 =====

    private static JsonObject parse(String body) throws IOException {
        try {
            return JsonParser.parseString(body).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("Modrinth 返回了无法解析的内容", e);
        }
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String str(JsonObject o, String key) {
        return o != null && o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : null;
    }

    private static List<String> strList(JsonObject o, String key) {
        List<String> out = new ArrayList<>();
        if (o != null && o.has(key) && o.get(key).isJsonArray()) {
            for (JsonElement e : o.getAsJsonArray(key)) {
                if (!e.isJsonNull()) {
                    out.add(e.getAsString());
                }
            }
        }
        return out;
    }
}
