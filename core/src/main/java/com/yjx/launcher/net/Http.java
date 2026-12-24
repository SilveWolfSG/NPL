package com.yjx.launcher.net;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 统一的 HTTP 入口，负责 UA、强制 HTTP/1.1、硬超时与重试。 */
public final class Http {

    private static final String USER_AGENT = "NullPointerLauncher/0.1.1 (self-use launcher)";

    /** 单次请求硬超时（秒）。用 orTimeout 保证底层卡死时也能返回。 */
    private static final long REQUEST_TIMEOUT_SECONDS = 45;

    private final HttpClient client;
    private final long requestTimeoutSeconds;

    public Http() {
        this(REQUEST_TIMEOUT_SECONDS);
    }

    /** 包内可见：测试里用较短超时覆盖超时分支，生产默认始终是 45 秒。 */
    Http(long requestTimeoutSeconds) {
        this.requestTimeoutSeconds = requestTimeoutSeconds;
        this.client = HttpClient.newBuilder()
                // 强制 HTTP/1.1：libraries.minecraft.net 走 HTTP/2 时会协商成功但不发数据，
                // 表现为 .part 恒为 0 字节、无超时地挂起。curl 能下正是因为走了 1.1。
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    public HttpClient raw() {
        return client;
    }

    public byte[] getBytes(String url) throws IOException {
        HttpResponse<byte[]> resp = sendWithRetry(url);
        if (resp.statusCode() / 100 != 2) {
            // 错误提示只展示脱敏后的地址，查询串里的签名 / token 不进日志
            throw new IOException("HTTP " + resp.statusCode() + " for " + UrlRedactor.redact(url));
        }
        return resp.body();
    }

    public String getString(String url) throws IOException {
        return new String(getBytes(url), java.nio.charset.StandardCharsets.UTF_8);
    }

    /** 依次尝试多个地址，返回第一个成功的响应；全失败则抛出最后一个异常。 */
    public String getStringFirst(String... urls) throws IOException {
        IOException last = null;
        for (String url : urls) {
            if (url == null || url.isBlank()) {
                continue;
            }
            try {
                return getString(url);
            } catch (IOException e) {
                last = e;
            }
        }
        throw last == null ? new IOException("没有可用的下载源") : last;
    }

    private HttpResponse<byte[]> sendWithRetry(String url) throws IOException {
        IOException last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(requestTimeoutSeconds))
                        .header("User-Agent", USER_AGENT)
                        .GET()
                        .build();

                // 用 sendAsync + orTimeout：某些站点（Cloudflare 对 Java TLS 指纹）
                // 会让同步 send 卡在等待永不返回，普通 timeout 也不生效。
                return client.sendAsync(req, HttpResponse.BodyHandlers.ofByteArray())
                        .orTimeout(requestTimeoutSeconds, TimeUnit.SECONDS)
                        .get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            } catch (IllegalArgumentException e) {
                // URL 非法（未编码空格、非法字符等）重试也不会变好，直接转成 IOException
                // 原始异常消息里带完整地址（可能含查询串），只保留异常类型；cause 确认干净才挂
                throw new IOException("无效的请求地址: " + UrlRedactor.redact(url)
                        + " (" + e.getClass().getSimpleName() + ")",
                        UrlRedactor.safeCause(url, e));
            } catch (ExecutionException e) {
                Throwable cause = e.getCause() == null ? e : e.getCause();
                if (cause instanceof TimeoutException || cause instanceof HttpTimeoutException) {
                    last = new IOException("请求超时(" + requestTimeoutSeconds + "s): " + UrlRedactor.redact(url));
                } else if (cause instanceof IOException io) {
                    last = UrlRedactor.sanitize(io, url);
                } else {
                    last = new IOException("请求失败: " + UrlRedactor.redact(url)
                            + " (" + cause.getClass().getSimpleName() + ")",
                            UrlRedactor.safeCause(url, cause));
                }
            }
            if (attempt < 3) {
                sleep(400L * attempt);
            }
        }
        throw last == null ? new IOException("unknown failure for " + UrlRedactor.redact(url)) : last;
    }

    /** orTimeout 之后底层请求可能仍占着连接，尽力让出。 */
    private void cancelQuietly() {
        // HttpClient 不提供全局取消，交给 GC 与连接超时回收
    }

    private static void sleep(long ms) throws IOException {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("请求被中断", e);
        }
    }
}
