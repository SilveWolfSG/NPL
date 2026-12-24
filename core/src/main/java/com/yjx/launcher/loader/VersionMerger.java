package com.yjx.launcher.loader;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.yjx.launcher.LauncherPaths;
import com.yjx.launcher.model.VersionJson;
import com.yjx.launcher.net.Downloader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 合并带 inheritsFrom 的版本 JSON（加载器版本 → 原版父版本）。
 *
 * 合并规则与主流启动器一致：
 * - mainClass / id / type 取子版本
 * - assetIndex / assets / downloads / logging 取父版本（子版本一般不覆盖）
 * - libraries 子在前父在后，按 name 去重（子覆盖父）
 * - arguments.game 父在前子在后（父提供基础参数，子追加运行加载器所需参数）
 * - arguments.jvm 子在前父在后（子先注入 -D 之类，父补齐 -cp 等基础项）
 */
public final class VersionMerger {

    private VersionMerger() {
    }

    public static VersionJson merge(VersionJson child, VersionJson parent) {
        VersionJson out = new VersionJson();

        out.id = child.id;
        out.type = child.type != null ? child.type : parent.type;
        out.mainClass = child.mainClass != null ? child.mainClass : parent.mainClass;
        out.inheritsFrom = null;

        out.assets = parent.assets;
        out.assetIndex = parent.assetIndex;
        out.downloads = parent.downloads;
        out.logging = parent.logging != null ? parent.logging : child.logging;
        // clientVersion 指向「真正放着 client jar 的原版版本 id」：Mojang 的原版 JSON 里没有
        // 这个字段，以前直接取 parent.clientVersion 会得到 null，导致合并后的加载器版本
        // 启动时 locateClientJar 只能去找 versions/<加载器 id>/<加载器 id>.jar（不存在），
        // 皮肤模块也拿不到 MC 版本号。这里按 parent.clientVersion → child.clientVersion →
        // parent.id 的顺序回退。
        String clientVersion = parent.clientVersion;
        if (clientVersion == null || clientVersion.isBlank()) {
            clientVersion = child.clientVersion;
        }
        if (clientVersion == null || clientVersion.isBlank()) {
            clientVersion = parent.id;
        }
        out.clientVersion = clientVersion;
        out.releaseTime = parent.releaseTime;
        out.time = parent.time != null ? parent.time : child.time;
        out.minimumLauncherVersion = Math.max(child.minimumLauncherVersion, parent.minimumLauncherVersion);

        // Java 版本：取两边的较大值，避免加载器要求更高 Java 时被父版本压低
        out.javaVersion = pickHigherJava(child.javaVersion, parent.javaVersion);

        out.libraries = mergeLibraries(child.libraries, parent.libraries);

        VersionJson.Arguments merged = new VersionJson.Arguments();
        merged.game = concat(argOf(parent, true), argOf(child, true));
        merged.jvm = concat(argOf(child, false), argOf(parent, false));
        merged.defaultUserJvm = pickDefaultUserJvm(child, parent);
        out.arguments = merged;

        // 老版本（1.12.2 及更早）没有 arguments，启动参数在 minecraftArguments 字符串里：
        // 子版本没覆盖时继承父版本的。
        out.minecraftArguments = child.minecraftArguments != null && !child.minecraftArguments.isBlank()
                ? child.minecraftArguments : parent.minecraftArguments;

        return out;
    }

    private static VersionJson.JavaVersionInfo pickHigherJava(VersionJson.JavaVersionInfo a,
                                                              VersionJson.JavaVersionInfo b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.majorVersion >= b.majorVersion ? a : b;
    }

    private static List<JsonElement> argOf(VersionJson v, boolean game) {
        if (v == null || v.arguments == null) {
            return null;
        }
        return game ? v.arguments.game : v.arguments.jvm;
    }

    private static List<JsonElement> pickDefaultUserJvm(VersionJson child, VersionJson parent) {
        if (child.arguments != null && child.arguments.defaultUserJvm != null) {
            return child.arguments.defaultUserJvm;
        }
        if (parent.arguments != null) {
            return parent.arguments.defaultUserJvm;
        }
        return null;
    }

    private static List<JsonElement> concat(List<JsonElement> a, List<JsonElement> b) {
        List<JsonElement> out = new ArrayList<>();
        if (a != null) {
            out.addAll(a);
        }
        if (b != null) {
            out.addAll(b);
        }
        return out;
    }

    private static List<com.yjx.launcher.model.Library> mergeLibraries(
            List<com.yjx.launcher.model.Library> child,
            List<com.yjx.launcher.model.Library> parent) {
        Map<String, com.yjx.launcher.model.Library> byName = new LinkedHashMap<>();
        if (child != null) {
            for (var lib : child) {
                byName.put(keyOf(lib), lib);
            }
        }
        if (parent != null) {
            for (var lib : parent) {
                // 子版本已有的同名库优先（加载器通常覆盖 lwjgl / asm 等版本）
                byName.putIfAbsent(keyOf(lib), lib);
            }
        }
        return new ArrayList<>(byName.values());
    }

    // ===== client jar 归属（旧版已合并 JSON 没有 clientVersion 的迁移兜底） =====

    /**
     * 旧版启动器落盘的「已合并」加载器 / 整合包 JSON（{@code inheritsFrom=null}）没有
     * {@code clientVersion} 字段，也没有自己目录下的 client jar，导致启动时找不到该用
     * 哪个原版 jar。这里按 {@code downloads.client.sha1} 在 {@code versions/<id>/<id>.jar}
     * 里找到真正的归属版本，回填到内存 json 并原子写回版本 JSON（只加 clientVersion，
     * 原文件里的其它字段原样保留）。
     *
     * <p>找不到或写回失败不抛异常（只影响持久化，下次再试），不会阻断启动。</p>
     *
     * @return 找到的归属版本 id；没找到返回 json 里原来的 clientVersion（可能为 null）
     */
    public static String backfillClientVersion(LauncherPaths paths, String versionId, VersionJson json) {
        if (paths == null || versionId == null || json == null) {
            return json == null ? null : json.clientVersion;
        }
        // 原始未合并 profile（inheritsFrom != null）交给 merge 处理，merge 会带上
        // clientVersion；不动磁盘上的原始 profile，避免改变 Profile 的原始语义。
        if (json.inheritsFrom != null) {
            return json.clientVersion;
        }
        // 自己目录里已有 <id>.jar：clientVersion 对定位 jar 没影响，不做额外扫盘/改写
        if (Files.isRegularFile(paths.versionJar(versionId))) {
            return json.clientVersion;
        }
        String current = json.clientVersion;
        if (current != null && !current.isBlank() && !current.equals(versionId)
                && Files.isRegularFile(paths.versionJar(current))) {
            return current;
        }
        String sha1 = clientSha1(json);
        if (sha1 == null) {
            return json.clientVersion;
        }
        String owner = findBySha1(paths, versionId, sha1, clientSize(json));
        if (owner == null) {
            return json.clientVersion;
        }
        json.clientVersion = owner;
        persistClientVersion(paths.versionJson(versionId), owner);
        return owner;
    }

    /**
     * 定位该版本实际使用的 client jar：优先自身目录，其次 clientVersion 指向的版本；
     * 旧版合并 JSON 缺 clientVersion / 指向失效时，按 downloads.client.sha1 在其它
     * 版本目录里找（并在内存回填、尽量持久化）。
     */
    public static Path locateClientJar(LauncherPaths paths, String versionId, VersionJson json) {
        Path own = paths.versionJar(versionId);
        if (Files.isRegularFile(own)) {
            return own;
        }
        String owner = json == null ? null : json.clientVersion;
        if (owner != null && !owner.isBlank() && !owner.equals(versionId)) {
            Path target = paths.versionJar(owner);
            if (Files.isRegularFile(target)) {
                return target;
            }
        }
        if (json == null) {
            return own;
        }
        String sha1 = clientSha1(json);
        if (sha1 == null) {
            return own;
        }
        String found = findBySha1(paths, versionId, sha1, clientSize(json));
        if (found == null) {
            return own;
        }
        boolean changed = json.clientVersion == null || !found.equals(json.clientVersion);
        json.clientVersion = found;
        if (changed) {
            persistClientVersion(paths.versionJson(versionId), found);
        }
        return paths.versionJar(found);
    }

    private static String clientSha1(VersionJson json) {
        if (json == null || json.downloads == null || json.downloads.client == null) {
            return null;
        }
        String sha1 = json.downloads.client.sha1;
        if (sha1 == null || sha1.isBlank()) {
            return null;
        }
        return sha1.trim();
    }

    private static long clientSize(VersionJson json) {
        if (json == null || json.downloads == null || json.downloads.client == null) {
            return -1;
        }
        return json.downloads.client.size;
    }

    /** 在 versions/ 下找「目录名 == jar 文件名」且大小、SHA1 匹配的 client jar。 */
    private static String findBySha1(LauncherPaths paths, String excludeVersionId, String sha1, long size) {
        Path versionsDir = paths.versions();
        if (!Files.isDirectory(versionsDir)) {
            return null;
        }
        try (Stream<Path> dirs = Files.list(versionsDir)) {
            for (Path dir : (Iterable<Path>) dirs::iterator) {
                if (!Files.isDirectory(dir)) {
                    continue;
                }
                String id = dir.getFileName().toString();
                if (id.equals(excludeVersionId)) {
                    continue;
                }
                Path jar = dir.resolve(id + ".jar");
                if (!Files.isRegularFile(jar)) {
                    continue;
                }
                // 只认真正的原版版本目录：旧启动器给加载器/整合包目录也复制过一份同名
                // client jar（sha1 一样），不能把加载器目录当成 client jar 的归属，
                // 否则会把 clientVersion 写成加载器 id（皮肤版本判断跟着出错）。
                if (!isGenuineClientDir(dir, id)) {
                    continue;
                }
                try {
                    if (size > 0 && Files.size(jar) != size) {
                        continue;
                    }
                    if (sha1.equalsIgnoreCase(Downloader.sha1Of(jar))) {
                        return id;
                    }
                } catch (IOException ignored) {
                    // 单个候选读不了就跳过，继续找别的版本
                }
            }
        } catch (IOException ignored) {
            // 目录读不了当作没找到（运行期仍有 locate 的返回值兜底）
        }
        return null;
    }

    /** 目录里的版本 JSON 是否是原版（mainClass 为原版主类、没有继承/合并标记）。 */
    private static boolean isGenuineClientDir(Path dir, String id) {
        Path jsonPath = dir.resolve(id + ".json");
        if (!Files.isRegularFile(jsonPath)) {
            return false;
        }
        try {
            JsonElement parsed = JsonParser.parseString(Files.readString(jsonPath, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) {
                return false;
            }
            JsonObject obj = parsed.getAsJsonObject();
            JsonElement main = obj.get("mainClass");
            String mainClass = main != null && main.isJsonPrimitive() ? main.getAsString() : "";
            if (!"net.minecraft.client.main.Main".equals(mainClass)
                    && !"net.minecraft.client.Main".equals(mainClass)) {
                return false;
            }
            JsonElement inherits = obj.get("inheritsFrom");
            if (inherits != null && !inherits.isJsonNull()
                    && !(inherits.isJsonPrimitive() && inherits.getAsString().isBlank())) {
                return false;
            }
            JsonElement clientVersion = obj.get("clientVersion");
            if (clientVersion != null && clientVersion.isJsonPrimitive()
                    && !clientVersion.getAsString().isBlank()) {
                return false;
            }
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * 只把 clientVersion 写回原始版本 JSON：用 JsonObject 读写，保留模型里没声明的字段
     * （complianceLevel、未知扩展字段等），不会因为 Gson 反序列化再序列化而丢数据。
     */
    private static void persistClientVersion(Path jsonPath, String owner) {
        try {
            if (!Files.isRegularFile(jsonPath)) {
                return;
            }
            JsonElement parsed = JsonParser.parseString(Files.readString(jsonPath, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) {
                return;
            }
            JsonObject obj = parsed.getAsJsonObject();
            JsonElement existing = obj.get("clientVersion");
            if (existing != null && existing.isJsonPrimitive() && owner.equals(existing.getAsString())) {
                return;
            }
            obj.addProperty("clientVersion", owner);
            String text = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(obj);
            com.yjx.launcher.util.AtomicFile.writeString(jsonPath, text);
        } catch (IOException | RuntimeException e) {
            System.err.println("[version] 回填 clientVersion 失败（不影响启动）: " + jsonPath
                    + " (" + e.getMessage() + ")");
        }
    }

    /**
     * 去重 key：group:artifact:classifier。
     * 必须带上 classifier —— 否则 org.lwjgl:lwjgl:3.3.1 和
     * org.lwjgl:lwjgl:3.3.1:natives-windows 会被误判为同一个库，
     * 导致合并后 natives 全被吃掉，启动时报 LWJGL 加载本地库失败。
     */
    private static String keyOf(com.yjx.launcher.model.Library lib) {
        String name = lib.name == null ? "" : lib.name;
        // name 形如 group:artifact:version[:classifier]
        String[] parts = name.split(":");
        if (parts.length >= 4) {
            return parts[0] + ":" + parts[1] + ":" + parts[3];
        }
        if (parts.length >= 2) {
            return parts[0] + ":" + parts[1] + ":";
        }
        return name;
    }
}
