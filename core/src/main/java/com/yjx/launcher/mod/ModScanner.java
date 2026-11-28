package com.yjx.launcher.mod;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * mods 目录扫描：读每个 jar 的元数据（Fabric 的 {@code fabric.mod.json}、
 * Forge/NeoForge 的 {@code META-INF/mods.toml}），并支持启用 / 禁用 / 删除。
 *
 * <p>禁用用改扩展名的方式（{@code x.jar → x.jar.disabled}）：Fabric / Forge 都只加载
 * {@code .jar}，改后缀后游戏不会加载它，但文件还在，随时能启用回来。</p>
 *
 * <p>用途：① 「版本设置 → Mod 管理」列表；② mod 详情里判断前置是否已安装。</p>
 */
public final class ModScanner {

    /** 禁用后缀。 */
    public static final String DISABLED_SUFFIX = ".disabled";

    /** 一个已安装的 mod。{@code modId} 等元数据读不到时为 null（坏 jar / 非标准结构）。 */
    public record ModInfo(Path path,
                          String fileName,
                          String modId,
                          String name,
                          String version,
                          String loader,
                          boolean enabled,
                          byte[] icon) {

        /** 展示名：优先 mod 的 name，缺省用文件名。 */
        public String displayName() {
            return name == null || name.isBlank() ? fileName : name;
        }
    }

    private static final Pattern MOD_ID = Pattern.compile("modId\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern DISPLAY_NAME = Pattern.compile("displayName\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern TOML_VERSION = Pattern.compile("version\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern LOGO_FILE = Pattern.compile("logoFile\\s*=\\s*\"([^\"]+)\"");

    /** 进程内扫描缓存：目录 mtime + 文件数变化时才重扫（新装/删 mod 会触发）。 */
    private static final java.util.Map<String, CacheEntry> CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    private record CacheEntry(long dirMtime, int fileCount, List<ModInfo> mods) {
    }

    private ModScanner() {
    }

    /** 扫描 mods 目录（不存在的目录返回空列表）。 */
    public static List<ModInfo> scan(Path modsDir) {
        if (modsDir == null || !Files.isDirectory(modsDir)) {
            return List.of();
        }
        List<ModInfo> out = new ArrayList<>();
        try (Stream<Path> files = Files.list(modsDir)) {
            files.filter(Files::isRegularFile)
                    .filter(path -> isModFile(path.getFileName().toString()))
                    .sorted((a, b) -> a.getFileName().toString()
                            .compareToIgnoreCase(b.getFileName().toString()))
                    .forEach(path -> out.add(read(path)));
        } catch (IOException ignored) {
            // 目录读不了就当没有 mod
        }
        return out;
    }

    /**
     * 带缓存的扫描：同一会话里重复打开 Mod 管理不再读 zip。
     *
     * <p>缓存键是「目录 mtime + 文件数」：装新 mod、删 mod、改扩展名都会让目录 mtime 变，
     * 自动重扫；只有内容被原地覆盖（文件名不变）时才可能命中旧缓存，这种情况极少见。</p>
     */
    public static List<ModInfo> scanCached(Path modsDir) {
        if (modsDir == null || !Files.isDirectory(modsDir)) {
            return List.of();
        }
        try {
            String key = modsDir.toAbsolutePath().normalize().toString();
            long mtime = Files.getLastModifiedTime(modsDir).toMillis();
            int count = countModFiles(modsDir);
            CacheEntry cached = CACHE.get(key);
            if (cached != null && cached.dirMtime() == mtime && cached.fileCount() == count) {
                return cached.mods();
            }
            List<ModInfo> mods = scan(modsDir);
            CACHE.put(key, new CacheEntry(mtime, count, mods));
            return mods;
        } catch (IOException e) {
            return scan(modsDir);
        }
    }

    /** 手动失效缓存（禁用/启用/删除后调用，保证下次重扫）。 */
    public static void invalidateCache(Path modsDir) {
        if (modsDir != null) {
            CACHE.remove(modsDir.toAbsolutePath().normalize().toString());
        }
    }

    private static int countModFiles(Path modsDir) throws IOException {
        try (Stream<Path> files = Files.list(modsDir)) {
            return (int) files.filter(Files::isRegularFile)
                    .filter(path -> isModFile(path.getFileName().toString()))
                    .count();
        }
    }

    /** 已启用的 mod id 集合（依赖已装检测用；禁用和坏文件不算）。 */
    public static Set<String> enabledModIds(Path modsDir) {
        Set<String> ids = new LinkedHashSet<>();
        for (ModInfo info : scanCached(modsDir)) {
            if (info.enabled() && info.modId() != null && !info.modId().isBlank()) {
                ids.add(info.modId());
            }
        }
        return ids;
    }

    /** 禁用：{@code a.jar → a.jar.disabled}。已禁用时原样返回。 */
    public static Path disable(Path jar) throws IOException {
        if (jar == null || !Files.isRegularFile(jar)) {
            throw new IOException("文件不存在：" + jar);
        }
        String name = jar.getFileName().toString();
        if (name.endsWith(DISABLED_SUFFIX)) {
            return jar;
        }
        Path target = jar.resolveSibling(name + DISABLED_SUFFIX);
        Path result = Files.move(jar, target);
        invalidateCache(jar.getParent());
        return result;
    }

    /** 启用：{@code a.jar.disabled → a.jar}。已启用时原样返回。 */
    public static Path enable(Path file) throws IOException {
        if (file == null || !Files.isRegularFile(file)) {
            throw new IOException("文件不存在：" + file);
        }
        String name = file.getFileName().toString();
        if (!name.endsWith(DISABLED_SUFFIX)) {
            return file;
        }
        Path target = file.resolveSibling(name.substring(0, name.length() - DISABLED_SUFFIX.length()));
        Path result = Files.move(file, target);
        invalidateCache(file.getParent());
        return result;
    }

    /** 删除 mod 文件（jar 或 jar.disabled）。 */
    public static void delete(Path file) throws IOException {
        if (file == null || !Files.isRegularFile(file)) {
            throw new IOException("文件不存在：" + file);
        }
        Files.delete(file);
        invalidateCache(file.getParent());
    }

    private static boolean isModFile(String fileName) {
        String lower = fileName.toLowerCase();
        return lower.endsWith(".jar") || lower.endsWith(".jar" + DISABLED_SUFFIX);
    }

    // ===== 读元数据 =====

    private static ModInfo read(Path file) {
        String fileName = file.getFileName().toString();
        boolean enabled = !fileName.endsWith(DISABLED_SUFFIX);
        String modId = null;
        String name = null;
        String version = null;
        String loader = null;
        byte[] icon = null;
        try (ZipFile zip = new ZipFile(file.toFile())) {
            ZipEntry fabric = zip.getEntry("fabric.mod.json");
            if (fabric != null) {
                JsonObject o = JsonParser.parseString(readText(zip, fabric)).getAsJsonObject();
                modId = str(o, "id");
                name = str(o, "name");
                version = str(o, "version");
                loader = "Fabric";
                icon = readFabricIcon(zip, o);
            } else {
                ZipEntry forge = zip.getEntry("META-INF/mods.toml");
                ZipEntry neoforge = zip.getEntry("META-INF/neoforge.mods.toml");
                ZipEntry toml = forge != null ? forge : neoforge;
                if (toml != null) {
                    String text = readText(zip, toml);
                    modId = firstMatch(MOD_ID, text);
                    name = firstMatch(DISPLAY_NAME, text);
                    version = firstMatch(TOML_VERSION, text);
                    loader = neoforge != null ? "NeoForge" : "Forge";
                    String logo = firstMatch(LOGO_FILE, text);
                    if (logo != null) {
                        icon = readEntryBytes(zip, logo);
                    }
                }
            }
        } catch (Exception ignored) {
            // 坏 jar / 不是 zip：按文件名展示，modId / 图标留空
        }
        // Forge 常见占位符，不是真版本号
        if (version != null && (version.contains("${") || version.isBlank())) {
            version = null;
        }
        return new ModInfo(file, fileName, modId, name, version, loader, enabled, icon);
    }

    /** Fabric 的 icon 字段：字符串路径或 {"64": path, "128": path} 对象。 */
    private static byte[] readFabricIcon(ZipFile zip, JsonObject o) {
        String path = null;
        try {
            if (o.has("icon") && !o.get("icon").isJsonNull()) {
                var element = o.get("icon");
                if (element.isJsonPrimitive()) {
                    path = element.getAsString();
                } else if (element.isJsonObject()) {
                    JsonObject obj = element.getAsJsonObject();
                    // 优先小尺寸（列表里够用，省内存）
                    for (String key : new String[]{"64", "128", "256", "48", "32"}) {
                        if (obj.has(key) && !obj.get(key).isJsonNull()) {
                            path = obj.get(key).getAsString();
                            break;
                        }
                    }
                    if (path == null) {
                        for (var entry : obj.entrySet()) {
                            path = entry.getValue().getAsString();
                            break;
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // 格式怪就放弃图标
        }
        return path == null ? null : readEntryBytes(zip, path);
    }

    /** 读 jar 内某个 entry 的字节（找不到返回 null）。 */
    private static byte[] readEntryBytes(ZipFile zip, String path) {
        try {
            ZipEntry entry = zip.getEntry(path);
            if (entry == null || entry.isDirectory()) {
                return null;
            }
            try (InputStream in = zip.getInputStream(entry)) {
                return in.readAllBytes();
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static String readText(ZipFile zip, ZipEntry entry) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String str(JsonObject o, String key) {
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) {
            return null;
        }
        String value = o.get(key).getAsString();
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String firstMatch(Pattern pattern, String text) {
        if (text == null) {
            return null;
        }
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group(1) : null;
    }
}
