package com.yjx.launcher.net;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 带请求体的 HTTP 辅助：表单 POST、JSON POST、Bearer GET。
 * 复用 {@link Http} 里的 HttpClient（同样的 HTTP/1.1 与 UA 设置）。
 */
public final class JsonPost {

    private static final String USER_AGENT = "NullPointerLauncher/0.1.1 (self-use launcher)";
    private static final long TIMEOUT_SECONDS = 30;

    private JsonPost() {
    }

    /** application/x-www-form-urlencoded 提交，返回解析后的 JSON（不校验状态码）。 */
    public static JsonObject postForm(Http http, String url, String body) throws IOException {
        return postForm(http, url, body, TIMEOUT_SECONDS);
    }

    static JsonObject postForm(Http http, String url, String body, long timeoutSeconds) throws IOException {
        HttpRequest req = newBuilder(url, timeoutSeconds)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return parseJson(send(http, req, url, timeoutSeconds));
    }

    /** application/json 提交，返回原始响应体。 */
    public static String postJson(Http http, String url, String jsonBody) throws IOException {
        return postJson(http, url, jsonBody, TIMEOUT_SECONDS);
    }

    static String postJson(Http http, String url, String jsonBody, long timeoutSeconds) throws IOException {
        HttpRequest req = newBuilder(url, timeoutSeconds)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();
        return send(http, req, url, timeoutSeconds);
    }

    /** 带 Authorization: Bearer 的 GET，返回 JSON。 */
    public static JsonObject getWithBearer(Http http, String url, String bearer) throws IOException {
        HttpRequest req = newBuilder(url, TIMEOUT_SECONDS)
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + bearer)
                .GET()
                .build();
        return parseJson(send(http, req, url, TIMEOUT_SECONDS));
    }

    private static HttpRequest.Builder newBuilder(String url, long timeoutSeconds) throws IOException {
        try {
            return HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("User-Agent", USER_AGENT);
        } catch (IllegalArgumentException e) {
            // URI.create 的异常消息里带原始 URL（可能含签名 / token），转成脱敏的 IOException，不挂原始 cause
            throw new IOException("无效的请求地址: " + UrlRedactor.redact(url)
                    + " (" + e.getClass().getSimpleName() + ")",
                    UrlRedactor.safeCause(url, e));
        }
    }

    private static String send(Http http, HttpRequest req, String url, long timeoutSeconds) throws IOException {
        try {
            HttpResponse<String> resp = http.raw()
                    .sendAsync(req, HttpResponse.BodyHandlers.ofString())
                    .orTimeout(timeoutSeconds, TimeUnit.SECONDS)
                    .get();
            int code = resp.statusCode();
            // 微软 device_code 流程用 400 + JSON 里的 error 字段表达「还没授权」，
            // 所以非 2xx 也把 body 交给调用方判断，只有 body 为空才当失败。
            String body = resp.body();
            if (body == null || body.isBlank()) {
                throw new IOException("HTTP " + code + "（响应为空）: " + UrlRedactor.redact(url));
            }
            return body;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("请求被中断", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof TimeoutException || cause instanceof HttpTimeoutException) {
                throw new IOException("请求超时(" + timeoutSeconds + "s): " + UrlRedactor.redact(url));
            }
            if (cause instanceof IOException io) {
                throw UrlRedactor.sanitize(io, url);
            }
            throw new IOException("请求失败: " + UrlRedactor.redact(url)
                    + " (" + cause.getClass().getSimpleName() + ")",
                    UrlRedactor.safeCause(url, cause));
        }
    }

    private static JsonObject parseJson(String body) throws IOException {
        try {
            return JsonParser.parseString(body).getAsJsonObject();
        } catch (RuntimeException e) {
            String preview = body.length() > 200 ? body.substring(0, 200) + "…" : body;
            throw new IOException("响应不是合法 JSON: " + preview, e);
        }
    }
}
