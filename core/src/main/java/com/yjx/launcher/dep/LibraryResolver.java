package com.yjx.launcher.dep;

import com.yjx.launcher.LauncherPaths;
import com.yjx.launcher.env.FeatureSet;
import com.yjx.launcher.env.RuleEngine;
import com.yjx.launcher.env.SystemEnvironment;
import com.yjx.launcher.model.Library;
import com.yjx.launcher.model.VersionJson;
import com.yjx.launcher.net.DownloadSource;
import com.yjx.launcher.net.Downloader;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 把 version JSON 的 libraries 解析成：
 * 1) 需要下载的文件清单
 * 2) 启动时的 classpath（顺序与 JSON 一致，新版本 jars 在前的语义由 Mojang 保证）
 * 3) 旧版本需要的 natives 解压清单
 */
public final class LibraryResolver {

    public record NativeExtract(Downloader.Task task, List<String> excludePrefixes) {
    }

    public record Resolved(List<Downloader.Task> downloads,
                           List<Path> classpath,
                           List<NativeExtract> natives) {
    }

    private LibraryResolver() {
    }

    public static Resolved resolve(VersionJson json,
                                   LauncherPaths paths,
                                   SystemEnvironment env,
                                   FeatureSet features) {
        List<Downloader.Task> downloads = new ArrayList<>();
        List<Path> classpath = new ArrayList<>();
        List<NativeExtract> natives = new ArrayList<>();
        // version JSON 里同一坐标可能出现多次（1.16.5 / 1.18.2 的 LWJGL 先有一条只有
        // artifact 的、再来一条 artifact + natives 的）。下载任务按目标文件去重，
        // 否则两个线程会同时写同一个 .part 互相踩；classpath 也去重避免重复项。
        Set<Path> seenDownloads = new HashSet<>();
        Set<Path> seenClasspath = new HashSet<>();

        if (json.libraries == null) {
            return new Resolved(downloads, classpath, natives);
        }

        for (Library lib : json.libraries) {
            if (!RuleEngine.isAllowed(lib.rules, env, features)) {
                continue;
            }
            if (lib.name == null) {
                continue;
            }

            String nativeClassifier = pickNativeClassifier(lib, env);
            if (nativeClassifier != null) {
                // 旧版本（<=1.18）：natives 走 classifiers，需解压到 -natives 目录
                Library.Artifact art = lib.downloads != null && lib.downloads.classifiers != null
                        ? lib.downloads.classifiers.get(nativeClassifier)
                        : null;
                if (art != null && art.path != null) {
                    normalizeLegacyDependencySize(art);
                    Path dest = paths.library(art.path).normalize();
                    Downloader.Task nativeTask = libraryTask("natives " + lib.name, art, dest);
                    if (seenDownloads.add(dest)) {
                        downloads.add(nativeTask);
                    }
                    List<String> excludes = lib.extract != null && lib.extract.exclude != null
                            ? lib.extract.exclude : List.of("META-INF/");
                    natives.add(new NativeExtract(nativeTask, excludes));
                }
                // 注意不能 continue：1.13 ~ 1.18.2 的 LWJGL 等库在同一个 library 条目里
                // 同时给了 downloads.artifact（主 jar，要进 classpath）和
                // downloads.classifiers（natives，只解压）。以前命中 natives 就 continue，
                // 主 jar 既不下也不进 classpath，启动时报找不到 org.lwjgl.* 类。
                // 只有 classifiers 没有 artifact 的老库（如 1.7.10 的 lwjgl-platform）
                // 会在下面因为 art == null 自然跳过。
            }

            Library.Artifact art = lib.downloads == null ? null : lib.downloads.artifact;
            // Fabric 的 profile 只给 name + url（maven 仓库根），没有 downloads.artifact
            if ((art == null || art.path == null) && lib.name != null && lib.url != null) {
                art = fromMaven(lib.name, lib.url);
            }
            if (art == null || art.path == null) {
                continue;
            }
            normalizeLegacyDependencySize(art);
            Path dest = paths.library(art.path).normalize();
            if (art.url != null && !art.url.isBlank() && seenDownloads.add(dest)) {
                downloads.add(libraryTask(lib.name, art, dest));
            }
            if (seenClasspath.add(dest)) {
                classpath.add(dest);
            }
        }

        return new Resolved(downloads, classpath, natives);
    }

    /**
     * 依赖下载任务：{@code libraries.minecraft.net} 等原版域名按下载源重写
     * （自动模式走 BMCLAPI 的 /maven 前缀），镜像失败回退官方；Fabric 的
     * {@code maven.fabricmc.net} 不在重写规则里，原样保留、没有回退。
     * 依赖 JAR 必须非空：历史写回的 size:0 已按未知长度规范化，空缓存和空响应都会被下载器拒绝。
     */
    private static Downloader.Task libraryTask(String label, Library.Artifact art, Path dest) {
        return Downloader.Task.requiredNonEmpty(label,
                DownloadSource.rewriteForMojang(art.url),
                dest, art.sha1, art.size,
                DownloadSource.fallbackForMojang(art.url));
    }

    /**
     * 依赖 JAR 不能为空。旧版本把缺失的长度写回成了 0，这里按未知长度处理并原地规范化，
     * 安装成功后版本 JSON 会写回 -1；已知的正长度和摘要保持原样，仍由下载器校验。
     */
    private static void normalizeLegacyDependencySize(Library.Artifact art) {
        if (art.size == 0) {
            art.size = -1;
        }
    }

    /**
     * 用 maven 坐标 + 仓库根地址拼出 artifact。
     * name 形如 group:artifact:version[:classifier]
     */
    private static Library.Artifact fromMaven(String name, String repoRoot) {
        String[] parts = name.split(":");
        if (parts.length < 3) {
            return null;
        }
        String group = parts[0];
        String artifact = parts[1];
        String version = parts[2];
        String classifier = parts.length > 3 ? parts[3] : null;

        String fileName = artifact + "-" + version + (classifier == null ? "" : "-" + classifier) + ".jar";
        String path = group.replace('.', '/') + "/" + artifact + "/" + version + "/" + fileName;

        Library.Artifact a = new Library.Artifact();
        a.path = path;
        a.url = (repoRoot.endsWith("/") ? repoRoot : repoRoot + "/") + path;
        // 只有坐标和仓库地址时拿不到大小与摘要：size 保持 -1 表示未知，交给下载器按响应校验
        return a;
    }

    /**
     * 返回当前平台对应的 natives 分类器 key（如 natives-windows）；
     * 现代版本（1.19+）没有 natives 字段，返回 null 表示按普通 jar 进 classpath。
     */
    private static String pickNativeClassifier(Library lib, SystemEnvironment env) {
        if (lib.natives == null || lib.natives.isEmpty()) {
            return null;
        }
        String key = lib.natives.get(env.osName());
        if (key == null) {
            return null;
        }
        // natives 值里可能带 ${arch} 占位符
        if (key.contains("${arch}")) {
            String arch = "x86".equals(env.osArch()) ? "32" : "64";
            key = key.replace("${arch}", arch);
        }
        return key;
    }
}
