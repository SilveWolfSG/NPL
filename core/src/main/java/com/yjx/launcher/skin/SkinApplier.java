package com.yjx.launcher.skin;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 把皮肤「装进游戏」，两条完全不同的路：
 *
 * <h2>1.19.2 及以前：资源包覆盖</h2>
 * 内置默认皮肤就是 {@code assets/minecraft/textures/entity/steve.png}（宽臂）与
 * {@code alex.png}（细臂）。生成一个只含这两张图的资源包，再在 {@code options.txt} 的
 * {@code resourcePacks} 里启用它，默认皮肤就被换掉了。
 * <ul>
 *   <li>资源包：{@code <游戏目录>/resourcepacks/NPL-Skin.zip}</li>
 *   <li>{@code pack.mcmeta} 的 {@code pack_format} 按版本给（见 {@link #packFormat(String)}）</li>
 *   <li>两张图都写同一份像素：离线玩家的默认皮肤是按 UUID 哈希在 steve / alex 里挑的
 *       （{@code DefaultSkinHelper}），只写一张会有一半概率不生效</li>
 * </ul>
 *
 * <h2>1.19.3 及以上：CustomSkinLoader</h2>
 * 1.19.3 皮肤系统重构（宽臂 / 细臂拆成两个模型、内置资源校验变严），资源包覆盖不再可靠，
 * 得靠 mod。CustomSkinLoader 自带 {@code LocalSkin} 默认配置项：
 * <pre>
 * 配置文件  &lt;游戏目录&gt;/CustomSkinLoader/CustomSkinLoader.json
 * 皮肤文件  &lt;游戏目录&gt;/CustomSkinLoader/LocalSkin/skins/{USERNAME}.png   ← {USERNAME} 是字面占位符
 * </pre>
 * {@code Legacy} 类型里 {@code root} 不是本地路径，本地皮肤走 {@code skin} 模板：
 * {@code "LocalSkin/skins/{USERNAME}.png"}，相对 {@code CustomSkinLoader/} 目录解析
 * （源码：{@code LegacyLoader.LocalSkin} 用 {@code new File(DATA_DIR, url)} 打开本地文件，
 * 且 {@code HttpUtil0.isLocal} 只认「不以 http:// / https:// 开头」的字符串）。
 */
public final class SkinApplier {

    /** 资源包文件名（固定名，重复应用就覆盖，不会在列表里堆一串）。 */
    public static final String PACK_FILE_NAME = "NPL-Skin.zip";
    /** 写进 options.txt 的资源包标识（file/ + zip 名）。 */
    public static final String PACK_ID = "file/" + PACK_FILE_NAME;

    /** 宽臂模型（Minecraft / CustomSkinLoader 里叫 default）。 */
    public static final String MODEL_WIDE = "default";
    /** 细臂模型。 */
    public static final String MODEL_SLIM = "slim";

    /** 皮肤系统重构的版本分界：1.19.3 起内置皮肤变成 wide/slim 两套模型。 */
    private static final int[] SKIN_REFACTOR_VERSION = {1, 19, 3};

    /** CustomSkinLoader 的 LocalSkin 配置项（名字与 CSL 自带默认 profile 一致，才会被它自动维护）。 */
    private static final String CSL_PROFILE_NAME = "LocalSkin";
    private static final String CSL_SKIN_TEMPLATE = "LocalSkin/skins/{USERNAME}.png";
    private static final String CSL_CAPE_TEMPLATE = "LocalSkin/capes/{USERNAME}.png";
    private static final String CSL_ELYTRA_TEMPLATE = "LocalSkin/elytras/{USERNAME}.png";

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    /**
     * options.txt 里必须是<b>单行紧凑 JSON</b>：游戏按行读 options.txt，
     * 美化过的多行数组会被当成半行解析（resourcePacks 直接作废）。
     */
    private static final Gson COMPACT_GSON = new Gson();
    /** zip 条目固定时间戳，重复生成的文件才是同一份（方便比对 / 不触发无谓的重写）。 */
    private static final long ZIP_ENTRY_TIME = 946684800000L; // 2000-01-01

    /** 走哪条路。 */
    public enum Route {
        /** 1.19.2 及以前：资源包覆盖。 */
        RESOURCE_PACK,
        /** 1.19.3 及以上：CustomSkinLoader。 */
        CUSTOM_SKIN_LOADER
    }

    private final Path gameDir;
    private final Path modsDir;
    private final String versionId;
    private final String mcVersion;

    /**
     * @param gameDir   实际作为 {@code --gameDir} 的目录（纯原版是 .minecraft 根，加载器版本是
     *                  {@code versions/<id>/}，与 {@code LauncherService} 的版本隔离规则一致）
     * @param modsDir   该版本的 mods 目录（通常在 gameDir 下）
     * @param versionId 本地版本 id（只用于提示文案）
     * @param mcVersion 版本 JSON 里的 {@code clientVersion}（拿不到时用版本号 id）
     */
    public SkinApplier(Path gameDir, Path modsDir, String versionId, String mcVersion) {
        this.gameDir = gameDir.toAbsolutePath().normalize();
        this.modsDir = modsDir.toAbsolutePath().normalize();
        this.versionId = versionId == null ? "" : versionId;
        this.mcVersion = mcVersion == null || mcVersion.isBlank() ? versionId : mcVersion.strip();
    }

    // ===== 基础路径 / 判定 =====

    public Path gameDir() {
        return gameDir;
    }

    public Path modsDir() {
        return modsDir;
    }

    public String versionId() {
        return versionId;
    }

    public String mcVersion() {
        return mcVersion;
    }

    /** 这个版本该走哪条路。 */
    public Route route() {
        return routeOf(mcVersion);
    }

    /** 版本号 >= 1.19.3（或快照）就走 CustomSkinLoader。 */
    public boolean needsCustomSkinLoader() {
        return route() == Route.CUSTOM_SKIN_LOADER;
    }

    /** 资源包路径（1.19.2 及以前用）。 */
    public Path resourcePackFile() {
        return gameDir.resolve("resourcepacks").resolve(PACK_FILE_NAME);
    }

    /** 资源包目录。 */
    public Path resourcePacksDir() {
        return gameDir.resolve("resourcepacks");
    }

    /** 游戏读写的 options.txt（版本隔离时就在 versions/&lt;id&gt;/ 下）。 */
    public Path optionsFile() {
        return gameDir.resolve("options.txt");
    }

    /** CustomSkinLoader 的配置目录。 */
    public Path customSkinLoaderDir() {
        return gameDir.resolve("CustomSkinLoader");
    }

    /** CustomSkinLoader 配置文件。 */
    public Path customSkinLoaderConfig() {
        return customSkinLoaderDir().resolve("CustomSkinLoader.json");
    }

    /** 本地皮肤文件（{USERNAME} 展开成真实用户名后落盘的位置）。 */
    public Path localSkinFile(String username) {
        return customSkinLoaderDir().resolve("LocalSkin").resolve("skins")
                .resolve(safeUserName(username) + ".png");
    }

    /** mods 目录里所有看起来是 CustomSkinLoader 的 jar（文件名含 customskinloader，忽略大小写）。 */
    public List<Path> customSkinLoaderJars() {
        List<Path> out = new ArrayList<>();
        if (!Files.isDirectory(modsDir)) {
            return out;
        }
        try (var stream = Files.list(modsDir)) {
            for (Path file : stream.toList()) {
                String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                if (Files.isRegularFile(file) && name.endsWith(".jar")
                        && name.contains("customskinloader")) {
                    out.add(file);
                }
            }
        } catch (IOException e) {
            return out;
        }
        out.sort(java.util.Comparator.comparing(p -> p.getFileName().toString()));
        return out;
    }

    /** mods 目录里是否已经有 CustomSkinLoader。 */
    public boolean hasCustomSkinLoader() {
        return !customSkinLoaderJars().isEmpty();
    }

    // ===== 应用 =====

    /**
     * 应用皮肤。
     *
     * @param skinFile 皮肤库里的 PNG
     * @param model    {@link #MODEL_WIDE} / {@link #MODEL_SLIM}（其它值按宽臂处理）
     * @param username 离线用户名（CustomSkinLoader 按用户名找图）
     */
    public SkinResult apply(Path skinFile, String model, String username) {
        String problem = SkinStore.validate(skinFile);
        if (problem != null) {
            return SkinResult.failure("应用失败：" + problem);
        }
        String m = MODEL_SLIM.equalsIgnoreCase(model) ? MODEL_SLIM : MODEL_WIDE;
        return needsCustomSkinLoader()
                ? applyCustomSkinLoader(skinFile, m, username)
                : applyResourcePack(skinFile, m);
    }

    // ----- 1.19.2 及以前：资源包 -----

    private SkinResult applyResourcePack(Path skinFile, String model) {
        Path pack = resourcePackFile();
        try {
            Files.createDirectories(pack.getParent());
            writeResourcePack(pack, skinFile, mcVersion);
        } catch (IOException e) {
            return SkinResult.failure("生成资源包失败：" + e.getMessage());
        }

        SkinResult enable = enableInOptions(optionsFile(), PACK_ID);
        if (!enable.ok()) {
            return SkinResult.failure("资源包已生成到 " + pack + "，但修改 options.txt 失败："
                    + enable.message(), pack);
        }
        return SkinResult.success("已生成资源包 " + PACK_FILE_NAME + " 并写入 options.txt（"
                + (MODEL_SLIM.equals(model) ? "细臂 Alex" : "宽臂 Steve")
                + " 模型，仅 1.19.2 及以前生效）", pack);
    }

    /**
     * 生成资源包 zip：{@code pack.mcmeta} + 两张默认皮肤贴图。
     *
     * <p>1.19.2 及以前的皮肤贴图路径是 {@code assets/minecraft/textures/entity/steve.png}
     * （alex.png 是细臂）。1.19.3 起这两张图被拆成多张 wide/slim 贴图，所以这条路只到 1.19.2。</p>
     */
    public void writeResourcePack(Path target, Path skinFile, String mcVersion) throws IOException {
        byte[] skin = Files.readAllBytes(skinFile);
        JsonObject packSection = new JsonObject();
        packSection.addProperty("pack_format", packFormat(mcVersion));
        packSection.addProperty("description", "NullPointer Launcher 离线皮肤（NPL-Skin）");
        JsonObject mcmeta = new JsonObject();
        mcmeta.add("pack", packSection);

        try (OutputStream out = Files.newOutputStream(target);
             ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            putEntry(zip, "pack.mcmeta",
                    GSON.toJson(mcmeta).getBytes(StandardCharsets.UTF_8));
            putEntry(zip, "assets/minecraft/textures/entity/steve.png", skin);
            putEntry(zip, "assets/minecraft/textures/entity/alex.png", skin);
        }
    }

    private static void putEntry(ZipOutputStream zip, String name, byte[] data) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(ZIP_ENTRY_TIME);
        zip.putNextEntry(entry);
        zip.write(data);
        zip.closeEntry();
    }

    /**
     * 把 {@code file/NPL-Skin.zip} 加进 options.txt 的 {@code resourcePacks} 行。
     *
     * <p>1.13+ 这一行是 JSON 数组（{@code resourcePacks:["vanilla","file/x.zip"]}），
     * 1.12 及以前是逗号分隔（{@code resourcePacks:vanilla,file/x.zip}）。两种都认：
     * 已存在就不重复加（幂等），其它条目原样保留。</p>
     */
    public static SkinResult enableInOptions(Path optionsFile, String packId) {
        try {
            List<String> lines = Files.isRegularFile(optionsFile)
                    ? new ArrayList<>(Files.readAllLines(optionsFile, StandardCharsets.UTF_8))
                    : new ArrayList<>();

            int index = -1;
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (line != null && line.stripLeading().startsWith("resourcePacks:")) {
                    index = i;
                    break;
                }
            }

            if (index < 0) {
                lines.add("resourcePacks:[\"" + packId + "\"]");
            } else {
                String prefix = "resourcePacks:";
                String raw = lines.get(index).substring(lines.get(index).indexOf(':') + 1).strip();
                String merged = mergePackList(raw, packId);
                if (merged == null) {
                    // 已经是我们要的状态，不写盘（避免每次都改文件时间）
                    return SkinResult.success("options.txt 已启用 " + packId, optionsFile);
                }
                lines.set(index, prefix + merged);
            }

            if (optionsFile.getParent() != null) {
                Files.createDirectories(optionsFile.getParent());
            }
            com.yjx.launcher.util.AtomicFile.writeString(optionsFile, String.join("\n", lines) + "\n");
            return SkinResult.success("已写入 options.txt 的 resourcePacks", optionsFile);
        } catch (IOException e) {
            return SkinResult.failure(e.getMessage());
        }
    }

    /**
     * 把一条 {@code resourcePacks} 行的值合并好。
     *
     * @return 新的行值；如果里面已经有 target 返回 null 表示无需改动
     */
    private static String mergePackList(String raw, String target) {
        if (raw.startsWith("[")) {
            JsonArray array;
            try {
                JsonElement parsed = JsonParser.parseString(raw);
                array = parsed.isJsonArray() ? parsed.getAsJsonArray() : new JsonArray();
            } catch (RuntimeException e) {
                array = new JsonArray();
            }
            for (JsonElement element : array) {
                if (element.isJsonPrimitive() && target.equals(element.getAsString())) {
                    return null;
                }
            }
            array.add(target);
            return COMPACT_GSON.toJson(array);
        }

        // 1.12 及以前的逗号分隔写法
        String cleaned = raw.startsWith("\"") && raw.endsWith("\"") && raw.length() > 1
                ? raw.substring(1, raw.length() - 1) : raw;
        List<String> items = new ArrayList<>();
        if (!cleaned.isBlank()) {
            for (String part : cleaned.split(",")) {
                String item = part.strip().replace("\"", "");
                if (!item.isEmpty()) {
                    items.add(item);
                }
            }
        }
        if (items.contains(target)) {
            return null;
        }
        items.add(target);
        return String.join(",", items);
    }

    // ----- 1.19.3+：CustomSkinLoader -----

    private SkinResult applyCustomSkinLoader(Path skinFile, String model, String username) {
        List<Path> jars = customSkinLoaderJars();
        if (jars.isEmpty()) {
            return SkinResult.failure("没有在 " + modsDir + " 里找到 CustomSkinLoader，"
                    + "1.19.3 及以后改离线皮肤必须先装这个 mod");
        }
        String name = safeUserName(username);
        if (name.isEmpty()) {
            return SkinResult.failure("离线用户名为空，CustomSkinLoader 按用户名找皮肤，无法写入");
        }

        Path target = localSkinFile(name);
        try {
            Files.createDirectories(target.getParent());
            Files.copy(skinFile, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            return SkinResult.failure("复制皮肤到 CustomSkinLoader/LocalSkin 失败：" + e.getMessage());
        }

        try {
            writeCustomSkinLoaderConfig(customSkinLoaderConfig(), model);
        } catch (IOException e) {
            return SkinResult.failure("皮肤已复制，但写 CustomSkinLoader.json 失败：" + e.getMessage(), target);
        }

        return SkinResult.success("已写入 CustomSkinLoader 配置：LocalSkin/skins/" + name + ".png（"
                + (MODEL_SLIM.equals(model) ? "细臂 Alex" : "宽臂 Steve")
                + " 模型，使用 " + jars.get(0).getFileName() + "）", target);
    }

    /**
     * 写 / 合并 CustomSkinLoader 的配置。
     *
     * <p>只动 {@code loadlist} 里的 LocalSkin 一项，其它皮肤源（正版 / 各种皮肤站）与用户的
     * 其它开关一律原样保留。已经存在 LocalSkin 项时就地更新（用户可能自己改过 cape 路径），
     * 否则插到列表最前面——离线优先，本地图先命中，不必为每个玩家都去访问皮肤站。</p>
     *
     * <p>真实结构（15.x 源码 {@code customskinloader.config.Config} / {@code SkinSiteProfile}）：
     * 顶层是 {@code loadlist} 等字段，每一项是 {@code name / type / skin / cape / elytra /
     * model / checkPNG}；{@code type} 用 {@code Legacy} 才会走「本地文件」分支。</p>
     */
    public void writeCustomSkinLoaderConfig(Path configFile, String model) throws IOException {
        JsonObject root;
        if (Files.isRegularFile(configFile)) {
            try {
                JsonElement parsed = JsonParser.parseString(
                        Files.readString(configFile, StandardCharsets.UTF_8));
                root = parsed.isJsonObject() ? parsed.getAsJsonObject() : new JsonObject();
            } catch (RuntimeException e) {
                // 原文件坏了：备份一份再从空配置重建（不静默丢用户文件）
                Path backup = configFile.resolveSibling(configFile.getFileName() + ".npl-broken");
                Files.copy(configFile, backup, StandardCopyOption.REPLACE_EXISTING);
                root = new JsonObject();
            }
        } else {
            root = new JsonObject();
        }

        JsonArray loadlist;
        JsonElement existing = root.get("loadlist");
        if (existing != null && existing.isJsonArray()) {
            loadlist = existing.getAsJsonArray();
        } else {
            loadlist = new JsonArray();
            root.add("loadlist", loadlist);
        }

        JsonObject profile = new JsonObject();
        profile.addProperty("name", CSL_PROFILE_NAME);
        profile.addProperty("type", "Legacy");
        profile.addProperty("skin", CSL_SKIN_TEMPLATE);
        profile.addProperty("cape", CSL_CAPE_TEMPLATE);
        profile.addProperty("elytra", CSL_ELYTRA_TEMPLATE);
        profile.addProperty("model", MODEL_SLIM.equals(model) ? MODEL_SLIM : MODEL_WIDE);
        // 本地文件不需要 CSL 再发一次 HTTP 校验 PNG
        profile.addProperty("checkPNG", false);

        int replaceAt = -1;
        for (int i = 0; i < loadlist.size(); i++) {
            JsonElement item = loadlist.get(i);
            if (item != null && item.isJsonObject()) {
                JsonElement nameElement = item.getAsJsonObject().get("name");
                if (nameElement != null && nameElement.isJsonPrimitive()
                        && CSL_PROFILE_NAME.equalsIgnoreCase(nameElement.getAsString())) {
                    replaceAt = i;
                    break;
                }
            }
        }
        if (replaceAt >= 0) {
            loadlist.set(replaceAt, profile);
        } else {
            JsonArray rebuilt = new JsonArray();
            rebuilt.add(profile);
            for (JsonElement item : loadlist) {
                rebuilt.add(item);
            }
            root.add("loadlist", rebuilt);
        }

        Files.createDirectories(configFile.getParent());
        com.yjx.launcher.util.AtomicFile.writeString(configFile, GSON.toJson(root));
    }

    // ===== 版本判定 =====

    /**
     * 从版本 JSON 里读 {@code clientVersion}（加载器版本合并后这个字段也还在），读不到返回 null。
     *
     * <p>比按版本 id 猜更准：自定义版本目录名（比如 PCL 的 {@code 1.20.1-Forge 47.3.0}）
     * 光看 id 也能推，但客户端 JSON 里写死的是权威值。</p>
     */
    public static String clientVersionOf(Path versionJson) {
        if (versionJson == null || !Files.isRegularFile(versionJson)) {
            return null;
        }
        try {
            JsonElement parsed = JsonParser.parseString(
                    Files.readString(versionJson, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) {
                return null;
            }
            JsonElement value = parsed.getAsJsonObject().get("clientVersion");
            return value == null || !value.isJsonPrimitive() ? null : value.getAsString();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** 版本 → 走哪条路（解析不了的快照按新皮肤系统处理）。 */
    public static Route routeOf(String mcVersion) {
        int[] v = parseVersion(mcVersion);
        if (v == null) {
            return Route.CUSTOM_SKIN_LOADER;
        }
        return compare(v, SKIN_REFACTOR_VERSION) >= 0 ? Route.CUSTOM_SKIN_LOADER : Route.RESOURCE_PACK;
    }

    /** 资源包 {@code pack_format}（官方资源包版本表）。 */
    public static int packFormat(String mcVersion) {
        int[] v = parseVersion(mcVersion);
        if (v == null) {
            // 快照：按 1.19.2 给（这条路本来也只服务 1.19.2 及以前）
            return 9;
        }
        if (compare(v, new int[]{1, 19, 3}) >= 0) {
            return 12; // 1.19.3 —— 走不到这里，留着保证函数自洽
        }
        if (compare(v, new int[]{1, 19}) >= 0) {
            return 9;  // 1.19 ~ 1.19.2
        }
        if (compare(v, new int[]{1, 18}) >= 0) {
            return 8;  // 1.18 ~ 1.18.2
        }
        if (compare(v, new int[]{1, 17}) >= 0) {
            return 7;  // 1.17 ~ 1.17.1
        }
        if (compare(v, new int[]{1, 16, 2}) >= 0) {
            return 6;  // 1.16.2 ~ 1.16.5
        }
        if (compare(v, new int[]{1, 15}) >= 0) {
            return 5;  // 1.15 ~ 1.16.1
        }
        if (compare(v, new int[]{1, 13}) >= 0) {
            return 4;  // 1.13 ~ 1.14.4
        }
        if (compare(v, new int[]{1, 11}) >= 0) {
            return 3;  // 1.11 ~ 1.12.2
        }
        if (compare(v, new int[]{1, 9}) >= 0) {
            return 2;  // 1.9 ~ 1.10.2
        }
        return 1;      // 1.6.1 ~ 1.8.9
    }

    /** 解析 "1.19.2" → {1,19,2}；快照（"23w31a"）等解析不了返回 null。 */    static int[] parseVersion(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.strip();
        int dash = value.indexOf('-');
        if (dash > 0) {
            // 1.20.1-fabric-0.15.11 之类：只取前面的游戏版本号
            value = value.substring(0, dash);
        }
        String[] parts = value.split("\\.");
        if (parts.length == 0 || parts.length > 4) {
            return null;
        }
        int[] out = new int[3];
        for (int i = 0; i < Math.min(parts.length, 3); i++) {
            String part = parts[i];
            if (part.isEmpty()) {
                return null;
            }
            int end = 0;
            while (end < part.length() && Character.isDigit(part.charAt(end))) {
                end++;
            }
            if (end == 0) {
                return null;
            }
            try {
                out[i] = Integer.parseInt(part.substring(0, end));
            } catch (NumberFormatException e) {
                return null;
            }
            // 允许 "1.20.1-pre2" 这种尾巴
            if (end != part.length() && i == Math.min(parts.length, 3) - 1) {
                if (!Character.isLetter(part.charAt(end)) && part.charAt(end) != '-') {
                    return null;
                }
            }
        }
        return out;
    }

    private static int compare(int[] a, int[] b) {
        for (int i = 0; i < 3; i++) {
            int left = i < a.length ? a[i] : 0;
            int right = i < b.length ? b[i] : 0;
            if (left != right) {
                return Integer.compare(left, right);
            }
        }
        return 0;
    }

    /** 用户名清洗：MC 用户名只允许 [A-Za-z0-9_]，这里额外把路径字符挡掉。 */
    private static String safeUserName(String username) {
        if (username == null) {
            return "";
        }
        String value = username.strip();
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean bad = c < 0x20 || "<>:\"/\\|?*".indexOf(c) >= 0;
            if (!bad) {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
