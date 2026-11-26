package com.yjx.launcher.mod;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.yjx.launcher.loader.LoaderType;
import com.yjx.launcher.net.Downloader;
import com.yjx.launcher.net.DownloadSource;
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
                             String datePublished,
                             List<ResourceSearcher.ResourceDependency> dependencies) {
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
        return search(query, mcVersion,
                loader == null ? java.util.Set.of() : java.util.Set.of(loader),
                ResourceType.MOD.modrinthProjectType(), null, offset, limit);
    }

    /**
     * 支持多加载器 + 分类 + 资源大类的搜索。
     *
     * <p>facets 的分组语义：同一组内是 <b>OR</b>，组与组之间是 <b>AND</b>。
     * 所以加载器要放在同一组里用 OR 连接，而「资源大类（project_type）」和
     * 「分类」必须各自单独成组，否则会变成 AND 过滤不到东西。例如：</p>
     * <pre>
     * [["project_type:mod"],["versions:1.20.1"],
     *  ["categories:fabric","categories:forge"],["categories:optimization"]]
     * </pre>
     *
     * @param projectType  Modrinth 的 project_type（mod / modpack / resourcepack / shader / datapack）
     * @param categorySlug 分类 slug，null 表示不限
     */
    public SearchResult search(String query,
                               String mcVersion,
                               java.util.Set<LoaderType> loaders,
                               String projectType,
                               String categorySlug,
                               int offset,
                               int limit) throws IOException {
        JsonObject json = parse(http.getString(
                searchUrl(query, mcVersion, loaders, projectType, categorySlug, offset, limit)));
        List<ModHit> hits = new ArrayList<>();
        JsonArray arr = hitsOf(json);
        for (JsonElement el : arr) {
            JsonObject o = el.getAsJsonObject();
            hits.add(new ModHit(
                    str(o, "project_id"),
                    str(o, "slug"),
                    str(o, "title"),
                    str(o, "description"),
                    str(o, "icon_url"),
                    o.has("downloads") ? o.get("downloads").getAsLong() : 0L,
                    authorOf(o),
                    strList(o, "categories"),
                    strList(o, "versions")
            ));
        }
        int total = json.has("total_hits") ? json.get("total_hits").getAsInt() : hits.size();
        return new SearchResult(hits, total);
    }

    /** 归一化后的搜索页（ResourceSearcher 双源合并用，比 {@link ModHit} 多带更新时间）。 */
    public record ProjectSearch(List<ResourceProject> items, int totalHits) {
    }

    /**
     * 与 {@link #search} 同一个请求，但结果直接抹平成 {@link ResourceProject}。
     *
     * <p>之所以不直接改 {@link ModHit}：UI 侧已经在用它，加字段会让 record 的
     * 构造签名变化，容易把别人正在改的界面代码弄崩。</p>
     */
    public ProjectSearch searchProjects(String query,
                                        String mcVersion,
                                        java.util.Set<LoaderType> loaders,
                                        String projectType,
                                        String categorySlug,
                                        int offset,
                                        int limit) throws IOException {
        JsonObject json = parse(http.getString(
                searchUrl(query, mcVersion, loaders, projectType, categorySlug, offset, limit)));
        List<ResourceProject> items = new ArrayList<>();
        for (JsonElement el : hitsOf(json)) {
            items.add(toProject(el.getAsJsonObject()));
        }
        int total = json.has("total_hits") ? json.get("total_hits").getAsInt() : items.size();
        return new ProjectSearch(items, total);
    }

    /**
     * 拼搜索 URL。facets 的分组语义：同一组内是 <b>OR</b>，组与组之间是 <b>AND</b>。
     * 所以加载器要放在同一组里用 OR 连接，而「资源大类（project_type）」和
     * 「分类」必须各自单独成组，否则会变成 AND 过滤不到东西。例如：
     * <pre>
     * [["project_type:mod"],["versions:1.20.1"],
     *  ["categories:fabric","categories:forge"],["categories:optimization"]]
     * </pre>
     */
    private static String searchUrl(String query,
                                    String mcVersion,
                                    java.util.Set<LoaderType> loaders,
                                    String projectType,
                                    String categorySlug,
                                    int offset,
                                    int limit) {
        String type = projectType == null || projectType.isBlank()
                ? ResourceType.MOD.modrinthProjectType()
                : projectType;

        List<String> facets = new ArrayList<>();
        facets.add("[\"project_type:" + type + "\"]");
        if (mcVersion != null && !mcVersion.isBlank()) {
            facets.add("[\"versions:" + mcVersion.trim() + "\"]");
        }
        // 加载器：同组内 OR
        if (loaders != null && !loaders.isEmpty()) {
            List<String> or = new ArrayList<>();
            for (LoaderType l : loaders) {
                or.add("\"categories:" + l.idPrefix() + "\"");
            }
            facets.add("[" + String.join(",", or) + "]");
        }
        // 分类：单独成组，与加载器之间是 AND
        if (categorySlug != null && !categorySlug.isBlank()) {
            facets.add("[\"categories:" + categorySlug.trim() + "\"]");
        }
        String facetJson = "[" + String.join(",", facets) + "]";

        return API + "/search?query=" + enc(query == null ? "" : query)
                + "&limit=" + Math.max(1, Math.min(100, limit))
                + "&offset=" + Math.max(0, offset)
                + "&index=relevance"
                + "&facets=" + enc(facetJson);
    }

    private static JsonArray hitsOf(JsonObject json) {
        return json.has("hits") && json.get("hits").isJsonArray()
                ? json.getAsJsonArray("hits") : new JsonArray();
    }

    /**
     * 搜索结果里的加载器：{@code categories} 里混着加载器和业务分类，
     * {@code loaders} 字段不一定有，所以两处合起来认一遍。
     */
    private static List<String> loadersOf(JsonObject o) {
        List<String> merged = new ArrayList<>(strList(o, "loaders"));
        merged.addAll(strList(o, "categories"));
        List<String> out = new ArrayList<>();
        for (String s : merged) {
            String name = switch (s.toLowerCase()) {
                case "fabric" -> "Fabric";
                case "forge" -> "Forge";
                case "neoforge" -> "NeoForge";
                case "quilt" -> "Quilt";
                case "liteloader" -> "LiteLoader";
                default -> null;
            };
            if (name != null && !out.contains(name)) {
                out.add(name);
            }
        }
        return out;
    }

    private static String firstNonNull(String a, String b) {
        return a != null ? a : b;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static String dateOnly(String iso) {
        if (iso == null) {
            return null;
        }
        return iso.length() >= 10 ? iso.substring(0, 10) : iso;
    }

    /**
     * 取作者名。搜索接口不再直接给 {@code author} 字段（早期版本给），
     * 现在只给 {@code author} 或 {@code organization}，两边都兜一下。
     */
    private static String authorOf(JsonObject o) {
        String a = str(o, "author");
        if (a != null && !a.isBlank()) {
            return a;
        }
        return str(o, "organization");
    }

    /** 查某个模组在指定 MC 版本 + 加载器下的可用版本，按发布时间倒序。 */
    public List<ModVersion> versions(String projectId, String mcVersion, LoaderType loader) throws IOException {
        return versions(projectId, mcVersion,
                loader == null ? java.util.Set.of() : java.util.Set.of(loader));
    }

    /** 多加载器版本的版本查询（请求参数里 loaders 是 JSON 数组，多值即 OR）。 */
    public List<ModVersion> versions(String projectId, String mcVersion, java.util.Set<LoaderType> loaders)
            throws IOException {
        StringBuilder url = new StringBuilder(API)
                .append("/project/").append(enc(projectId)).append("/version");
        List<String> params = new ArrayList<>();
        if (mcVersion != null && !mcVersion.isBlank()) {
            params.add("game_versions=" + enc("[\"" + mcVersion.trim() + "\"]"));
        }
        if (loaders != null && !loaders.isEmpty()) {
            List<String> or = new ArrayList<>();
            for (LoaderType l : loaders) {
                or.add("\"" + l.idPrefix() + "\"");
            }
            params.add("loaders=" + enc("[" + String.join(",", or) + "]"));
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
            List<ResourceSearcher.ResourceDependency> dependencies = new ArrayList<>();
            if (o.has("dependencies") && o.get("dependencies").isJsonArray()) {
                for (JsonElement d : o.getAsJsonArray("dependencies")) {
                    if (!d.isJsonObject()) {
                        continue;
                    }
                    JsonObject dObj = d.getAsJsonObject();
                    String depType = str(dObj, "dependency_type");
                    dependencies.add(new ResourceSearcher.ResourceDependency(
                            str(dObj, "project_id"),
                            str(dObj, "version_id"),
                            depType == null || depType.isBlank() ? "required" : depType,
                            null,
                            "modrinth"));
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
                    str(o, "date_published"),
                    dependencies
            ));
        }
        return out;
    }

    /**
     * 按 project id / slug 查单个项目（依赖跳转用）。
     * 详情接口的字段和搜索结果不同：项目 id 在 {@code id} 字段里，且没有 author（只有 team）。
     */
    public ResourceProject project(String idOrSlug) throws IOException {
        if (idOrSlug == null || idOrSlug.isBlank()) {
            throw new IOException("项目 id 不能为空");
        }
        JsonObject o = parse(http.getString(API + "/project/" + enc(idOrSlug)));
        return toProject(o);
    }

    /** 搜索结果 / 项目详情通用：归一化成 ResourceProject。 */
    private static ResourceProject toProject(JsonObject o) {
        String projectId = firstNonNull(str(o, "id"), str(o, "project_id"));
        String slug = str(o, "slug");
        return new ResourceProject(
                "mr:" + (projectId == null ? slug : projectId),
                "modrinth",
                str(o, "title"),
                str(o, "description"),
                blankToNull(str(o, "icon_url")),
                o.has("downloads") ? o.get("downloads").getAsLong() : 0L,
                dateOnly(firstNonNull(str(o, "date_modified"), str(o, "updated"))),
                loadersOf(o),
                strList(o, "categories"),
                authorOf(o),
                slug);
    }

    /** 下载模组文件到目标目录（通常是版本隔离下的 mods/），返回落地路径。 */
    public Path download(ModFile file, Path targetDir, Downloader.ProgressListener listener)
            throws Exception {
        if (file == null || file.url() == null) {
            throw new IOException("该版本没有可下载的文件");
        }
        Path target = targetDir.resolve(file.filename());
        // Mod 下载源：自动 / 自定义模式把 cdn.modrinth.com 换到镜像，镜像失败由 Downloader
        // 回退 file.url()（官方 CDN）；OFFICIAL 模式下两个 URL 相同，等于直连。sha1 不变。
        String official = file.url();
        try (Downloader dl = new Downloader(http, 2)) {
            dl.downloadAll(List.of(new Downloader.Task(
                    file.filename(),
                    DownloadSource.rewriteForMod(official),
                    target, file.sha1(), file.size(),
                    DownloadSource.fallbackForMod(official))), listener);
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
