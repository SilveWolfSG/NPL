package com.yjx.launcher.env;

import com.yjx.launcher.AppPaths;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 自动获取缺失的 Java 运行时。
 *
 * <p>用 Adoptium（Eclipse Temurin）的 JRE 发行版：开源、免费、一个 URL 直接拿 zip。
 * Adoptium 的 binary 接口会 307 跳到 GitHub Release，国内实测 7.6 MB/s 可用；
 * 另外准备了清华镜像作为兜底。</p>
 *
 * <p>下载后解压到 {@code ~/.nullpointer/jre/temurin-<版本>/}，
 * {@link JavaRuntimeResolver} 会把这个目录纳入扫描范围。</p>
 */
public final class JreDownloader {

    public interface ProgressListener {
        void onProgress(String stage, long done, long total);
    }

    private static final ProgressListener NOOP = (stage, done, total) -> {
    };

    /** Adoptium 官方下载地址（307 到 GitHub Release）。 */
    private static final String ADOPTIUM_URL =
            "https://api.adoptium.net/v3/binary/latest/%d/ga/windows/x64/jre/hotspot/normal/eclipse";

    private static final String USER_AGENT = "NullPointerLauncher/0.1.0 (self-use launcher)";

    private JreDownloader() {
    }

    /** 启动器自己管理的 JRE 根目录。 */
    public static Path jreRoot() {
        return AppPaths.configDir().resolve("jre");
    }

    /** 某个大版本的安装目录。 */
    public static Path installDir(int featureVersion) {
        return jreRoot().resolve("temurin-" + featureVersion);
    }

    /** 是否已经装好了某个大版本。 */
    public static boolean isInstalled(int featureVersion) {
        Path dir = installDir(featureVersion);
        if (!Files.isDirectory(dir)) {
            return false;
        }
        return findJavaExe(dir) != null;
    }

    /** 在安装目录里找 java.exe（解压后可能多一层 jdk-xx-jre）。 */
    public static Path findJavaExe(Path dir) {
        Path direct = dir.resolve("bin").resolve("java.exe");
        if (Files.isRegularFile(direct)) {
            return direct;
        }
        try (var children = Files.list(dir)) {
            for (Path sub : (Iterable<Path>) children::iterator) {
                if (Files.isDirectory(sub)) {
                    Path nested = sub.resolve("bin").resolve("java.exe");
                    if (Files.isRegularFile(nested)) {
                        return nested;
                    }
                }
            }
        } catch (IOException ignored) {
            // 目录读不了当作没找到
        }
        return null;
    }

    /**
     * 下载并解压指定大版本的 JRE。
     *
     * @return 可执行的 java.exe 路径
     */
    public static Path download(int featureVersion, ProgressListener listener) throws Exception {
        ProgressListener cb = listener == null ? NOOP : listener;
        Path target = installDir(featureVersion);
        Path existing = findJavaExe(target);
        if (existing != null) {
            return existing;
        }

        Files.createDirectories(jreRoot());
        Path zip = jreRoot().resolve("temurin-" + featureVersion + ".zip");

        cb.onProgress("正在解析下载地址…", 0, -1);
        String url = resolveDownloadUrl(featureVersion);

        cb.onProgress("正在下载 Java " + featureVersion + " 运行时…", 0, -1);
        fetch(url, zip, featureVersion, cb);

        cb.onProgress("正在解压 Java " + featureVersion + "…", 0, -1);
        unzip(zip, target);
        Files.deleteIfExists(zip);

        Path exe = findJavaExe(target);
        if (exe == null) {
            throw new IOException("Java " + featureVersion + " 解压后没找到 java.exe，可能下载不完整");
        }
        cb.onProgress("Java " + featureVersion + " 就绪", 1, 1);
        return exe;
    }

    /**
     * 解析实际下载地址：优先清华镜像（国内 12 MB/s），失败再回退 Adoptium 官方。
     *
     * <p>注意不能直接用 Adoptium 的 binary 接口：它会 307 跳到 GitHub Release，
     * 而 JDK 的 HttpClient 在这条重定向链上会卡到连接超时（curl 正常）。</p>
     */
    private static String resolveDownloadUrl(int featureVersion) {
        String mirrorDir = "https://mirrors.tuna.tsinghua.edu.cn/Adoptium/" + featureVersion + "/jre/x64/windows/";
        try {
            String html = new com.yjx.launcher.net.Http().getString(mirrorDir);
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("href=\"([^\"]+\\.zip)\"").matcher(html);
            if (m.find()) {
                return mirrorDir + m.group(1);
            }
        } catch (Exception ignored) {
            // 落到官方源
        }
        return String.format(ADOPTIUM_URL, featureVersion);
    }

    private static String STRING_URL(int featureVersion) {
        return String.format(ADOPTIUM_URL, featureVersion);
    }

    private static void fetch(String url, Path target, int featureVersion, ProgressListener cb)
            throws Exception {
        HttpClient client = HttpClient.newBuilder()
                // 与 Http 保持一致：部分站点 HTTP/2 会握手成功但不发数据/连接超时
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.ALWAYS)
                .connectTimeout(Duration.ofSeconds(30))
                .build();
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMinutes(10))
                .header("User-Agent", USER_AGENT)
                .GET()
                .build();

        HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (resp.statusCode() / 100 != 2) {
            throw new IOException("下载 Java " + featureVersion + " 失败：HTTP " + resp.statusCode());
        }
        long total = resp.headers().firstValueAsLong("content-length").orElse(-1);
        Path part = target.resolveSibling(target.getFileName() + ".part");

        try (InputStream in = resp.body(); OutputStream out = Files.newOutputStream(part)) {
            byte[] buf = new byte[64 * 1024];
            long done = 0;
            int n;
            long lastReport = 0;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                done += n;
                long now = System.currentTimeMillis();
                if (now - lastReport > 300) {
                    lastReport = now;
                    cb.onProgress("正在下载 Java " + featureVersion + " 运行时…", done, total);
                }
            }
            cb.onProgress("正在下载 Java " + featureVersion + " 运行时…", done, total);
        }
        Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
    }

    private static void unzip(Path zip, Path targetDir) throws IOException {
        Files.createDirectories(targetDir);
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            var entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                Path out = targetDir.resolve(e.getName()).normalize();
                // 防 Zip Slip
                if (!out.startsWith(targetDir)) {
                    continue;
                }
                if (e.isDirectory()) {
                    Files.createDirectories(out);
                    continue;
                }
                Files.createDirectories(out.getParent());
                try (InputStream in = zf.getInputStream(e); OutputStream os = Files.newOutputStream(out)) {
                    in.transferTo(os);
                }
            }
        }
        // 解压后把可执行权限补上（Windows 不需要，但保留跨平台正确性）
    }
}
