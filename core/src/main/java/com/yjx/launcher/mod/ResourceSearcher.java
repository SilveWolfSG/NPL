package com.yjx.launcher.mod;

import com.yjx.launcher.loader.LoaderType;
import com.yjx.launcher.net.DownloadSource;
import com.yjx.launcher.net.Downloader;
import com.yjx.launcher.net.Http;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 资源搜索门面：把 CurseForge 与 Modrinth 两源合成一份结果。
 *
 * <p>UI 只跟这个类打交道。两个来源并行查询、各自分页，合并后跨源去重
 * （同 slug/同名只留下载量高的），CurseForge 结果排在前面（PCL 同款）。</p>
 *
 * <p>失败降级：单源挂掉不影响另一源；两源都挂才抛异常。想知道哪一源降级了，
 * 用 {@link #searchWithReport} 拿 {@link SearchReport}。</p>
 */
public final class ResourceSearcher {

    /** 搜索结果的合并页。 */
    public record SearchResult(List<ResourceProject> items, int totalHits) {
    }

    /**
     * 带降级信息的搜索报告，UI 可以拿 {@link #warning()} 直接显示成一行提示。
     *
     * @param curseForgeRaw 去重前 CurseForge 返回的原始条数
     * @param modrinthRaw   去重前 Modrinth 返回的原始条数
     */
    public record SearchReport(SearchResult result,
                               boolean curseForgeOk,
                               boolean modrinthOk,
                               String warning,
                               int curseForgeRaw,
                               int modrinthRaw) {
    }

    /** 一个可下载的资源版本（模组/整合包/资源包通用形状）。 */
    public record ResourceVersion(String id,
                                  String projectId,
                                  String name,
                                  String versionNumber,
                                  List<String> gameVersions,
                                  List<String> loaders,
                                  String downloadUrl,
                                  String fileName,
                                  long size,
                                  String sha1,
                                  String source,
                                  List<ResourceDependency> dependencies) {
    }

    /**
     * 依赖项：版本文件声明的关联项目（Modrinth version.dependencies / CurseForge file.dependencies）。
     *
     * @param projectId 依赖项目 id（Modrinth 是 project_id，CurseForge 是数字 modId）
     * @param versionId 可选的精确版本 id
     * @param type      required / optional / incompatible
     * @param name      预填名称（通常为空，UI 再按 id 查标题）
     * @param source    modrinth / curseforge
     */
    public record ResourceDependency(String projectId,
                                     String versionId,
                                     String type,
                                     String name,
                                     String source) {

        /** 是否「必需」依赖（缺了模组加载不了）。 */
        public boolean required() {
            return "required".equalsIgnoreCase(type);
        }
    }

    /** 两源并行用的线程池（daemon，不阻止 JVM 退出）。 */
    private static final ExecutorService POOL = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "npl-resource-search");
        t.setDaemon(true);
        return t;
    });

    /** 单次搜索的等待上限：Http 自己已经有 45s 硬超时，这里兜一层防止 join 无限挂。 */
    private static final long JOIN_TIMEOUT_SECONDS = 180;

    private final Http http;
    private final ModrinthClient modrinth;
    private final CurseForgeClient curseForge;

    public ResourceSearcher(Http http) {
        this.http = http;
        this.modrinth = new ModrinthClient(http);
        this.curseForge = new CurseForgeClient(http);
    }

    public ModrinthClient modrinth() {
        return modrinth;
    }

    public CurseForgeClient curseForge() {
        return curseForge;
    }

    // ===== 搜索 =====

    /**
     * 双源搜索。
     *
     * <p>资源大类从 {@code query.category()} 反查；分类为 null（"全部"）时按 Mod 处理。
     * 想要明确指定大类（例如光影/资源包页），用 {@link #search(ResourceType, SearchQuery)}。</p>
     */
    public SearchResult search(SearchQuery query) throws IOException {
        ResourceType type = ResourceCategories.typeOf(query.category());
        return search(type == null ? ResourceType.MOD : type, query);
    }

    /** 指定资源大类的双源搜索。 */
    public SearchResult search(ResourceType type, SearchQuery query) throws IOException {
        return searchWithReport(type, query).result();
    }

    /**
     * 指定资源大类，并额外返回降级信息。
     *
     * <p>两源并行发出请求，各自用同一个 offset/limit，因此合并后的条数最多是
     * {@code limit * 2}（去重后更少）。{@code totalHits} 是两源命中数之和。</p>
     */
    public SearchReport searchWithReport(ResourceType type, SearchQuery query) throws IOException {
        if (query == null) {
            throw new IOException("搜索条件不能为空");
        }
        ResourceType t = type == null ? ResourceType.MOD : type;
        String mcVersion = query.mcVersion();
        Set<LoaderType> loaders = query.loaders();
        ResourceCategory category = query.category();

        AtomicReference<Exception> cfError = new AtomicReference<>();
        AtomicReference<Exception> mrError = new AtomicReference<>();

        CompletableFuture<CurseForgeClient.SearchResult> cfFuture = null;
        CompletableFuture<ModrinthClient.ProjectSearch> mrFuture = null;

        if (query.useCurseForge()) {
            cfFuture = CompletableFuture.supplyAsync(() -> {
                try {
                    return curseForge.search(t, query.query(), mcVersion, loaders, category,
                            query.offset(), query.limit());
                } catch (Exception e) {
                    cfError.set(e);
                    return new CurseForgeClient.SearchResult(List.of(), 0);
                }
            }, POOL);
        }
        if (query.useModrinth()) {
            mrFuture = CompletableFuture.supplyAsync(() -> {
                try {
                    return modrinth.searchProjects(query.query(), mcVersion, loaders,
                            t.modrinthProjectType(),
                            category == null ? null : category.modrinthSlug(),
                            query.offset(), query.limit());
                } catch (Exception e) {
                    mrError.set(e);
                    return new ModrinthClient.ProjectSearch(List.of(), 0);
                }
            }, POOL);
        }

        List<ResourceProject> cfItems = awaitCf(cfFuture);
        List<ResourceProject> mrItems = awaitMr(mrFuture);

        int cfTotal = cfFuture == null || cfFuture.isCompletedExceptionally() ? 0 : safeTotalCf(cfFuture);
        int mrTotal = mrFuture == null || mrFuture.isCompletedExceptionally() ? 0 : safeTotalMr(mrFuture);

        if (!query.useCurseForge() && !query.useModrinth()) {
            throw new IOException("至少要启用一个来源（CurseForge 或 Modrinth）");
        }

        boolean cfRequested = query.useCurseForge();
        boolean mrRequested = query.useModrinth();
        // 只看「请求了并且成功」，没请求的不算降级
        boolean cfOk = cfRequested && cfError.get() == null;
        boolean mrOk = mrRequested && mrError.get() == null;

        // 请求了的源全军覆没才算整体失败；只要还有一个成功就降级返回
        if (!cfOk && !mrOk) {
            Exception cause = cfRequested ? cfError.get() : mrError.get();
            String where = cfRequested && mrRequested ? "两个来源都查询失败"
                    : (cfRequested ? "CurseForge 镜像查询失败" : "Modrinth 查询失败");
            throw new IOException(where + "：" + describe(cause), cause);
        }

        List<ResourceProject> merged = mergeAndDedupe(cfItems, mrItems);
        int totalHits = (cfOk ? cfTotal : 0) + (mrOk ? mrTotal : 0);

        String warning = null;
        if (cfRequested && !cfOk) {
            warning = "CurseForge 镜像暂时不可用（" + describe(cfError.get()) + "），已降级为仅 Modrinth";
        } else if (mrRequested && !mrOk) {
            warning = "Modrinth 暂时不可用（" + describe(mrError.get()) + "），已降级为仅 CurseForge";
        }
        return new SearchReport(new SearchResult(merged, totalHits), cfOk, mrOk, warning,
                cfItems.size(), mrItems.size());
    }

    private static List<ResourceProject> awaitCf(CompletableFuture<CurseForgeClient.SearchResult> f) {
        if (f == null) {
            return List.of();
        }
        try {
            return f.orTimeout(JOIN_TIMEOUT_SECONDS, TimeUnit.SECONDS).join().items();
        } catch (CompletionException e) {
            return List.of();
        }
    }

    private static List<ResourceProject> awaitMr(CompletableFuture<ModrinthClient.ProjectSearch> f) {
        if (f == null) {
            return List.of();
        }
        try {
            return f.orTimeout(JOIN_TIMEOUT_SECONDS, TimeUnit.SECONDS).join().items();
        } catch (CompletionException e) {
            return List.of();
        }
    }

    private static int safeTotalCf(CompletableFuture<CurseForgeClient.SearchResult> f) {
        try {
            return f.getNow(new CurseForgeClient.SearchResult(List.of(), 0)).totalHits();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static int safeTotalMr(CompletableFuture<ModrinthClient.ProjectSearch> f) {
        try {
            return f.getNow(new ModrinthClient.ProjectSearch(List.of(), 0)).totalHits();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static String describe(Exception e) {
        if (e == null) {
            return "未知错误";
        }
        String m = e.getMessage();
        return m == null || m.isBlank() ? e.getClass().getSimpleName() : m;
    }

    /**
     * 合并 + 跨源去重。
     *
     * <p>顺序：CurseForge 在前（PCL 同款）。只有「来源不同 + 规范化标题或 slug 相同」
     * 才算重复，命中时保留下载量高的那个，但占用的仍是先出现的位置，
     * 这样同一条件多次分页的顺序是稳定的。</p>
     */
    static List<ResourceProject> mergeAndDedupe(List<ResourceProject> curseForgeItems,
                                                List<ResourceProject> modrinthItems) {
        List<ResourceProject> slots = new ArrayList<>();
        // 别名（t:标题 / s:slug）→ 已占用的槽位下标；一个槽位可能有多个别名
        Map<String, List<Integer>> index = new LinkedHashMap<>();

        List<ResourceProject> ordered = new ArrayList<>();
        ordered.addAll(curseForgeItems == null ? List.of() : curseForgeItems);
        ordered.addAll(modrinthItems == null ? List.of() : modrinthItems);

        for (ResourceProject p : ordered) {
            if (p == null) {
                continue;
            }
            List<String> aliases = aliases(p);
            if (aliases.isEmpty()) {
                continue;
            }
            // 找「同一个东西、但来自另一个源」的已有槽位
            Integer fuseAt = null;
            for (String alias : aliases) {
                for (int slot : index.getOrDefault(alias, List.of())) {
                    ResourceProject kept = slots.get(slot);
                    if (kept != null && !sameSource(kept, p)) {
                        fuseAt = slot;
                        break;
                    }
                }
                if (fuseAt != null) {
                    break;
                }
            }
            if (fuseAt != null) {
                if (p.downloads() > slots.get(fuseAt).downloads()) {
                    slots.set(fuseAt, p); // 同位置换成下载量更高的那条
                }
                for (String alias : aliases) {
                    index.computeIfAbsent(alias, k -> new ArrayList<>()).add(fuseAt);
                }
            } else {
                int slot = slots.size();
                slots.add(p);
                for (String alias : aliases) {
                    index.computeIfAbsent(alias, k -> new ArrayList<>()).add(slot);
                }
            }
        }
        return slots;
    }

    /** 去重别名：规范化标题 + 规范化 slug（CF 的 slug 是数字 id，不会和 MR 的撞，撞的是标题）。 */
    private static List<String> aliases(ResourceProject p) {
        List<String> out = new ArrayList<>(2);
        String title = normalize(p.title());
        if (!title.isEmpty()) {
            out.add("t:" + title);
        }
        String slug = normalize(p.slug());
        if (!slug.isEmpty()) {
            out.add("s:" + slug);
        }
        return out;
    }

    private static boolean sameSource(ResourceProject a, ResourceProject b) {
        String sa = a.source() == null ? "" : a.source();
        String sb = b.source() == null ? "" : b.source();
        return sa.equals(sb);
    }

    /** 规范化：小写 + 只留字母/数字/汉字，去掉空格与标点。 */
    private static String normalize(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }

    // ===== 版本 =====

    /** 查某个项目在指定 MC 版本 + 加载器下可下载的版本。 */
    public List<ResourceVersion> versions(ResourceProject project, String mcVersion,
                                          Set<LoaderType> loaders) throws IOException {
        if (project == null) {
            throw new IOException("项目不能为空");
        }
        if (project.isCurseForge()) {
            return curseForge.versions(curseForgeModId(project), mcVersion, loaders);
        }
        String identifier = project.slug();
        if (identifier == null || identifier.isBlank()) {
            // slug 缺失时退回 id（"mr:<projectId>"）
            String id = project.id();
            identifier = id != null && id.startsWith("mr:") ? id.substring(3) : id;
        }
        if (identifier == null || identifier.isBlank()) {
            throw new IOException("该项目没有可用标识，无法查询版本");
        }
        List<ModrinthClient.ModVersion> raw = modrinth.versions(identifier, mcVersion, loaders);
        List<ResourceVersion> out = new ArrayList<>(raw.size());
        for (ModrinthClient.ModVersion v : raw) {
            ModrinthClient.ModFile file = v.primaryFile();
            if (file == null) {
                continue;
            }
            out.add(new ResourceVersion(
                    v.id(),
                    v.projectId(),
                    v.name(),
                    v.versionNumber(),
                    v.gameVersions(),
                    v.loaders(),
                    file.url(),
                    file.filename(),
                    file.size(),
                    file.sha1(),
                    "modrinth",
                    v.dependencies()
            ));
        }
        return out;
    }

    /**
     * 按来源 + 项目 id 查单个项目（依赖跳转用）。
     * {@code source} 为 "curseforge" 时 id 是数字 modId，否则按 Modrinth project id / slug。
     */
    public ResourceProject projectById(String source, String id) throws IOException {
        if (id == null || id.isBlank()) {
            throw new IOException("项目 id 不能为空");
        }
        if ("curseforge".equalsIgnoreCase(source)) {
            return curseForge.project(id);
        }
        String mrId = id.startsWith("mr:") ? id.substring(3) : id;
        return modrinth.project(mrId);
    }

    /**
     * CurseForge 的 modId。{@link ResourceProject#slug()} 对 CF 就是数字 id；
     * 万一 slug 被替换成了别名，再从 {@code "cf:238222"} 里兜一次。
     */
    private static String curseForgeModId(ResourceProject project) {
        String slug = project.slug();
        if (slug != null && slug.matches("\\d+")) {
            return slug;
        }
        String id = project.id();
        if (id != null && id.startsWith("cf:")) {
            String rest = id.substring(3);
            if (rest.matches("\\d+")) {
                return rest;
            }
        }
        return slug;
    }

    // ===== 下载 =====

    /** 当前在跑的下载器（取消用）。 */
    private volatile Downloader activeDownloader;
    /** 本次下载是否已被取消（覆盖「取消」与「登记下载器」之间的竞态）。 */
    private volatile boolean downloadCancelled;

    /**
     * 取消当前资源下载：在途任务读到下一个分块会抛 {@link InterruptedException}。
     * 没有在跑的任务时是空操作。
     */
    public void cancelDownload() {
        downloadCancelled = true;
        Downloader dl = activeDownloader;
        if (dl != null) {
            dl.cancel();
        }
    }

    /**
     * 下载某个版本到目标目录（mods / shaderpacks / resourcepacks 由调用方决定）。
     *
     * <p>按下载源配置依次尝试（{@link DownloadSource#modCandidates(String)}）：自动模式
     * 先镜像（MCIM）、失败回退官方 CDN；仅官方模式只有官方地址；自定义用用户镜像根。
     * 「仅官方」时这里刻意不碰镜像，和改造前「先官方再镜像」的顺序不同。
     * 用户取消（InterruptedException）不换源重试，直接中止。</p>
     */
    public Path download(ResourceVersion version, Path targetDir,
                         Downloader.ProgressListener listener) throws Exception {
        if (version == null) {
            throw new IOException("版本不能为空");
        }
        if (version.fileName() == null || version.fileName().isBlank()) {
            throw new IOException("该版本没有文件名，无法下载");
        }
        if (targetDir == null) {
            throw new IOException("目标目录不能为空");
        }
        downloadCancelled = false;
        Files.createDirectories(targetDir);
        Path target = targetDir.resolve(sanitizeFileName(version.fileName()));

        String primary = version.downloadUrl();
        if (primary == null || primary.isBlank()) {
            throw new IOException("该版本没有可用的下载地址：" + version.fileName());
        }

        List<String> candidates = DownloadSource.modCandidates(primary);
        if (candidates.isEmpty()) {
            throw new IOException("没有可用的下载地址：" + version.fileName());
        }
        Exception last = null;
        for (String url : candidates) {
            try {
                fetchOne(url, version, target, listener);
                return target;
            } catch (Exception e) {
                if (isCancelled(e)) {
                    throw e;
                }
                last = e;
            }
        }
        throw last;
    }

    private void fetchOne(String url, ResourceVersion version, Path target,
                          Downloader.ProgressListener listener) throws Exception {
        try (Downloader dl = new Downloader(http, 2)) {
            activeDownloader = dl;
            if (downloadCancelled) {
                dl.cancel();
            }
            dl.downloadAll(List.of(new Downloader.Task(
                    version.fileName(), url, target, version.sha1(), version.size())), listener);
        } finally {
            activeDownloader = null;
        }
    }

    /** 异常链里是否是「用户取消」（下载器抛 InterruptedException / 消息带「已取消」）。 */
    private static boolean isCancelled(Throwable t) {
        Throwable current = t;
        while (current != null) {
            if (current instanceof InterruptedException) {
                return true;
            }
            String message = current.getMessage();
            if (message != null && message.contains("已取消")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * 把 CDN 域名换到 MCIM 镜像（PCL 的 DlSourceModGet 同款）。
     *
     * <p>镜像地址现在由 {@link DownloadSource} 统一决定：自动 / 自定义模式返回镜像 URL，
     * 「仅官方」或域名不在规则里返回 {@code null}。保留这个方法是为了不破坏旧调用点。</p>
     */
    static String mirrorOf(String url) {
        return DownloadSource.modMirrorUrl(url);
    }

    /** 防目录穿越：只留文件名部分。 */
    private static String sanitizeFileName(String name) {
        String s = name.replace('\\', '/');
        int slash = s.lastIndexOf('/');
        if (slash >= 0) {
            s = s.substring(slash + 1);
        }
        return s.isBlank() ? "download.bin" : s;
    }

    /** 供 UI/CLI 打印用的小工具：文件名 + 人类可读大小。 */
    public static String sizeText(long bytes) {
        if (bytes < 0) {
            return "未知";
        }
        if (bytes >= 1024L * 1024) {
            return String.format(Locale.ROOT, "%.2f MB", bytes / 1024.0 / 1024.0);
        }
        if (bytes >= 1024L) {
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        }
        return bytes + " B";
    }
}
