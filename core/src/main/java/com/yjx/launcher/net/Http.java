package com.yjx.launcher.net;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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

    public Http() {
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
            throw new IOException("HTTP " + resp.statusCode() + " for " + url);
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
                        .timeout(Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS))
                        .header("User-Agent", USER_AGENT)
                        .GET()
                        .build();

                // 用 sendAsync + orTimeout：某些站点（Cloudflare 对 Java TLS 指纹）
                // 会让同步 send 卡在等待永不返回，普通 timeout 也不生效。
                return client.sendAsync(req, HttpResponse.BodyHandlers.ofByteArray())
                        .orTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                        .get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            } catch (IllegalArgumentException e) {
                // URL 非法（未编码空格、非法字符等）重试也不会变好，直接转成 IOException
                throw new IOException("无效的请求地址: " + url + " (" + e.getMessage() + ")", e);
            } catch (ExecutionException e) {
                Throwable cause = e.getCause() == null ? e : e.getCause();
                if (cause instanceof TimeoutException) {
                    last = new IOException("请求超时(" + REQUEST_TIMEOUT_SECONDS + "s): " + url);
                } else if (cause instanceof IOException io) {
                    last = io;
                } else {
                    last = new IOException(cause.toString(), cause);
                }
            }
            if (attempt < 3) {
                sleep(400L * attempt);
            }
        }
        throw last == null ? new IOException("unknown failure for " + url) : last;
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
