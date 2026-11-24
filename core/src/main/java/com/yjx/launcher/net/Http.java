package com.yjx.launcher.net;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** 统一的 HTTP 入口，负责 UA、超时与重试。 */
public final class Http {

    private static final String USER_AGENT = "YLauncher/0.1.0 (self-use launcher)";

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

    private HttpResponse<byte[]> sendWithRetry(String url) throws IOException {
        IOException last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(60))
                        .header("User-Agent", USER_AGENT)
                        .GET()
                        .build();
                return client.send(req, HttpResponse.BodyHandlers.ofByteArray());
            } catch (IOException e) {
                last = e;
                sleep(500L * attempt);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
        }
        throw last == null ? new IOException("unknown failure for " + url) : last;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
