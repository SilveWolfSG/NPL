package com.yjx.launcher.skin;

import com.google.gson.JsonParser;
import com.yjx.launcher.net.Http;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * 正版皮肤查询：按 UUID 从 Mojang 会话服务器取皮肤 PNG。
 *
 * <p>接口：{@code /session/minecraft/profile/<uuid>} → properties[textures]（base64 JSON）→
 * {@code textures.SKIN.url} → 下载图片字节。离线 / 无皮肤 / 接口失败返回 null。</p>
 */
public final class SkinTextures {

    private SkinTextures() {
    }

    /** 取正版皮肤 PNG 字节；查不到返回 null。 */
    public static byte[] fetchSkinBytes(Http http, String uuid) {
        if (http == null || uuid == null || uuid.isBlank()) {
            return null;
        }
        try {
            String profile = http.getString("https://sessionserver.mojang.com/session/minecraft/profile/"
                    + uuid.replace("-", "").strip());
            String skinUrl = skinUrlOf(profile);
            if (skinUrl == null) {
                return null;
            }
            return http.getBytes(skinUrl);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 从 profile JSON 的 properties[textures]（base64）里取 SKIN url。 */
    static String skinUrlOf(String profileJson) {
        try {
            var profile = JsonParser.parseString(profileJson).getAsJsonObject();
            if (!profile.has("properties") || !profile.get("properties").isJsonArray()) {
                return null;
            }
            for (var element : profile.getAsJsonArray("properties")) {
                if (!element.isJsonObject()) {
                    continue;
                }
                var property = element.getAsJsonObject();
                if (!property.has("name") || !"textures".equals(property.get("name").getAsString())) {
                    continue;
                }
                String decoded = new String(
                        Base64.getDecoder().decode(property.get("value").getAsString()),
                        StandardCharsets.UTF_8);
                var textures = JsonParser.parseString(decoded).getAsJsonObject()
                        .getAsJsonObject("textures");
                if (textures == null || !textures.has("SKIN")) {
                    return null;
                }
                return textures.getAsJsonObject("SKIN").get("url").getAsString();
            }
        } catch (RuntimeException ignored) {
            // 结构不标准就当作没有皮肤
        }
        return null;
    }
}
