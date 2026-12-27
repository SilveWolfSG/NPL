package com.yjx.launcher.cli;

import com.yjx.launcher.loader.LoaderType;
import com.yjx.launcher.mod.ResourceCategories;
import com.yjx.launcher.mod.ResourceCategory;
import com.yjx.launcher.mod.ResourceProject;
import com.yjx.launcher.mod.ResourceSearcher;
import com.yjx.launcher.mod.ResourceType;
import com.yjx.launcher.mod.SearchQuery;
import com.yjx.launcher.net.Downloader;
import com.yjx.launcher.net.Http;
import com.yjx.launcher.net.UrlRedactor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * {@code cli resource} 子命令：验证双源搜索 / 版本列表 / 真实下载。
 *
 * <p>刻意不经过 {@code LauncherService}：那个类正被别的代理改，这里直接
 * {@code new ResourceSearcher(new Http())}，互不影响。</p>
 *
 * <pre>
 * resource <类型> [关键词] [--mc 1.20.1] [--loader fabric] [--source mr|cf|all]
 *                          [--limit 10] [--page 0] [--category 性能优化]
 * resource categories [类型]          打印分类表
 * resource versions --project mr:sodium [--mc 1.20.1] [--loader fabric]
 * resource download --project mr:sodium [--mc 1.20.1] [--loader fabric]
 *                          [--out 目录] [--index 0] [--keep]
 * </pre>
 */
final class ResourceCommand {

    private ResourceCommand() {
    }

    private static final Set<String> FLAGS = Set.of("keep", "help");

    static void run(List<String> args) throws Exception {
        run(args, new Http());
    }

    /** 包内可见：测试可以传入替换了底层 HttpClient 的实例，不发起真实网络请求。 */
    static void run(List<String> args, Http http) throws Exception {
        Parsed parsed = Parsed.of(args);
        if (parsed.positional.isEmpty() || parsed.flags.contains("help")) {
            usage();
            return;
        }
        String sub = parsed.positional.get(0);
        switch (sub) {
            case "categories" -> printCategories(parsed);
            case "versions" -> versions(parsed, http);
            case "download" -> download(parsed, http);
            default -> search(parsed, http);
        }
    }

    // ===== 搜索 =====

    private static void search(Parsed parsed, Http http) throws Exception {
        ResourceType type = parseType(parsed.positional.get(0));
        if (type == null) {
            System.out.println("未知资源类型: " + parsed.positional.get(0));
            System.out.println("可选: mod / modpack / resourcepack / shader / datapack");
            return;
        }
        String keyword = parsed.positional.size() > 1 ? parsed.positional.get(1) : "";
        String mcVersion = parsed.options.get("mc");
        Set<LoaderType> loaders = parseLoaders(parsed.options.get("loader"));
        int limit = parseInt(parsed.options.get("limit"), 10, 1);
        int page = parseInt(parsed.options.get("page"), 0, 0);
        int offset = page * limit;

        boolean useCf = true;
        boolean useMr = true;
        String source = parsed.options.getOrDefault("source", "all").toLowerCase(Locale.ROOT);
        switch (source) {
            case "all", "" -> {
            }
            case "cf", "curseforge" -> useMr = false;
            case "mr", "modrinth" -> useCf = false;
            default -> {
                System.out.println("--source 只能是 mr / cf / all");
                return;
            }
        }

        ResourceCategory category = null;
        String categoryLabel = parsed.options.get("category");
        if (categoryLabel != null && !categoryLabel.isBlank()) {
            category = ResourceCategories.byLabel(type, categoryLabel);
            if (category == null) {
                System.out.println("「" + type.displayName() + "」没有分类: " + categoryLabel);
                System.out.println("可选: " + String.join(" / ", ResourceCategories.labels(type)));
                return;
            }
        }

        SearchQuery query = SearchQuery.builder()
                .query(keyword)
                .mcVersion(mcVersion)
                .loaders(loaders)
                .category(category)
                .sources(useCf, useMr)
                .page(offset, limit)
                .build();

        System.out.println("搜索条件: 类型=" + type.displayName()
                + "  关键词=" + (keyword.isEmpty() ? "(热门)" : keyword)
                + "  MC=" + (mcVersion == null || mcVersion.isBlank() ? "全部" : mcVersion)
                + "  加载器=" + (loaders.isEmpty() ? "不限" : joinLoaders(loaders))
                + "  分类=" + (category == null ? "全部" : category.label())
                + "  来源=" + (useCf && useMr ? "双源" : useCf ? "CurseForge" : "Modrinth"));
        System.out.println();

        ResourceSearcher searcher = new ResourceSearcher(http);
        long start = System.currentTimeMillis();
        ResourceSearcher.SearchReport report = searcher.searchWithReport(type, query);
        long cost = System.currentTimeMillis() - start;

        if (report.warning() != null) {
            System.out.println("[降级] " + report.warning());
        }
        long cfCount = report.result().items().stream().filter(ResourceProject::isCurseForge).count();
        long mrCount = report.result().items().size() - cfCount;
        System.out.printf("耗时 %d ms   去重前 CurseForge %d / Modrinth %d 条%n",
                cost, report.curseForgeRaw(), report.modrinthRaw());
        System.out.printf("合并去重后 %d 条（CurseForge %d / Modrinth %d，去掉重复 %d 条）   totalHits=%d%n",
                report.result().items().size(), cfCount, mrCount,
                Math.max(0, report.curseForgeRaw() + report.modrinthRaw() - report.result().items().size()),
                report.result().totalHits());
        System.out.println();

        if (report.result().items().isEmpty()) {
            System.out.println("没有匹配结果");
            return;
        }
        int i = 0;
        for (ResourceProject p : report.result().items()) {
            i++;
            System.out.printf("%2d. %s | %s | %s | %s | %s   [%s]%n",
                    i,
                    nullToDash(p.title()),
                    p.sourceLabel(),
                    p.downloadsText() + " 下载",
                    nullToDash(p.dateModified()),
                    p.loaders() == null || p.loaders().isEmpty() ? "-" : String.join(", ", p.loaders()),
                    p.id());
            if (p.description() != null && !p.description().isBlank()) {
                System.out.println("      " + ellipsis(p.description(), 90));
            }
        }
    }

    // ===== 版本列表 =====

    private static void versions(Parsed parsed, Http http) throws Exception {
        ResourceProject project = stubProject(parsed);
        String mcVersion = parsed.options.get("mc");
        Set<LoaderType> loaders = parseLoaders(parsed.options.get("loader"));

        System.out.println("项目: " + project.sourceLabel() + "  " + project.id());
        System.out.println("筛选: MC=" + (mcVersion == null || mcVersion.isBlank() ? "全部" : mcVersion)
                + "  加载器=" + (loaders.isEmpty() ? "不限" : joinLoaders(loaders)));
        System.out.println();

        ResourceSearcher searcher = new ResourceSearcher(http);
        long start = System.currentTimeMillis();
        List<ResourceSearcher.ResourceVersion> list = searcher.versions(project, mcVersion, loaders);
        System.out.printf("可用版本 %d 个（耗时 %d ms）：%n%n", list.size(), System.currentTimeMillis() - start);
        int i = 0;
        for (ResourceSearcher.ResourceVersion v : list) {
            i++;
            System.out.printf("%2d. %s | %s | %s | %s%n",
                    i,
                    nullToDash(v.name()),
                    nullToDash(v.fileName()),
                    ResourceSearcher.sizeText(v.size()),
                    v.sha1() == null ? "无校验值" : "sha1=" + v.sha1());
            System.out.printf("      游戏版本=%s  加载器=%s%n",
                    v.gameVersions() == null || v.gameVersions().isEmpty()
                            ? "-" : String.join(", ", v.gameVersions()),
                    v.loaders() == null || v.loaders().isEmpty()
                            ? "-" : String.join(", ", v.loaders()));
            System.out.println("      地址=" + displayUrl(v.downloadUrl()));
        }
    }

    // ===== 真实下载 =====

    private static void download(Parsed parsed, Http http) throws Exception {
        ResourceProject project = stubProject(parsed);
        String mcVersion = parsed.options.get("mc");
        Set<LoaderType> loaders = parseLoaders(parsed.options.get("loader"));
        int index = parseInt(parsed.options.get("index"), 0, 0);
        boolean keep = parsed.flags.contains("keep");

        Path outDir;
        String outOpt = parsed.options.get("out");
        if (outOpt != null && !outOpt.isBlank()) {
            outDir = Path.of(outOpt);
        } else {
            outDir = Path.of(System.getProperty("java.io.tmpdir"), "npl-resource-dl");
        }
        Files.createDirectories(outDir);

        ResourceSearcher searcher = new ResourceSearcher(http);
        List<ResourceSearcher.ResourceVersion> list = searcher.versions(project, mcVersion, loaders);
        if (list.isEmpty()) {
            System.out.println("没有可下载的版本（项目 " + project.id() + "）");
            return;
        }
        if (index >= list.size()) {
            System.out.println("--index 超出范围，只有 " + list.size() + " 个版本");
            return;
        }
        ResourceSearcher.ResourceVersion version = list.get(index);
        System.out.println("下载: " + version.name() + "  (" + version.fileName() + ")");
        System.out.println("大小: " + ResourceSearcher.sizeText(version.size())
                + "   sha1=" + nullToDash(version.sha1()));
        System.out.println("地址: " + displayUrl(version.downloadUrl()));
        System.out.println("目录: " + outDir.toAbsolutePath());
        System.out.println();

        long start = System.currentTimeMillis();
        Path saved = searcher.download(version, outDir, new ProgressPrinter());
        long cost = Math.max(1, System.currentTimeMillis() - start);

        long actualSize = Files.size(saved);
        System.out.println();
        System.out.println("[完成] " + saved.toAbsolutePath());
        System.out.printf("       实际大小=%s  耗时=%d ms  速度≈%s/s%n",
                ResourceSearcher.sizeText(actualSize), cost,
                ResourceSearcher.sizeText(actualSize * 1000 / cost));
        if (version.size() > 0) {
            System.out.println("       与 API 声明的大小一致: " + (actualSize == version.size()));
        }
        if (version.sha1() != null) {
            String actual = Downloader.sha1Of(saved);
            System.out.println("       SHA1 校验: "
                    + (actual.equalsIgnoreCase(version.sha1()) ? "通过" : "不匹配 actual=" + actual));
        }

        if (!keep) {
            Files.deleteIfExists(saved);
            System.out.println("       已删除临时文件（加 --keep 可保留）");
            try (var stream = Files.list(outDir)) {
                if (stream.findAny().isEmpty()) {
                    Files.deleteIfExists(outDir);
                }
            }
        }
    }

    // ===== 分类表 =====

    private static void printCategories(Parsed parsed) {
        List<ResourceType> types;
        if (parsed.positional.size() > 1) {
            ResourceType t = parseType(parsed.positional.get(1));
            if (t == null) {
                System.out.println("未知资源类型: " + parsed.positional.get(1));
                return;
            }
            types = List.of(t);
        } else {
            types = List.of(ResourceType.values());
        }
        for (ResourceType type : types) {
            List<ResourceCategory> list = ResourceCategories.of(type);
            long cfOnly = list.stream().filter(c -> c.modrinthSlug() == null).count();
            long mrOnly = list.stream().filter(c -> c.curseForgeId() == null).count();
            long both = list.size() - cfOnly - mrOnly;
            System.out.printf("%s（%d 项，含「全部」共 %d 项；双源 %d / 仅CF %d / 仅MR %d）%n",
                    type.displayName(), list.size(), list.size() + 1, both, cfOnly, mrOnly);
            System.out.println("  " + String.format("%-12s %-8s %-18s", "标签", "CF id", "Modrinth slug"));
            for (ResourceCategory c : list) {
                System.out.println("  " + String.format("%-12s %-8s %-18s",
                        c.label(),
                        c.curseForgeId() == null ? "-" : c.curseForgeId(),
                        c.modrinthSlug() == null ? "-" : c.modrinthSlug()));
            }
            System.out.println();
        }
    }

    // ===== 参数解析 =====

    /** 极简参数解析：{@code --key value} 与布尔 flag，剩余的是位置参数。 */
    private static final class Parsed {
        final List<String> positional = new ArrayList<>();
        final Map<String, String> options = new LinkedHashMap<>();
        final Set<String> flags = new LinkedHashSet<>();

        static Parsed of(List<String> args) {
            Parsed p = new Parsed();
            for (int i = 0; i < args.size(); i++) {
                String a = args.get(i);
                if (a.startsWith("--")) {
                    String key = a.substring(2);
                    if (FLAGS.contains(key)) {
                        p.flags.add(key);
                    } else if (i + 1 < args.size() && !args.get(i + 1).startsWith("--")) {
                        p.options.put(key, args.get(++i));
                    } else {
                        p.flags.add(key);
                    }
                } else {
                    p.positional.add(a);
                }
            }
            return p;
        }
    }

    private static ResourceProject stubProject(Parsed parsed) {
        String raw = parsed.options.get("project");
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(
                    "缺少 --project，格式为 mr:<slug> 或 cf:<modId>，例如 --project mr:sodium");
        }
        int colon = raw.indexOf(':');
        if (colon <= 0 || colon == raw.length() - 1) {
            throw new IllegalArgumentException("--project 格式应为 mr:<slug> 或 cf:<modId>，收到: " + raw);
        }
        String source = raw.substring(0, colon).toLowerCase(Locale.ROOT);
        String ident = raw.substring(colon + 1);
        boolean cf = switch (source) {
            case "cf", "curseforge" -> true;
            case "mr", "modrinth" -> false;
            default -> throw new IllegalArgumentException("未知来源前缀: " + source + "（只能是 mr / cf）");
        };
        // versions()/download() 只用到 source + slug(+id)，构造最小壳子即可
        return new ResourceProject(
                (cf ? "cf:" : "mr:") + ident,
                cf ? "curseforge" : "modrinth",
                ident,
                null,
                null,
                0L,
                null,
                List.of(),
                List.of(),
                null,
                ident
        );
    }

    private static ResourceType parseType(String raw) {
        return ResourceType.fromId(raw);
    }

    private static Set<LoaderType> parseLoaders(String raw) {
        Set<LoaderType> out = new LinkedHashSet<>();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        for (String part : raw.split(",")) {
            String s = part.trim();
            if (s.isEmpty()) {
                continue;
            }
            LoaderType t = LoaderType.fromId(s);
            if (t == null) {
                throw new IllegalArgumentException("未知加载器: " + s + "（可选 fabric/forge/neoforge）");
            }
            out.add(t);
        }
        return out;
    }

    private static int parseInt(String raw, int def, int min) {
        if (raw == null || raw.isBlank()) {
            return def;
        }
        try {
            return Math.max(min, Integer.parseInt(raw.trim()));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static String joinLoaders(Set<LoaderType> loaders) {
        List<String> names = new ArrayList<>();
        for (LoaderType t : loaders) {
            names.add(t.displayName());
        }
        return String.join(", ", names);
    }

    private static String nullToDash(String s) {
        return s == null || s.isBlank() ? "-" : s;
    }

    /**
     * 终端展示用的下载地址：只保留 scheme / host / port / path，去掉 userinfo、查询串和片段
     * （资源地址的查询串通常带临时签名）。只影响打印，实际下载仍使用原始 URL。
     */
    static String displayUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return "-";
        }
        String safe = UrlRedactor.redact(rawUrl);
        return safe.isEmpty() ? "-" : safe;
    }

    private static String ellipsis(String s, int max) {
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        return t.length() > max ? t.substring(0, max - 3) + "..." : t;
    }

    private static void usage() {
        System.out.println("""
                用法: cli resource <类型> [关键词] [选项]
                  类型: mod / modpack / resourcepack / shader / datapack

                选项:
                  --mc <版本>           例如 1.20.1
                  --loader <a,b>        fabric / forge / neoforge，可逗号分隔多个
                  --source <mr|cf|all>  来源，默认 all
                  --category <标签>      分类中文名，例如「性能优化」
                  --limit <N>           每源条数，默认 10
                  --page <N>            页码，默认 0

                其它子命令:
                  resource categories [类型]                 打印分类表
                  resource versions --project mr:sodium     查可用版本
                  resource download --project mr:sodium     真实下载一个文件
                      --out <目录>   --index <N>   --keep

                示例:
                  resource mod sodium --mc 1.20.1 --loader fabric --source mr
                  resource mod sodium --mc 1.20.1 --loader fabric --source all
                  resource mod --category 性能优化 --mc 1.20.1
                  resource versions --project mr:sodium --mc 1.20.1 --loader fabric
                  resource download --project mr:sodium --mc 1.20.1 --loader fabric
                """);
    }

    /** 下载进度打印（节流，避免刷屏）。 */
    private static final class ProgressPrinter implements Downloader.ProgressListener {
        private long last;

        @Override
        public void onProgress(int completed, int total, String currentLabel) {
            long now = System.currentTimeMillis();
            if (completed == total || now - last > 300) {
                last = now;
                System.out.printf("\r  %d/%d  %s      ", completed, total, currentLabel);
                if (completed == total) {
                    System.out.println();
                }
            }
        }
    }
}
