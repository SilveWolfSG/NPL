package com.yjx.launcher.auth;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.yjx.launcher.net.Http;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 微软账号登录：OAuth 设备码流程 → Xbox Live → XSTS → Minecraft 服务。
 *
 * <p>整条链路：</p>
 * <pre>
 * 1. devicecode      取 user_code + device_code，用户去 microsoft.com/link 输入
 * 2. token           轮询换 Microsoft access_token / refresh_token
 * 3. user/authenticate   MS token → Xbox Live Token
 * 4. xsts/authorize      XBL Token → XSTS Token（顺带拿到 UHS）
 * 5. login_with_xbox     XSTS → Minecraft access_token
 * 6. /minecraft/profile  拿到 uuid / name / 是否有游戏
 * </pre>
 *
 * <p>client_id 需要一个 Azure 应用注册（公共客户端）。代码里不内置任何别人的 ID。</p>
 */
public final class MicrosoftAuth {

    private static final String DEVICE_CODE_URL =
            "https://login.microsoftonline.com/consumers/oauth2/v2.0/devicecode";
    private static final String TOKEN_URL =
            "https://login.microsoftonline.com/consumers/oauth2/v2.0/token";
    private static final String XBL_URL = "https://user.auth.xboxlive.com/user/authenticate";
    private static final String XSTS_URL = "https://xsts.auth.xboxlive.com/xsts/authorize";
    private static final String MC_LOGIN_URL =
            "https://api.minecraftservices.com/authentication/login_with_xbox";
    private static final String MC_PROFILE_URL = "https://api.minecraftservices.com/minecraft/profile";

    /** XboxLive.signin 用于换 XBL；offline_access 才会给 refresh_token。 */
    private static final String SCOPE = "XboxLive.signin offline_access";

    private final Http http;
    private final String clientId;

    public MicrosoftAuth(Http http, String clientId) {
        this.http = http;
        this.clientId = clientId;
    }

    // ===== 1. 设备码 =====

    /** 设备码响应。userCode 让用户输入，deviceCode 用于轮询，interval 是建议轮询间隔（秒）。 */
    public record DeviceCode(String userCode,
                             String deviceCode,
                             String verificationUri,
                             int expiresIn,
                             int interval) {
    }

    public DeviceCode requestDeviceCode() throws IOException {
        requireClientId();
        String body = form(Map.of(
                "client_id", clientId,
                "scope", SCOPE
        ));
        JsonObject json = postForm(DEVICE_CODE_URL, body);
        return new DeviceCode(
                str(json, "user_code"),
                str(json, "device_code"),
                str(json, "verification_uri"),
                intOf(json, "expires_in", 900),
                Math.max(1, intOf(json, "interval", 5))
        );
    }

    // ===== 2. 轮询拿 token =====

    /** 轮询结果：成功、还在等用户操作、或失败。 */
    public sealed interface PollResult permits Pending, Authorized, Failed {
    }

    /** 用户还没完成登录，继续保持轮询。 */
    public record Pending(String reason) implements PollResult {
    }

    /** 授权成功，拿到 Microsoft token。 */
    public record Authorized(MicrosoftToken token) implements PollResult {
    }

    /** 不可恢复的失败（如用户拒绝、client_id 无效）。 */
    public record Failed(String reason) implements PollResult {
    }

    public PollResult pollToken(String deviceCode) throws IOException {
        requireClientId();
        String body = form(Map.of(
                "grant_type", "urn:ietf:params:oauth:grant-type:device_code",
                "client_id", clientId,
                "device_code", deviceCode
        ));
        JsonObject json = postFormRaw(TOKEN_URL, body);

        if (json.has("access_token")) {
            return new Authorized(new MicrosoftToken(
                    str(json, "access_token"),
                    str(json, "refresh_token"),
                    intOf(json, "expires_in", 3600)
            ));
        }
        String error = str(json, "error");
        return switch (error) {
            case "authorization_pending" -> new Pending("等待在浏览器中完成登录");
            case "slow_down" -> new Pending("请稍候（轮询过快）");
            case "expired_token" -> new Failed("设备码已过期，请重新登录");
            case "authorization_declined" -> new Failed("你取消了登录授权");
            default -> new Failed("登录失败：" + error + " " + str(json, "error_description"));
        };
    }

    /** 用 refresh_token 续期，避免每次都要重新扫码。 */
    public MicrosoftToken refresh(String refreshToken) throws IOException {
        requireClientId();
        String body = form(Map.of(
                "grant_type", "refresh_token",
                "client_id", clientId,
                "refresh_token", refreshToken,
                "scope", SCOPE
        ));
        JsonObject json = postForm(TOKEN_URL, body);
        return new MicrosoftToken(
                str(json, "access_token"),
                str(json, "refresh_token") == null ? refreshToken : str(json, "refresh_token"),
                intOf(json, "expires_in", 3600)
        );
    }

    // ===== 3~6. 换成 Minecraft 身份 =====

    /** 完整登录：MS token → XBL → XSTS → MC token → 档案。 */
    public MinecraftSession loginToMinecraft(MicrosoftToken msToken) throws IOException {
        // 3. Xbox Live
        JsonObject xblReq = JsonParser.parseString("""
                {
                  "Properties": {
                    "AuthMethod": "RPS",
                    "SiteName": "user.auth.xboxlive.com",
                    "RpsTicket": "d=%s"
                  },
                  "RelyingParty": "http://auth.xboxlive.com",
                  "TokenType": "JWT"
                }
                """.formatted(escapeJson(msToken.accessToken()))).getAsJsonObject();
        JsonObject xbl = postJson(XBL_URL, xblReq);
        String xblToken = str(xbl, "Token");
        JsonObject xui = xbl.getAsJsonObject("DisplayClaims")
                .getAsJsonArray("xui").get(0).getAsJsonObject();
        String userHash = xui.get("uhs").getAsString();
        String xuid = xui.has("xid") ? xui.get("xid").getAsString() : "0";

        // 4. XSTS
        JsonObject xstsReq = JsonParser.parseString("""
                {
                  "Properties": {
                    "SandboxId": "RETAIL",
                    "UserTokens": ["%s"]
                  },
                  "RelyingParty": "rp://api.minecraftservices.com/",
                  "TokenType": "JWT"
                }
                """.formatted(xblToken)).getAsJsonObject();
        JsonObject xsts = postJson(XSTS_URL, xstsReq);
        if (!xsts.has("Token")) {
            throw new IOException(describeXstsError(xsts));
        }
        String xstsToken = str(xsts, "Token");

        // 5. Minecraft access token
        JsonObject mcReq = JsonParser.parseString("""
                {"identityToken": "XBL3.0 x=%s;%s"}
                """.formatted(userHash, xstsToken)).getAsJsonObject();
        JsonObject mc = postJson(MC_LOGIN_URL, mcReq);
        String mcToken = str(mc, "access_token");
        if (mcToken == null) {
            // 把服务端给的原因带出来（之前只报「兑换失败」，看不到是权限 / 令牌 / 风控）
            String detail = str(mc, "errorMessage");
            if (detail == null || detail.isBlank()) {
                detail = str(mc, "error");
            }
            if (detail == null || detail.isBlank()) {
                detail = mc.toString();
            }
            if (detail.length() > 300) {
                detail = detail.substring(0, 300) + "…";
            }
            throw new IOException("兑换 Minecraft 令牌失败：" + detail);
        }
        long expiresIn = mc.has("expires_in") ? mc.get("expires_in").getAsLong() : 86400L;

        // 6. 档案
        JsonObject profile = getJson(MC_PROFILE_URL, mcToken);
        String uuid = str(profile, "id");
        String name = str(profile, "name");
        if (uuid == null || name == null) {
            // 没有档案通常是「这个微软账号没买过 Minecraft」
            throw new IOException("该微软账号没有 Minecraft Java 版游戏档案（可能未购买）");
        }

        return new MinecraftSession(uuid, name, mcToken, expiresIn / 1000, msToken.refreshToken(), xuid);
    }

    /** 校验当前 MC token 是否还有效（顺便能拿到最新名字）。 */
    public boolean validate(String mcAccessToken) {
        try {
            getJson(MC_PROFILE_URL, mcAccessToken);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    // ===== 工具 =====

    private void requireClientId() throws IOException {
        if (clientId == null || clientId.isBlank()) {
            throw new IOException("还没设置 client_id。请到 Azure 注册一个公共客户端应用，"
                    + "把「应用程序(客户端) ID」填进设置里");
        }
    }

    private JsonObject postForm(String url, String body) throws IOException {
        JsonObject json = postFormRaw(url, body);
        if (json.has("error")) {
            throw new IOException("微软返回错误：" + str(json, "error") + " "
                    + str(json, "error_description"));
        }
        return json;
    }

    private JsonObject postFormRaw(String url, String body) throws IOException {
        return com.yjx.launcher.net.JsonPost.postForm(http, url, body);
    }

    private JsonObject postJson(String url, JsonObject payload) throws IOException {
        try {
            String resp = com.yjx.launcher.net.JsonPost.postJson(http, url, payload.toString());
            return JsonParser.parseString(resp).getAsJsonObject();
        } catch (IOException e) {
            // Xbox 的错误响应本身也是 JSON，尽量把错误码带出来
            String msg = e.getMessage() == null ? "" : e.getMessage();
            if (msg.contains("InvalidToken")) {
                throw new IOException("Xbox 令牌无效，请重新登录", e);
            }
            throw e;
        }
    }

    private JsonObject getJson(String url, String bearer) throws IOException {
        return com.yjx.launcher.net.JsonPost.getWithBearer(http, url, bearer);
    }

    private static String describeXstsError(JsonObject xsts) {
        String xerr = str(xsts, "XErr");
        if (xerr == null) {
            return "XSTS 授权失败";
        }
        return switch (xerr) {
            case "2148916233" -> "这个微软账号还没有 Xbox 账户，请先登录 xbox.com 创建";
            case "2148916235" -> "你所在地区不支持 Xbox Live";
            case "2148916238" -> "该账号是未成年账号，需要家长同意";
            default -> "XSTS 授权失败（XErr=" + xerr + "）";
        };
    }

    private static String form(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (sb.length() > 0) {
                sb.append('&');
            }
            sb.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    private static String str(JsonObject o, String key) {
        return o != null && o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : null;
    }

    private static int intOf(JsonObject o, String key, int def) {
        try {
            return o.has(key) ? o.get(key).getAsInt() : def;
        } catch (RuntimeException e) {
            return def;
        }
    }

    private static String escapeJson(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
