package com.yjx.launcher.skin;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Mojang 皮肤 / 披风接口（{@code api.minecraftservices.com}），用正版账号的
 * Minecraft access token 调用。
 *
 * <p>端点依据 Mojang API（wiki.vg / minecraft.wiki「Mojang API」页）：</p>
 * <ul>
 *   <li>{@code GET /minecraft/profile} — profile 里带 {@code capes} 数组（id / state / url / alias）</li>
 *   <li>{@code PUT /minecraft/profile/capes/active}，body {@code {"capeId":"<uuid>"}} — 穿上披风</li>
 *   <li>{@code DELETE /minecraft/profile/capes/active} — 脱掉当前披风</li>
 * </ul>
 *
 * <p>全部同步阻塞调用：调用方（UI 层）自己放后台线程，不要占界面线程。</p>
 */
public final class SkinCapeApi {

    /** 一件披风。{@code state} 为 {@code ACTIVE} 表示当前穿戴。 */
    public record Cape(String id, String alias, String url, String state) {
        public boolean active() {
            return "ACTIVE".equalsIgnoreCase(state == null ? "" : state.strip());
        }
    }

    private static final String PROFILE_URL = "https://api.minecraftservices.com/minecraft/profile";
    private static final String CAPE_ACTIVE_URL = PROFILE_URL + "/capes/active";
    private static final String USER_AGENT = "NullPointerLauncher/0.1.1 (self-use launcher)";

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    private SkinCapeApi() {
    }

    /** 列出账号拥有的全部披风（含当前是否穿戴）。 */
    public static List<Cape> list(String accessToken) throws IOException {
        if (accessToken == null || accessToken.isBlank()) {
            throw new IOException("没有正版 access token");
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(PROFILE_URL))
                .timeout(Duration.ofSeconds(20))
                .header("User-Agent", USER_AGENT)
                .header("Authorization", "Bearer " + accessToken)
                .GET()
                .build();
        JsonObject json = send(request);
        JsonArray array = json.has("capes") && json.get("capes").isJsonArray()
                ? json.getAsJsonArray("capes") : new JsonArray();
        List<Cape> capes = new ArrayList<>();
        for (var element : array) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject cape = element.getAsJsonObject();
            capes.add(new Cape(str(cape, "id"), str(cape, "alias"),
                    str(cape, "url"), str(cape, "state")));
        }
        return capes;
    }

    /** 穿上指定披风（{@code PUT /minecraft/profile/capes/active}）。 */
    public static void show(String accessToken, String capeId) throws IOException {
        if (capeId == null || capeId.isBlank()) {
            throw new IOException("没有指定披风");
        }
        JsonObject body = new JsonObject();
        body.addProperty("capeId", capeId);
        HttpRequest request = HttpRequest.newBuilder(URI.create(CAPE_ACTIVE_URL))
                .timeout(Duration.ofSeconds(20))
                .header("User-Agent", USER_AGENT)
                .header("Authorization", "Bearer " + accessToken)
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();
        send(request);
    }

    /** 脱掉当前披风（{@code DELETE /minecraft/profile/capes/active}）。 */
    public static void hide(String accessToken) throws IOException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(CAPE_ACTIVE_URL))
                .timeout(Duration.ofSeconds(20))
                .header("User-Agent", USER_AGENT)
                .header("Authorization", "Bearer " + accessToken)
                .DELETE()
                .build();
        send(request);
    }

    private static JsonObject send(HttpRequest request) throws IOException {
        HttpResponse<String> response;
        try {
            response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
        int status = response.statusCode();
        String body = response.body() == null ? "" : response.body();
        if (status / 100 != 2) {
            String reason = describeError(body);
            throw new IOException("HTTP " + status + (reason.isEmpty() ? "" : "：" + reason));
        }
        // 成功的写操作可能返回 204 / 空 body（Mojang profile 写接口就是这么干的），
        // 空 body 直接当成功返回空对象，不要误报「返回内容不是合法 JSON」
        if (body.isBlank()) {
            return new JsonObject();
        }
        try {
            return JsonParser.parseString(body).getAsJsonObject();
        } catch (JsonSyntaxException | IllegalStateException e) {
            throw new IOException("返回内容不是合法 JSON", e);
        }
    }

    private static String describeError(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        try {
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            if (json.has("errorMessage")) {
                return json.get("errorMessage").getAsString();
            }
            if (json.has("error")) {
                return json.get("error").getAsString();
            }
        } catch (RuntimeException ignored) {
            // 不是 JSON 就截一段原文
        }
        String text = body.strip();
        return text.length() > 120 ? text.substring(0, 117) + "..." : text;
    }

    private static String str(JsonObject json, String key) {
        return json.has(key) && json.get(key).isJsonPrimitive() ? json.get(key).getAsString() : "";
    }
}
