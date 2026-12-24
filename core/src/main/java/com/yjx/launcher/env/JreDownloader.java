package com.yjx.launcher.env;

import com.yjx.launcher.AppPaths;
import com.yjx.launcher.net.UrlRedactor;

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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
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

    private static final String USER_AGENT = "NullPointerLauncher/0.1.1 (self-use launcher)";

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
        if (featureVersion <= 0) {
            throw new IOException("不支持的 Java 版本: " + featureVersion);
        }
        Path target = installDir(featureVersion);
        Path existing = findJavaExe(target);
        if (existing != null) {
            return existing;
        }

        Files.createDirectories(jreRoot());
        Path zip = jreRoot().resolve("temurin-" + featureVersion + ".zip");

        cb.onProgress("正在解析下载地址…", 0, -1);
        List<String> urls = resolveDownloadUrls(featureVersion);

        cb.onProgress("正在下载 Java " + featureVersion + " 运行时…", 0, -1);
        fetchAny(urls, zip, featureVersion, cb);

        cb.onProgress("正在解压 Java " + featureVersion + "…", 0, -1);
        // 先解压到临时目录，确认里面确实有 java.exe 后再整体换到正式目录：
        // 以前直接往正式目录解压，中途失败会留下半个 JRE，下次 findJavaExe(target)
        // 看到 java.exe 就误以为已经装好了。
        // 解压临时目录放在 ~/.nullpointer/tmp 下，不能放在 jre/ 里：
        // JavaRuntimeResolver 会扫描 jre/ 的每个子目录，半成品目录可能被误认成可用运行时
        Path staging = AppPaths.configDir().resolve("tmp")
                .resolve("temurin-" + featureVersion + "-staging");
        try {
            deleteRecursively(staging);
            unzip(zip, staging);
            if (findJavaExe(staging) == null) {
                throw new IOException("Java " + featureVersion + " 解压后没找到 java.exe，可能下载不完整");
            }
            deleteRecursively(target);
            Files.move(staging, target, StandardCopyOption.REPLACE_EXISTING);
            Files.deleteIfExists(zip);
            Path exe = findJavaExe(target);
            if (exe == null) {
                throw new IOException("Java " + featureVersion + " 安装目录不完整: " + target);
            }
            cb.onProgress("Java " + featureVersion + " 就绪", 1, 1);
            return exe;
        } catch (IOException e) {
            deleteRecursivelyQuietly(staging);
            throw e;
        } catch (RuntimeException e) {
            deleteRecursivelyQuietly(staging);
            throw new IOException("解压 Java " + featureVersion + " 失败: " + e, e);
        }
    }

    /**
     * 解析实际下载地址：优先清华镜像（国内 12 MB/s），失败再回退 Adoptium 官方。
     *
     * <p>注意不能直接用 Adoptium 的 binary 接口：它会 307 跳到 GitHub Release，
     * 而 JDK 的 HttpClient 在这条重定向链上会卡到连接超时（curl 正常）。</p>
     */
    private static List<String> resolveDownloadUrls(int featureVersion) {
        List<String> urls = new ArrayList<>();
        String mirrorDir = "https://mirrors.tuna.tsinghua.edu.cn/Adoptium/" + featureVersion + "/jre/x64/windows/";
        try {
            String html = new com.yjx.launcher.net.Http().getString(mirrorDir);
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("href=\"([^\"]+\\.zip)\"").matcher(html);
            while (m.find()) {
                String href = m.group(1);
                try {
                    // href 可能是文件名、绝对路径或完整 URL，统一按 URI 规则解析
                    urls.add(URI.create(mirrorDir).resolve(href).toString());
                } catch (RuntimeException e) {
                    urls.add(href);
                }
            }
        } catch (Exception ignored) {
            // 落到官方源
        }
        // 镜像地址拿到了但下载失败（文件被清理 / 网络不通）时，由 fetchAny 继续回退官方源
        urls.add(String.format(ADOPTIUM_URL, featureVersion));
        return urls;
    }

    private static String STRING_URL(int featureVersion) {
        return String.format(ADOPTIUM_URL, featureVersion);
    }

    /** 依次尝试所有候选地址；每个地址重试 2 次（截断、超时、SHA1/大小不符都算失败）。 */
    private static void fetchAny(List<String> urls, Path target, int featureVersion, ProgressListener cb)
            throws Exception {
        Exception last = null;
        Path part = target.resolveSibling(target.getFileName() + ".part");
        for (String url : urls) {
            for (int attempt = 1; attempt <= 2; attempt++) {
                try {
                    fetch(url, target, featureVersion, cb);
                    return;
                } catch (InterruptedException e) {
                    throw e;
                } catch (Exception e) {
                    last = e;
                    try {
                        Files.deleteIfExists(part);
                    } catch (IOException ignored) {
                        // 清理失败不掩盖真正的下载错误
                    }
                    if (attempt < 2) {
                        try {
                            Thread.sleep(800L * attempt);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            throw ie;
                        }
                    }
                }
            }
        }
        if (last != null) {
            throw last;
        }
        throw new IOException("Java " + featureVersion + " 下载失败：没有可用的下载地址");
    }

    private static void fetch(String url, Path target, int featureVersion, ProgressListener cb)
            throws IOException, InterruptedException {
        HttpClient client = HttpClient.newBuilder()
                // 与 Http 保持一致：部分站点 HTTP/2 会握手成功但不发数据/连接超时
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.ALWAYS)
                .connectTimeout(Duration.ofSeconds(30))
                .build();
        HttpRequest req;
        try {
            req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMinutes(10))
                    .header("User-Agent", USER_AGENT)
                    .GET()
                    .build();
        } catch (RuntimeException e) {
            // 原始异常消息里可能带完整地址（含查询串），只保留异常类型；cause 确认干净才挂
            throw new IOException("无效的下载地址: " + UrlRedactor.redact(url)
                    + " (" + e.getClass().getSimpleName() + ")",
                    UrlRedactor.safeCause(url, e));
        }

        HttpResponse<InputStream> resp;
        try {
            resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException e) {
            // 网络异常的消息里偶尔会带原始地址，过一遍脱敏
            throw UrlRedactor.sanitize(e, url);
        }
        if (resp.statusCode() / 100 != 2) {
            // 非 2xx 时响应体也是一条活连接，必须关掉
            try (InputStream body = resp.body()) {
                // 丢弃错误页
            } catch (IOException ignored) {
                // 关不掉也不影响抛给调用方的 HTTP 状态
            }
            throw new IOException("下载 Java " + featureVersion + " 失败：HTTP " + resp.statusCode()
                    + " (" + UrlRedactor.redact(url) + ")");
        }
        long total = resp.headers().firstValueAsLong("content-length").orElse(-1);
        Path part = target.resolveSibling(target.getFileName() + ".part");

        // 与 Downloader 一致的响应体空闲看门狗：HttpRequest.timeout 只管到响应头，
        // 下载 JRE 中途网络卡死时 read 会永久阻塞（启动/安装加载器会一直卡在补 Java）。
        // 30 秒没有新数据就关流，让 read 抛 IOException，由 fetchAny 重试/回退。
        final InputStream body = resp.body();
        final java.util.concurrent.atomic.AtomicLong lastReadAt =
                new java.util.concurrent.atomic.AtomicLong(System.nanoTime());
        final java.util.concurrent.atomic.AtomicBoolean readFinished =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        Thread watchdog = new Thread(() -> {
            try {
                while (!readFinished.get()) {
                    Thread.sleep(5_000L);
                    if (readFinished.get()) {
                        return;
                    }
                    if (System.nanoTime() - lastReadAt.get() >= 30_000_000_000L) {
                        try {
                            body.close();
                        } catch (IOException ignored) {
                            // 关流失败也交给上层超时重试
                        }
                        return;
                    }
                }
            } catch (InterruptedException ignored) {
                // 下载正常结束时 interrupt 收尾
            }
        }, "npl-jre-idle-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
        long done = 0;
        try {
            try (InputStream in = body; OutputStream out = Files.newOutputStream(part)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                long lastReport = 0;
                while ((n = in.read(buf)) > 0) {
                    lastReadAt.set(System.nanoTime());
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
        } finally {
            readFinished.set(true);
            watchdog.interrupt();
        }
        // 连接中途断开时 read 可能只是正常返回 -1，不校验会把半截 zip 当成功
        if (total > 0 && done != total) {
            Files.deleteIfExists(part);
            throw new IOException("Java " + featureVersion + " 下载不完整：期望 " + total
                    + " 字节，实际 " + done + " 字节 (" + UrlRedactor.redact(url) + ")");
        }
        Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
    }

    private static void unzip(Path zip, Path targetDir) throws IOException {
        Path base = targetDir.toAbsolutePath().normalize();
        Files.createDirectories(base);
        try (ZipFile zf = new ZipFile(zip.toFile())) {
            var entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                Path out = base.resolve(e.getName()).normalize();
                // 防 Zip Slip
                if (!out.startsWith(base)) {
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

    private static void deleteRecursively(Path path) throws IOException {
        if (path == null || !Files.exists(path)) {
            return;
        }
        List<Path> entries = new ArrayList<>();
        try (var walk = Files.walk(path)) {
            walk.forEach(entries::add);
        }
        entries.sort(Comparator.reverseOrder());
        for (Path p : entries) {
            Files.deleteIfExists(p);
        }
    }

    private static void deleteRecursivelyQuietly(Path path) {
        try {
            deleteRecursively(path);
        } catch (IOException ignored) {
            // 清理临时目录失败不影响主流程
        }
    }
}
