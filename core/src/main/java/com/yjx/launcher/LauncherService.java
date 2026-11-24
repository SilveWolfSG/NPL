package com.yjx.launcher;

import com.yjx.launcher.install.Installer;
import com.yjx.launcher.launch.LaunchBuilder;
import com.yjx.launcher.env.JavaRuntimeResolver;
import com.yjx.launcher.loader.LoaderService;
import com.yjx.launcher.loader.LoaderType;
import com.yjx.launcher.loader.LoaderVersion;
import com.yjx.launcher.model.VersionJson;
import com.yjx.launcher.model.VersionManifest;
import com.yjx.launcher.net.Http;
import com.yjx.launcher.net.MojangSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 给 UI / CLI 共用的门面：列版本、判断已安装、安装、启动。
 * 所有方法都是阻塞调用，UI 侧请放到后台线程执行。
 */
public final class LauncherService implements AutoCloseable {

    /** 版本列表条目。 */
    public record VersionEntry(String id,
                               String type,
                               String releaseTime,
                               boolean latestRelease,
                               boolean latestSnapshot,
                               boolean installed) {
    }

    /** 进度回调。 */
    public interface Listener {        void onStage(String stage, String detail);

        void onProgress(int done, int total, String current);
    }

    private static final Listener NOOP = new Listener() {
        @Override
        public void onStage(String stage, String detail) {
        }

        @Override
        public void onProgress(int done, int total, String current) {
        }
    };

    private final LauncherPaths paths;
    private final Http http;
    private final MojangSource source;
    private final LoaderService loaderService;

    public LauncherService(Path root) {
        this.paths = new LauncherPaths(root);
        this.http = new Http();
        this.source = new MojangSource(http);
        this.loaderService = new LoaderService(http);
    }

    public LauncherPaths paths() {
        return paths;
    }

    /** 拉取官方版本清单并附带本地是否已安装标记。 */
    public List<VersionEntry> listVersions() throws IOException {
        VersionManifest manifest = source.fetchManifest();
        String latestRelease = manifest.latest == null ? null : manifest.latest.release;
        String latestSnapshot = manifest.latest == null ? null : manifest.latest.snapshot;

        List<VersionEntry> out = new ArrayList<>();
        if (manifest.versions == null) {
            return out;
        }
        for (VersionManifest.Entry e : manifest.versions) {
            out.add(new VersionEntry(e.id, e.type, e.releaseTime,
                    e.id.equals(latestRelease),
                    e.id.equals(latestSnapshot),
                    isInstalled(e.id)));
        }
        return out;
    }

    /** 只要本地已安装的版本 id。 */
    public List<String> installedVersions() throws IOException {
        if (!Files.isDirectory(paths.versions())) {
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        try (var stream = Files.list(paths.versions())) {
            stream.filter(Files::isDirectory).forEach(dir -> {
                String name = dir.getFileName().toString();
                if (Files.isRegularFile(paths.versionJson(name))) {
                    ids.add(name);
                }
            });
        }
        return ids;
    }

    public boolean isInstalled(String versionId) {
        return Files.isRegularFile(paths.versionJson(versionId));
    }

    /** 安装（下载）指定版本；本地已有该版本（含加载器版本）时直接走本地 JSON。 */
    public Installer.Installed install(String versionId, Listener listener) throws Exception {
        Listener cb = listener == null ? NOOP : listener;
        try (Installer installer = new Installer(paths)) {
            Installer.Listener adapter = new Installer.Listener() {
                @Override
                public void onStage(String stage, String detail) {
                    cb.onStage(stage, detail);
                }

                @Override
                public void onProgress(int done, int total, String current) {
                    cb.onProgress(done, total, current);
                }
            };
            if (isInstalled(versionId)) {
                return installer.installLocal(versionId, adapter);
            }
            return installer.install(versionId, adapter);
        }
    }

    /** 已安装版本。loaderType 为 null 表示原版。 */
    public record InstalledVersion(String id,
                                   String mcVersion,
                                   LoaderType loaderType,
                                   String loaderVersion) {
        public boolean isVanilla() {
            return loaderType == null;
        }

        public String displayName() {
            return isVanilla() ? mcVersion : mcVersion + " · " + loaderType.displayName() + " " + loaderVersion;
        }
    }

    /** 某个 MC 版本下可选的加载器版本（已按推荐优先排序）。 */
    public List<LoaderVersion> listLoaderVersions(LoaderType type, String mcVersion) throws IOException {
        return loaderService.listVersions(type, mcVersion);
    }

    /**
     * 安装加载器：先确保原版已装，再拉加载器 profile 与本版本合并安装。
     *
     * @return 新的本地版本 id，例如 1.20.1-fabric-0.15.11
     */
    public String installLoader(LoaderType type, String mcVersion, String loaderVersion, Listener listener)
            throws Exception {
        Listener cb = listener == null ? NOOP : listener;

        if (!isInstalled(mcVersion)) {
            cb.onStage("base", "先安装原版 " + mcVersion);
            install(mcVersion, cb);
        }

        cb.onStage("loader", "获取 " + type.displayName() + " " + loaderVersion + " 安装清单");
        VersionJson child = loaderService.fetchProfile(type, mcVersion, loaderVersion);
        String newId = child.id;

        Path jsonPath = paths.versionJson(newId);
        Files.createDirectories(jsonPath.getParent());
        Files.writeString(jsonPath, source.gson().toJson(child), java.nio.charset.StandardCharsets.UTF_8);

        try (Installer installer = new Installer(paths)) {
            installer.installLocal(newId, new Installer.Listener() {
                @Override
                public void onStage(String stage, String detail) {
                    cb.onStage(stage, detail);
                }

                @Override
                public void onProgress(int done, int total, String current) {
                    cb.onProgress(done, total, current);
                }
            });
        }
        return newId;
    }

    /** 已安装版本详情（含加载器归属），供 UI 折叠分组与打标签。 */
    public List<InstalledVersion> installedVersionDetails() throws IOException {
        List<InstalledVersion> out = new ArrayList<>();
        for (String id : installedVersions()) {
            out.add(parseInstalled(id));
        }
        out.sort((a, b) -> b.id().compareTo(a.id()));
        return out;
    }

    /**
     * PCL / HMCL 的版本目录命名：1.20.1-Fabric 0.15.11 / 26.3-Fabric 0.20.1 / 1.20.1-Forge 47.3.0
     */
    private static final java.util.regex.Pattern PCL_STYLE_ID =
            java.util.regex.Pattern.compile(
                    "^(.+?)-\\s*(Fabric|Forge|NeoForge|OptiFine|Quilt)\\s*[- ]?(.+)$",
                    java.util.regex.Pattern.CASE_INSENSITIVE);

    private static InstalledVersion parseInstalled(String id) {
        // 本启动器自己的格式：1.20.1-fabric-0.15.11
        for (LoaderType t : LoaderType.values()) {
            String marker = "-" + t.idPrefix() + "-";
            int idx = id.indexOf(marker);
            if (idx > 0) {
                return new InstalledVersion(id, id.substring(0, idx), t, id.substring(idx + marker.length()));
            }
        }
        // 其他启动器常见的格式：1.20.1-Fabric 0.15.11
        var m = PCL_STYLE_ID.matcher(id);
        if (m.matches()) {
            String loaderName = m.group(2);
            LoaderType type = null;
            for (LoaderType t : LoaderType.values()) {
                if (t.name().equalsIgnoreCase(loaderName)) {
                    type = t;
                    break;
                }
            }
            if (type != null) {
                return new InstalledVersion(id, m.group(1).trim(), type, m.group(3).trim());
            }
            // Quilt / OptiFine 之类暂不归入已知类型，按原版展示但不丢名字
        }
        return new InstalledVersion(id, id, null, null);
    }

    /**
     * 启动游戏：按版本 JSON 声明的 javaVersion.majorVersion 自动挑选合适的 JRE。
     * 找不到满足要求的运行时会抛 IOException，调用方应把消息展示给用户。
     */
    public Process launch(Installer.Installed installed, String username, int maxMemoryMb) throws IOException {
        int required = installed.version().javaVersion == null
                ? -1
                : installed.version().javaVersion.majorVersion;

        JavaRuntimeResolver.JavaRuntime runtime = JavaRuntimeResolver.select(required);
        if (runtime == null) {
            String available = availableRuntimes().stream()
                    .map(r -> "Java " + r.majorVersion())
                    .reduce((a, b) -> a + ", " + b)
                    .orElse("无");
            throw new IOException("该版本需要 Java " + required
                    + "，但本机只找到: " + available + "。请安装对应版本的 Java，"
                    + "或用 -Dylauncher.javaDirs=<JRE目录> 指定");
        }

        LaunchBuilder builder = new LaunchBuilder(paths);
        String javaPath = runtime.javaExe().toString();
        List<String> command = builder.buildCommand(installed,
                LaunchBuilder.OfflineAccount.of(username),
                new LaunchBuilder.LaunchOptions(javaPath, maxMemoryMb, 854, 480, "YLauncher", ""));
        return builder.launch(command, paths.root());
    }

    /** 本机可用的 Java 运行时（供 UI 展示 / 诊断）。 */
    public List<JavaRuntimeResolver.JavaRuntime> availableRuntimes() {
        return JavaRuntimeResolver.scan();
    }

    /** 该版本要求的最低 Java 大版本；-1 表示未知。 */
    public static int requiredJavaOf(Installer.Installed installed) {
        return installed.version().javaVersion == null ? -1 : installed.version().javaVersion.majorVersion;
    }

    /** 该版本 JSON 声明的 Java 大版本（决定用哪个 JRE；当前环境未必满足）。 */
    public int requiredJavaMajor(String versionId) throws IOException {
        Path jsonPath = paths.versionJson(versionId);
        if (!Files.isRegularFile(jsonPath)) {
            return -1;
        }
        VersionJson json = source.gson().fromJson(Files.readString(jsonPath), VersionJson.class);
        return json.javaVersion == null ? -1 : json.javaVersion.majorVersion;
    }

    @Override
    public void close() {
        // HttpClient 无需显式关闭
    }
}
