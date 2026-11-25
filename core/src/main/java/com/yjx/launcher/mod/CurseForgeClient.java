package com.yjx.launcher.mod;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.yjx.launcher.loader.LoaderType;
import com.yjx.launcher.net.Http;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * CurseForge 客户端，走第三方镜像 {@code https://mod.mcimirror.top/curseforge}，
 * 不需要 API key。
 *
 * <p>坑位记录：</p>
 * <ul>
 *   <li>搜索必须带 {@code sortField=2&sortOrder=desc}（PCL 同款）。不带的话镜像走
 *       「相关度」，返回的基本是最近上传的无关内容——实测搜 sodium 连 Sodium 本身都不在前 50。</li>
 *   <li>{@code modLoaderType} 只能传一个，多加载器筛选要客户端侧再过滤。</li>
 *   <li>{@code index} 从 0 开始；{@code classId} 按资源大类区分。</li>
 *   <li>下载地址用 {@code downloadUrl}；为 null 时按文件 id 拼 edge.forgecdn.net。</li>
 * </ul>
 */
public final class CurseForgeClient {

    /**
     * 镜像基址（无 header 即可 200 返回真实数据）。
     * 可用 {@code -Dnpl.curseforge.base=...} 覆盖，方便换镜像或做失败降级的联调。
     */
    private static final String BASE = System.getProperty(
            "npl.curseforge.base", "https://mod.mcimirror.top/curseforge");

    /** 下载镜像（存储桶域名替换，PCL 的 DlSourceModGet 同款）。 */
    private static final String CDN_MIRROR = "https://mod.mcimirror.top";

    private static final String GAME_ID = "432";

    /** CurseForge 搜索排序：2 = 人气。 */
    private static final int SORT_POPULARITY = 2;

    /** 搜索页一页最多 50 条。 */
    private static final int MAX_PAGE_SIZE = 50;

    private final Http http;

    public CurseForgeClient(Http http) {
        this.http = http;
    }

    /** 搜索分页结果（已归一成 {@link ResourceProject}）。 */
    public record SearchResult(List<ResourceProject> items, int totalHits) {
    }

    // ===== 搜索 =====

    public SearchResult search(ResourceType type,
                               String query,
                               String mcVersion,
                               Set<LoaderType> loaders,
                               ResourceCategory category,
                               int offset,
                               int limit) throws IOException {
        ResourceType t = type == null ? ResourceType.MOD : type;
        StringBuilder url = new StringBuilder(BASE).append("/v1/mods/search")
                .append("?gameId=").append(GAME_ID)
                .append("&classId=").append(t.curseForgeClassId())
                .append("&sortField=").append(SORT_POPULARITY)
                .append("&sortOrder=desc")
                .append("&index=").append(Math.max(0, offset))
                .append("&pageSize=").append(Math.max(1, Math.min(MAX_PAGE_SIZE, limit)));

        if (query != null && !query.isBlank()) {
            url.append("&searchFilter=").append(enc(query.trim()));
        }
        if (mcVersion != null && !mcVersion.isBlank()) {
            url.append("&gameVersion=").append(enc(mcVersion.trim()));
        }
        // 分类：只有 CurseForge 侧存在的分类才能带上 categoryId，否则忽略（宁可放宽也别报错）
        if (category != null && category.curseForgeId() != null) {
            url.append("&categoryId=").append(category.curseForgeId());
        }
        // 加载器：CF 只能传一个，取枚举里最靠前的那个
        LoaderType loader = firstLoader(loaders);
        if (loader != null && curseForgeLoaderId(loader) > 0) {
            url.append("&modLoaderType=").append(curseForgeLoaderId(loader));
        }

        JsonObject json = parseObject(http.getString(url.toString()));
        JsonArray arr = json.has("data") && json.get("data").isJsonArray()
                ? json.getAsJsonArray("data") : new JsonArray();
        List<ResourceProject> out = new ArrayList<>();
        for (JsonElement el : arr) {
            if (el.isJsonObject()) {
                out.add(toProject(el.getAsJsonObject(), mcVersion));
            }
        }
        int total = json.has("pagination") && json.getAsJsonObject("pagination").has("totalCount")
                ? json.getAsJsonObject("pagination").get("totalCount").getAsInt()
                : out.size();
        // 多加载器：CF 侧只按一个加载器筛，其余需求在这里补过滤
        if (loaders != null && loaders.size() > 1) {
            List<ResourceProject> filtered = new ArrayList<>();
            for (ResourceProject p : out) {
                if (matchesAnyLoader(p.loaders(), loaders)) {
                    filtered.add(p);
                }
            }
            out = filtered;
        }
        return new SearchResult(out, total);
    }

    /** 查某个工程在指定 MC 版本 + 加载器下的可下载文件列表，按发布时间倒序。 */
    public List<ResourceSearcher.ResourceVersion> versions(String modId,
                                                           String mcVersion,
                                                           Set<LoaderType> loaders) throws IOException {
        if (modId == null || modId.isBlank()) {
            return List.of();
        }
        if (!modId.trim().matches("\\d+")) {
            // CurseForge 的 /v1/mods/{id}/files 只认数字 modId；文本 slug 要先经搜索换成 id
            throw new IOException("CurseForge 版本查询需要数字 modId，收到: " + modId
                    + "（用搜到的 ResourceProject 直接传进来即可，它的 id 形如 cf:394468）");
        }
        StringBuilder url = new StringBuilder(BASE)
                .append("/v1/mods/").append(enc(modId.trim())).append("/files")
                .append("?index=0&pageSize=").append(MAX_PAGE_SIZE);
        if (mcVersion != null && !mcVersion.isBlank()) {
            url.append("&gameVersion=").append(enc(mcVersion.trim()));
        }
        LoaderType loader = firstLoader(loaders);
        if (loader != null && curseForgeLoaderId(loader) > 0) {
            url.append("&modLoaderType=").append(curseForgeLoaderId(loader));
        }

        JsonObject json = parseObject(http.getString(url.toString()));
        JsonArray arr = json.has("data") && json.get("data").isJsonArray()
                ? json.getAsJsonArray("data") : new JsonArray();

        // 顺手记下 fileDate，最后按发布时间倒序（CF 返回顺序不保证）
        record Dated(String date, ResourceSearcher.ResourceVersion version) {
        }
        List<Dated> dated = new ArrayList<>();
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject o = el.getAsJsonObject();
            String fileId = str(o, "id");
            String fileName = str(o, "fileName");
            List<String> rawVersions = strList(o, "gameVersions");
            List<String> gameVersions = new ArrayList<>();
            List<String> fileLoaders = new ArrayList<>();
            for (String v : rawVersions) {
                if (isMinecraftVersion(v)) {
                    gameVersions.add(v);
                } else if (isLoaderName(v)) {
                    fileLoaders.add(normalizeLoaderName(v));
                }
            }
            // 多加载器需求：文件实际支持的加载器与请求没有交集就跳过
            if (loaders != null && loaders.size() > 1 && !matchesAnyLoader(fileLoaders, loaders)) {
                continue;
            }
            long size = o.has("fileLength") ? o.get("fileLength").getAsLong() : -1;
            if (size == 0) {
                size = -1; // CF 会错误地返回 0
            }
            dated.add(new Dated(str(o, "fileDate"), new ResourceSearcher.ResourceVersion(
                    fileId,
                    modId,
                    displayNameOf(o, fileName),
                    null,                          // CF 没有独立的 version_number，用 displayName
                    gameVersions,
                    fileLoaders,
                    downloadUrl(o, fileId, fileName),
                    fileName,
                    size,
                    sha1Of(o),
                    "curseforge",
                    fileDependencies(o)
            )));
        }
        // 按发布时间倒序（fileDate 是 ISO，字符串直接比即可）
        dated.sort(Comparator.comparing((Dated d) -> d.date() == null ? "" : d.date()).reversed());
        List<ResourceSearcher.ResourceVersion> out = new ArrayList<>(dated.size());
        for (Dated d : dated) {
            out.add(d.version());
        }
        return out;
    }

    /** 按数字 modId 查单个项目（依赖跳转用）。 */
    public ResourceProject project(String modId) throws IOException {
        if (modId == null || modId.isBlank()) {
            throw new IOException("项目 id 不能为空");
        }
        JsonObject json = parseObject(http.getString(BASE + "/v1/mods/" + enc(modId)));
        if (!json.has("data") || !json.get("data").isJsonObject()) {
            throw new IOException("CurseForge 没有返回项目数据");
        }
        return toProject(json.getAsJsonObject("data"), null);
    }

    /**
     * CF 文件依赖：{@code relationType} 3 = 必需、2 = 可选、5 = 不兼容，
     * 其余（1 嵌入库 / 4 工具 / 6 包含）对「缺了能不能启动」没意义，忽略。
     */
    private static List<ResourceSearcher.ResourceDependency> fileDependencies(JsonObject o) {
        if (!o.has("dependencies") || !o.get("dependencies").isJsonArray()) {
            return List.of();
        }
        List<ResourceSearcher.ResourceDependency> out = new ArrayList<>();
        for (JsonElement el : o.getAsJsonArray("dependencies")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject d = el.getAsJsonObject();
            int relation = d.has("relationType") ? d.get("relationType").getAsInt() : 0;
            String type = switch (relation) {
                case 3 -> "required";
                case 2 -> "optional";
                case 5 -> "incompatible";
                default -> null;
            };
            if (type == null || !d.has("modId")) {
                continue;
            }
            out.add(new ResourceSearcher.ResourceDependency(
                    String.valueOf(d.get("modId").getAsLong()),
                    null,
                    type,
                    null,
                    "curseforge"));
        }
        return out;
    }

    // ===== JSON → ResourceProject =====

    private static ResourceProject toProject(JsonObject o, String mcVersion) {
        String id = str(o, "id");
        String title = str(o, "name");
        String slug = str(o, "slug");
        if (slug == null || slug.isBlank()) {
            slug = id;
        }
        String icon = null;
        if (o.has("logo") && o.get("logo").isJsonObject()) {
            icon = str(o.getAsJsonObject("logo"), "thumbnailUrl");
            if (icon != null && icon.isBlank()) {
                icon = null;
            }
        }
        String author = null;
        if (o.has("authors") && o.get("authors").isJsonArray()) {
            List<String> names = new ArrayList<>();
            for (JsonElement a : o.getAsJsonArray("authors")) {
                if (a.isJsonObject()) {
                    String n = str(a.getAsJsonObject(), "name");
                    if (n != null && !n.isBlank()) {
                        names.add(n);
                    }
                }
            }
            if (!names.isEmpty()) {
                author = String.join(", ", names);
            }
        }
        List<String> categories = new ArrayList<>();
        if (o.has("categories") && o.get("categories").isJsonArray()) {
            for (JsonElement c : o.getAsJsonArray("categories")) {
                if (c.isJsonObject()) {
                    String n = str(c.getAsJsonObject(), "name");
                    if (n != null) {
                        categories.add(n);
                    }
                }
            }
        }
        return new ResourceProject(
                "cf:" + id,
                "curseforge",
                title,
                str(o, "summary"),
                icon,
                o.has("downloadCount") && !o.get("downloadCount").isJsonNull()
                        ? o.get("downloadCount").getAsLong() : 0L,
                // 需求明确：用 dateReleased，不用 dateModified
                dateOnly(str(o, "dateReleased")),
                loadersOf(o, mcVersion),
                categories,
                author,
                slug
        );
    }

    /** 从 latestFilesIndexes 里抠加载器；有 mcVersion 时只认同该版本的文件。 */
    private static List<String> loadersOf(JsonObject o, String mcVersion) {
        Set<String> all = new LinkedHashSet<>();
        Set<String> forVersion = new LinkedHashSet<>();
        if (o.has("latestFilesIndexes") && o.get("latestFilesIndexes").isJsonArray()) {
            for (JsonElement e : o.getAsJsonArray("latestFilesIndexes")) {
                if (!e.isJsonObject()) {
                    continue;
                }
                JsonObject f = e.getAsJsonObject();
                String name = curseForgeLoaderName(f.has("modLoader") && !f.get("modLoader").isJsonNull()
                        ? f.get("modLoader").getAsInt() : -1);
                if (name == null) {
                    continue;
                }
                all.add(name);
                String gv = str(f, "gameVersion");
                if (mcVersion != null && mcVersion.equals(gv)) {
                    forVersion.add(name);
                }
            }
        }
        if (!forVersion.isEmpty()) {
            return new ArrayList<>(forVersion);
        }
        return new ArrayList<>(all);
    }

    // ===== 工具 =====

    /** CurseForge 的 modLoader 数字：Forge=1, LiteLoader=2, Fabric=4, NeoForge=6。 */
    private static int curseForgeLoaderId(LoaderType type) {
        return switch (type) {
            case FORGE -> 1;
            case FABRIC -> 4;
            case NEOFORGE -> 6;
        };
    }

    private static String curseForgeLoaderName(int id) {
        return switch (id) {
            case 1 -> "Forge";
            case 2 -> "LiteLoader";
            case 3 -> "Quilt";   // 少数老数据
            case 4 -> "Fabric";
            case 5 -> "Quilt";
            case 6 -> "NeoForge";
            default -> null;
        };
    }

    private static boolean isLoaderName(String v) {
        return switch (v == null ? "" : v.toLowerCase()) {
            case "forge", "fabric", "neoforge", "quilt", "liteloader", "rift", "cauldron" -> true;
            default -> false;
        };
    }

    private static String normalizeLoaderName(String v) {
        return switch (v.toLowerCase()) {
            case "neoforge" -> "NeoForge";
            case "liteloader" -> "LiteLoader";
            case "quilt" -> "Quilt";
            case "rift" -> "Rift";
            case "cauldron" -> "Cauldron";
            case "forge" -> "Forge";
            case "fabric" -> "Fabric";
            default -> v;
        };
    }

    /** 判断是不是 Minecraft 版本号（1.20.1 / 24w14a 之类）。 */
    private static boolean isMinecraftVersion(String v) {
        if (v == null || v.isBlank()) {
            return false;
        }
        String s = v.trim();
        return s.matches("\\d+\\.\\d+(\\.\\d+)?") || s.matches("\\d{2}w\\d{2}[a-z]");
    }

    private static boolean matchesAnyLoader(List<String> projectLoaders, Set<LoaderType> wanted) {
        if (projectLoaders == null || projectLoaders.isEmpty()) {
            return false; // 没标注加载器，多加载器筛选下视为不匹配
        }
        for (String name : projectLoaders) {
            for (LoaderType t : wanted) {
                if (t.displayName().equalsIgnoreCase(name)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 取枚举里最靠前的加载器（保证同一请求多次调用结果一致）。 */
    private static LoaderType firstLoader(Set<LoaderType> loaders) {
        if (loaders == null || loaders.isEmpty()) {
            return null;
        }
        for (LoaderType t : LoaderType.values()) {
            if (loaders.contains(t)) {
                return t;
            }
        }
        return null;
    }

    private static String displayNameOf(JsonObject o, String fileName) {
        String d = str(o, "displayName");
        if (d != null && !d.isBlank()) {
            return d;
        }
        return fileName;
    }

    /** 优先用 API 给的 downloadUrl，缺失时按文件 id 拼 edge.forgecdn.net。 */
    private static String downloadUrl(JsonObject o, String fileId, String fileName) {
        String url = str(o, "downloadUrl");
        if (url != null && !url.isBlank()) {
            return url;
        }
        if (fileId == null || fileName == null || fileId.length() < 5) {
            return null;
        }
        String head = fileId.substring(0, fileId.length() - 3);
        String tail = fileId.substring(fileId.length() - 3);
        return "https://edge.forgecdn.net/files/" + head + "/" + tail + "/" + enc(fileName);
    }

    private static String sha1Of(JsonObject o) {
        if (!o.has("hashes") || !o.get("hashes").isJsonArray()) {
            return null;
        }
        for (JsonElement h : o.getAsJsonArray("hashes")) {
            if (!h.isJsonObject()) {
                continue;
            }
            JsonObject ho = h.getAsJsonObject();
            int algo = ho.has("algo") ? ho.get("algo").getAsInt() : -1;
            if (algo == 1) {
                return str(ho, "value");
            }
        }
        // 只有 md5（algo=2）时不当作 sha1 用，宁可跳过校验也别误判失败
        return null;
    }

    private static String dateOnly(String iso) {
        if (iso == null) {
            return null;
        }
        return iso.length() >= 10 ? iso.substring(0, 10) : iso;
    }

    private static JsonObject parseObject(String body) throws IOException {
        try {
            JsonElement el = JsonParser.parseString(body);
            if (!el.isJsonObject()) {
                throw new IOException("CurseForge 镜像返回的不是 JSON 对象");
            }
            return el.getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("CurseForge 镜像返回了无法解析的内容", e);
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
