package com.yjx.launcher.loader;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.yjx.launcher.LauncherPaths;
import com.yjx.launcher.model.VersionJson;
import com.yjx.launcher.net.Http;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 模组加载器元数据与安装清单来源。
 *
 * Fabric：meta.fabricmc.net 提供「某 MC 版本可用 loader 列表」和「合并前的 profile json」。
 * Forge：promotions_slim.json 给出每个 MC 版本的 latest / recommended。
 * NeoForge：maven-metadata.xml 全量版本列表，按 MC 版本前缀过滤。
 *
 * <p>Forge / NeoForge 的 profile 只能靠运行官方 installer 得到（要跑 processors），
 * 具体见 {@link ForgeInstaller}；Fabric 依然是纯下载合并。</p>
 */
public final class LoaderService {

    // Fabric meta：官方源对 Java 的 TLS 指纹不友好，几十 KB 的列表能卡到超时；
    // BMCLAPI 镜像响应快得多，优先用它，失败再回退官方。
    private static final String FABRIC_BMCL =
            "https://bmclapi2.bangbang93.com/fabric-meta/v2/versions/loader/";
    private static final String FABRIC_OFFICIAL =
            "https://meta.fabricmc.net/v2/versions/loader/";

    private static final String FORGE_PROMOTIONS =
            "https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json";
    // NeoForge 的 maven 官方源在部分网络下直接连不上（实测 maven.neoforged.net 443 连不上），
    // BMCLAPI 的 /maven 镜像有同一份 metadata，优先用它，官方做兜底
    private static final String NEOFORGE_METADATA_BMCL =
            "https://bmclapi2.bangbang93.com/maven/net/neoforged/neoforge/maven-metadata.xml";
    private static final String NEOFORGE_METADATA =
            "https://maven.neoforged.net/releases/net/neoforged/neoforge/maven-metadata.xml";

    private final Http http;
    private final Gson gson = new Gson();
    /** Forge / NeoForge installer 要用游戏目录；构造器传 null 时只支持 Fabric。 */
    private final ForgeInstaller forgeInstaller;

    public LoaderService(Http http) {
        this(http, null);
    }

    public LoaderService(Http http, LauncherPaths paths) {
        this.http = http;
        this.forgeInstaller = paths == null ? null : new ForgeInstaller(paths, http);
    }

    /** 取消正在跑的 Forge / NeoForge installer（Fabric 纯下载，没有要取消的东西）。 */
    public void cancel() {
        ForgeInstaller runner = forgeInstaller;
        if (runner != null) {
            runner.cancel();
        }
    }

    public List<LoaderVersion> listVersions(LoaderType type, String mcVersion) throws IOException {
        return switch (type) {
            case FABRIC -> listFabric(mcVersion);
            case FORGE -> listForge(mcVersion);
            case NEOFORGE -> listNeoForge(mcVersion);
        };
    }

    /** Fabric：接口直接返回该 MC 版本所有可用 loader，按版本号降序。 */
    private List<LoaderVersion> listFabric(String mcVersion) throws IOException {
        String body = http.getStringFirst(
                FABRIC_BMCL + mcVersion,
                FABRIC_OFFICIAL + mcVersion);
        JsonArray arr = JsonParser.parseString(body).getAsJsonArray();
        List<LoaderVersion> out = new ArrayList<>();
        for (JsonElement el : arr) {
            JsonObject o = el.getAsJsonObject();
            if (!o.has("loader")) {
                continue;
            }
            JsonObject loader = o.getAsJsonObject("loader");
            if (!loader.has("version")) {
                continue;
            }
            String ver = loader.get("version").getAsString();
            boolean stable = loader.has("stable") && loader.get("stable").getAsBoolean();
            out.add(new LoaderVersion(ver, mcVersion, stable, false));
        }
        return markRecommended(out);
    }

    /** Forge：只取该 MC 版本的 latest / recommended 两个稳定点。 */
    private List<LoaderVersion> listForge(String mcVersion) throws IOException {
        String body = http.getString(FORGE_PROMOTIONS);
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
        JsonObject promos = root.has("promos") ? root.getAsJsonObject("promos") : new JsonObject();

        List<LoaderVersion> out = new ArrayList<>();
        String latest = promos.has(mcVersion + "-latest") ? promos.get(mcVersion + "-latest").getAsString() : null;
        String recommended = promos.has(mcVersion + "-recommended")
                ? promos.get(mcVersion + "-recommended").getAsString() : null;

        if (recommended != null) {
            out.add(new LoaderVersion(recommended, mcVersion, true, true));
        }
        if (latest != null && !latest.equals(recommended)) {
            out.add(new LoaderVersion(latest, mcVersion, true, false));
        }
        return out;
    }

    /** NeoForge：maven metadata 版本形如 21.1.209，按 MC 的 minor.patch 前缀过滤。 */
    private List<LoaderVersion> listNeoForge(String mcVersion) throws IOException {
        String body = http.getStringFirst(NEOFORGE_METADATA_BMCL, NEOFORGE_METADATA);
        // 1.21.1 -> 21.1 ；1.20.4 -> 20.4
        String[] parts = mcVersion.split("\\.");
        if (parts.length < 2) {
            return List.of();
        }
        String prefix = parts[1] + "." + (parts.length > 2 ? parts[2] : "0");

        List<LoaderVersion> out = new ArrayList<>();
        Matcher m = Pattern.compile("<version>([^<]+)</version>").matcher(body);
        while (m.find()) {
            String ver = m.group(1).trim();
            if (ver.startsWith(prefix + ".")) {
                out.add(new LoaderVersion(ver, mcVersion, true, false));
            }
        }
        // 版本号降序，最新的排前面
        out.sort((a, b) -> compareDotted(b.version(), a.version()));
        return markRecommended(out);
    }

    /**
     * 拉取加载器的安装清单（合并前的 profile JSON）。
     *
     * <p>Fabric：直接下 meta 的 profile json；</p>
     * <p>Forge / NeoForge：下载并运行官方 installer（{@code --installClient}），
     * 从它生成的版本目录里取 profile json。installer 的 libraries 已经装进
     * {@code libraries/}，上层合并落盘后不需要再解析下载。</p>
     */
    public VersionJson fetchProfile(LoaderType type, String mcVersion, String loaderVersion)
            throws IOException {
        return fetchProfile(type, mcVersion, loaderVersion, null);
    }

    /** 带阶段回调的版本（Forge / NeoForge installer 会跑好几分钟，UI 要能看到进度文字）。 */
    public VersionJson fetchProfile(LoaderType type, String mcVersion, String loaderVersion,
                                    ForgeInstaller.StageListener stageListener) throws IOException {
        if (type != LoaderType.FABRIC) {
            ForgeInstaller runner = forgeInstaller;
            if (runner == null) {
                throw new IOException("没有配置游戏目录，无法运行 " + type.displayName() + " installer");
            }
            // 注意：installer 会自己在 versions/ 下建一个临时版本目录，这里读完 JSON 就删掉，
            // 统一用我们自己的 <mc>-<loader>-<ver> 命名（见 LauncherService.installLoader）
            ForgeInstaller.Result result = runner.install(type, mcVersion, loaderVersion, stageListener);
            VersionJson json = result.profile();
            json.id = new LoaderVersion(loaderVersion, mcVersion, true, false).installId(type);
            return json;
        }
        String body = http.getStringFirst(
                FABRIC_BMCL + mcVersion + "/" + loaderVersion + "/profile/json",
                FABRIC_OFFICIAL + mcVersion + "/" + loaderVersion + "/profile/json");
        VersionJson json = gson.fromJson(body, VersionJson.class);
        if (json == null) {
            throw new IOException("Fabric profile 解析失败: " + mcVersion + " / " + loaderVersion);
        }
        // profile 的 id 我们不用，统一改成本地目录名
        json.id = new LoaderVersion(loaderVersion, mcVersion, true, false).installId(type);
        return json;
    }

    /** 把第一条（版本号最高）的稳定版标为推荐。 */
    private static List<LoaderVersion> markRecommended(List<LoaderVersion> list) {
        if (list.isEmpty()) {
            return list;
        }
        for (int i = 0; i < list.size(); i++) {
            LoaderVersion v = list.get(i);
            if (v.stable()) {
                list.set(i, new LoaderVersion(v.version(), v.mcVersion(), true, true));
                break;
            }
        }
        return list;
    }

    private static int compareDotted(String a, String b) {
        String[] pa = a.split("[.\\-]");
        String[] pb = b.split("[.\\-]");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length ? parseInt(pa[i]) : 0;
            int vb = i < pb.length ? parseInt(pb[i]) : 0;
            if (va != vb) {
                return Integer.compare(va, vb);
            }
        }
        return 0;
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
