package com.yjx.launcher.net;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 下载源配置：原版（Mojang）与 Mod（Modrinth / CurseForge CDN）<b>各自一套</b>。
 *
 * <p>三种模式：</p>
 * <ul>
 *   <li>{@link Mode#AUTO}：镜像优先，镜像失败（HTTP 错误 / 超时 / SHA1 不符）自动回退官方；</li>
 *   <li>{@link Mode#OFFICIAL}：只用官方地址，完全不经过镜像；</li>
 *   <li>{@link Mode#CUSTOM}：用用户填的镜像根地址，路径规则与被替换的默认镜像一致
 *       （原版按 BMCLAPI 路径规则，Mod 按 Modrinth CDN 直连规则）；base 留空时退回默认镜像。</li>
 * </ul>
 *
 * <p>状态是进程内静态的：UI 在启动（AppShell 构造）和设置变更时调 {@code setXxx}，
 * 真正拼地址的地方（{@link MojangSource} / Installer / {@link Downloader.Task}）在每次
 * 请求时现读，所以改完不用重启启动器。</p>
 *
 * <p>重写只换 URL，不动 sha1 / size：镜像与官方文件内容一致，校验逻辑一个字都不用改。
 * 回退由 {@link Downloader} 统一执行（Task 带 fallbackUrl）。</p>
 */
public final class DownloadSource {

    /** 下载源模式。 */
    public enum Mode {
        AUTO("自动（镜像优先）"),
        OFFICIAL("仅官方"),
        CUSTOM("自定义");

        private final String displayName;

        Mode(String displayName) {
            this.displayName = displayName;
        }

        /** 给界面 / 提示文案用的中文名。 */
        public String displayName() {
            return displayName;
        }

        /** 存进 launcher.properties 的稳定键名。 */
        public String key() {
            return switch (this) {
                case AUTO -> "auto";
                case OFFICIAL -> "official";
                case CUSTOM -> "custom";
            };
        }

        /** 解析配置里的键名；空 / 非法一律当 {@link #AUTO}。 */
        public static Mode ofKey(String key) {
            if (key == null) {
                return AUTO;
            }
            return switch (key.strip().toLowerCase(Locale.ROOT)) {
                case "official" -> OFFICIAL;
                case "custom" -> CUSTOM;
                default -> AUTO;
            };
        }

        /** ComboBox 里直接显示中文（不要写成 AUTO / CUSTOM）。 */
        @Override
        public String toString() {
            return displayName;
        }
    }

    /** 原版默认镜像（BMCLAPI）。自定义 base 实际就是替换它的根地址。 */
    public static final String MOJANG_DEFAULT_MIRROR = "https://bmclapi2.bangbang93.com";
    /** Mod 默认镜像（MCIM，与 ResourceSearcher 原逻辑同一个）。 */
    public static final String MOD_DEFAULT_MIRROR = "https://mod.mcimirror.top";

    /**
     * 官方域名 → 镜像路径前缀。
     *
     * <p>BMCLAPI 的路径规则：元数据类域名（piston-meta / piston-data / launchermeta /
     * launcher.mojang.com）路径原样保留；{@code libraries.minecraft.net} 前面加
     * {@code /maven}；{@code resources.download.minecraft.net} 前面加 {@code /assets}。</p>
     */
    private record MojangRule(String host, String pathPrefix) {
    }

    private static final List<MojangRule> MOJANG_RULES = List.of(
            new MojangRule("piston-meta.mojang.com", ""),
            new MojangRule("piston-data.mojang.com", ""),
            new MojangRule("launchermeta.mojang.com", ""),
            new MojangRule("launcher.mojang.com", ""),
            new MojangRule("libraries.minecraft.net", "/maven"),
            new MojangRule("resources.download.minecraft.net", "/assets"));

    /** Mod 侧会被换到镜像的 CDN 域名（MCIM 镜像都支持，路径原样）。 */
    private static final List<String> MOD_CDN_HOSTS = List.of(
            "cdn.modrinth.com",
            "edge.forgecdn.net",
            "mediafilez.forgecdn.net",
            "media.forgecdn.net");

    private static volatile Mode mojangMode = Mode.AUTO;
    private static volatile String mojangCustomBase = "";
    private static volatile Mode modMode = Mode.AUTO;
    private static volatile String modCustomBase = "";

    private DownloadSource() {
    }

    // ===== 配置（原版 / Mod 各一套） =====

    public static void setMojangMode(Mode mode) {
        mojangMode = mode == null ? Mode.AUTO : mode;
    }

    /** 从配置键名设置（auto / official / custom）。 */
    public static void setMojangMode(String key) {
        setMojangMode(Mode.ofKey(key));
    }

    public static Mode mojangMode() {
        return mojangMode;
    }

    public static void setMojangCustomBase(String base) {
        mojangCustomBase = normalizeBase(base);
    }

    public static String mojangCustomBase() {
        return mojangCustomBase;
    }

    public static void setModMode(Mode mode) {
        modMode = mode == null ? Mode.AUTO : mode;
    }

    /** 从配置键名设置（auto / official / custom）。 */
    public static void setModMode(String key) {
        setModMode(Mode.ofKey(key));
    }

    public static Mode modMode() {
        return modMode;
    }

    public static void setModCustomBase(String base) {
        modCustomBase = normalizeBase(base);
    }

    public static String modCustomBase() {
        return modCustomBase;
    }

    /** 当前原版镜像根：AUTO → BMCLAPI；CUSTOM → 用户 base（留空退回 BMCLAPI）。 */
    public static String mojangMirrorRoot() {
        return mojangMode == Mode.CUSTOM && !mojangCustomBase.isBlank()
                ? mojangCustomBase : MOJANG_DEFAULT_MIRROR;
    }

    /** 当前 Mod 镜像根：AUTO → MCIM；CUSTOM → 用户 base（留空退回 MCIM）。 */
    public static String modMirrorRoot() {
        return modMode == Mode.CUSTOM && !modCustomBase.isBlank()
                ? modCustomBase : MOD_DEFAULT_MIRROR;
    }

    // ===== 原版 URL 重写 / 回退 =====

    /**
     * 原版地址的首选 URL：AUTO / CUSTOM 返回镜像地址，OFFICIAL 原样返回；
     * 不认识的域名（例如 Fabric 的 maven 仓库）原样返回。
     */
    public static String rewriteForMojang(String url) {
        if (url == null || url.isBlank() || mojangMode == Mode.OFFICIAL) {
            return url;
        }
        String mirror = mojangMirrorUrl(url, mojangMirrorRoot());
        return mirror == null ? url : mirror;
    }

    /**
     * 回退用的官方 URL：镜像优先且确实发生了替换时返回 {@code url} 本身；
     * OFFICIAL（没有镜像可回退）或域名不在规则里返回 {@code null}。
     */
    public static String fallbackForMojang(String url) {
        if (url == null || url.isBlank() || mojangMode == Mode.OFFICIAL) {
            return null;
        }
        String first = rewriteForMojang(url);
        return first != null && !first.equals(url) ? url : null;
    }

    /** 依次要试的原版地址（镜像 → 官方）。 */
    public static List<String> mojangCandidates(String url) {
        List<String> out = new ArrayList<>(2);
        String first = rewriteForMojang(url);
        if (first != null && !first.isBlank()) {
            out.add(first);
        }
        String fallback = fallbackForMojang(url);
        if (fallback != null && !fallback.isBlank() && !out.contains(fallback)) {
            out.add(fallback);
        }
        return out;
    }

    // ===== Mod URL 重写 / 回退 =====

    /** Mod 地址的首选 URL：AUTO / CUSTOM 返回镜像地址，OFFICIAL 原样返回。 */
    public static String rewriteForMod(String url) {
        if (url == null || url.isBlank() || modMode == Mode.OFFICIAL) {
            return url;
        }
        String mirror = modMirrorUrl(url, modMirrorRoot());
        return mirror == null ? url : mirror;
    }

    /** 回退用的官方 URL；语义同 {@link #fallbackForMojang(String)}。 */
    public static String fallbackForMod(String url) {
        if (url == null || url.isBlank() || modMode == Mode.OFFICIAL) {
            return null;
        }
        String first = rewriteForMod(url);
        return first != null && !first.equals(url) ? url : null;
    }

    /** 依次要试的 Mod 地址（镜像 → 官方）。 */
    public static List<String> modCandidates(String url) {
        List<String> out = new ArrayList<>(2);
        String first = rewriteForMod(url);
        if (first != null && !first.isBlank()) {
            out.add(first);
        }
        String fallback = fallbackForMod(url);
        if (fallback != null && !fallback.isBlank() && !out.contains(fallback)) {
            out.add(fallback);
        }
        return out;
    }

    /**
     * 兼容旧入口（ResourceSearcher.mirrorOf）：把 CDN 域名换成 Mod 镜像根。
     * 「仅官方」或域名不在规则里返回 {@code null}（表示没有镜像可用）。
     */
    public static String modMirrorUrl(String url) {
        if (url == null || url.isBlank() || modMode == Mode.OFFICIAL) {
            return null;
        }
        String mirror = modMirrorUrl(url, modMirrorRoot());
        return mirror == null || mirror.equals(url) ? null : mirror;
    }

    // ===== 内部：域名 → 镜像 =====

    /** 原版规则替换；域名不在规则里返回 null（调用方保留原 URL）。 */
    private static String mojangMirrorUrl(String url, String root) {
        String host = hostOf(url);
        if (host == null) {
            return null;
        }
        for (MojangRule rule : MOJANG_RULES) {
            if (host.equalsIgnoreCase(rule.host())) {
                return stripTrailingSlash(root) + rule.pathPrefix() + pathAndQuery(url);
            }
        }
        return null;
    }

    /** Mod CDN 域名替换；域名不在规则里返回 null（调用方保留原 URL）。 */
    private static String modMirrorUrl(String url, String root) {
        String host = hostOf(url);
        if (host == null) {
            return null;
        }
        for (String known : MOD_CDN_HOSTS) {
            if (host.equalsIgnoreCase(known)) {
                return stripTrailingSlash(root) + pathAndQuery(url);
            }
        }
        return null;
    }

    private static String hostOf(String url) {
        try {
            return URI.create(url).getHost();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 路径 + 查询串（镜像只换 host，路径原样保留）。 */
    private static String pathAndQuery(String url) {
        try {
            URI uri = URI.create(url);
            String path = uri.getRawPath();
            if (path == null || path.isEmpty()) {
                path = "/";
            }
            String query = uri.getRawQuery();
            return query == null ? path : path + "?" + query;
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String stripTrailingSlash(String base) {
        String out = base == null ? "" : base.strip();
        while (out.endsWith("/")) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }

    /** 用户填的 base 归一化：去空白、去结尾斜杠、没写协议时补 https://。 */
    private static String normalizeBase(String base) {
        String out = base == null ? "" : base.strip();
        if (out.isEmpty()) {
            return "";
        }
        if (!out.contains("://")) {
            out = "https://" + out;
        }
        return stripTrailingSlash(out);
    }

    // ===== 源性能学习（多源排序） =====
    // 思路参考 KAMUCL 的 DownloadSourcePool：每次下载记录「首字节耗时」，用 EWMA 平滑预测，
    // 失败过的源冷却一段时间排到末尾。这样镜像慢/挂的时候，下一个请求会提前选官方源，
    // 而不是每次都先撞一遍镜像再回退。

    /** 每个源 host 的统计。 */
    private static final class SourceStat {
        /** 平滑后的响应耗时（毫秒）；-1 表示还没采样过。 */
        volatile double ewmaMs = -1;
        /** 冷却截止时间（毫秒时间戳），失败后 15 秒内排到候选末尾。 */
        volatile long cooldownUntil;
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, SourceStat> SOURCE_STATS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static String sourceKey(String url) {
        try {
            String host = URI.create(url).getHost();
            return host == null ? url : host.toLowerCase(Locale.ROOT);
        } catch (RuntimeException e) {
            return url;
        }
    }

    /** 记录一次成功（首字节耗时毫秒），EWMA 权重 0.7 旧值 + 0.3 新值。 */
    public static void recordSourceSuccess(String url, long headMs) {
        if (url == null) {
            return;
        }
        SourceStat stat = SOURCE_STATS.computeIfAbsent(sourceKey(url), key -> new SourceStat());
        synchronized (stat) {
            if (stat.ewmaMs < 0) {
                stat.ewmaMs = headMs;
            } else {
                stat.ewmaMs = stat.ewmaMs * 0.7 + headMs * 0.3;
            }
            stat.cooldownUntil = 0;
        }
    }

    /** 记录一次失败：该源冷却 15 秒（期间排到候选末尾）。 */
    public static void recordSourceFailure(String url) {
        if (url == null) {
            return;
        }
        SourceStat stat = SOURCE_STATS.computeIfAbsent(sourceKey(url), key -> new SourceStat());
        stat.cooldownUntil = System.currentTimeMillis() + 15_000L;
    }

    /**
     * 把「首选地址 + 回退地址」按源性能排序。
     *
     * <p>冷却中的源排最后；有采样值的按快慢排；没采样过的源保持传入顺序（默认镜像优先）。
     * 排序是稳定的：相同分数时保持原顺序。</p>
     */
    public static List<String> orderCandidates(String preferred, String fallback) {
        List<String> out = new ArrayList<>(2);
        if (preferred != null && !preferred.isBlank()) {
            out.add(preferred);
        }
        if (fallback != null && !fallback.isBlank() && !fallback.equals(preferred)) {
            out.add(fallback);
        }
        if (out.size() < 2) {
            return out;
        }
        long now = System.currentTimeMillis();
        List<String> sorted = new ArrayList<>(out);
        sorted.sort((a, b) -> {
            double sa = scoreOf(a, now);
            double sb = scoreOf(b, now);
            int cmp = Double.compare(sa, sb);
            return cmp != 0 ? cmp : Integer.compare(out.indexOf(a), out.indexOf(b));
        });
        return sorted;
    }

    private static double scoreOf(String url, long now) {
        SourceStat stat = SOURCE_STATS.get(sourceKey(url));
        if (stat == null) {
            // 没采样过：排在已采样且健康的源之后（实测优先用快的），但排在冷却中的源之前
            // ——冷却说明首选刚失败过，这时应让尚未采样的回退源先上；同为未采样时稳定排序保持传入顺序
            return 2e12;
        }
        if (stat.cooldownUntil > now) {
            return 3e12; // 冷却中：排最后
        }
        return stat.ewmaMs < 0 ? 2e12 : stat.ewmaMs;
    }
}
