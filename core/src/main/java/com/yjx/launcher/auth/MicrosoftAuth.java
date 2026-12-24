package com.yjx.launcher.auth;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.yjx.launcher.net.Http;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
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
 * <p>client_id 需要一个 Azure 应用注册（公共客户端）。代码里不内置任何别人的 ID。
 * 整个流程是公共客户端设备码模式：不带 client_secret，scope 只有 {@code XboxLive.signin offline_access}，
 * 授权端点是 {@code /consumers}（个人微软账号）。</p>
 *
 * <p>失败分两类：{@link AuthException} 带 {@link AuthErrorKind}，让调用方区分
 * 「授权已失效、只能重新登录」「client_id 配置问题」「网络/服务暂时不可用」和「其它」，
 * 不再把所有异常都当成「令牌失效，请重新登录」。</p>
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

    /** 令牌失败原因分类：调用方据此决定提示重新登录、检查配置，还是稍后重试。 */
    public enum AuthErrorKind {
        /** 授权已失效（invalid_grant / AADSTS… / Xbox InvalidToken），只能重新登录。 */
        REAUTH_REQUIRED,
        /** client_id 没配置，或不是有效的公共客户端。 */
        CLIENT_CONFIG,
        /** 网络 / 微软或 Xbox 服务暂时不可用，稍后重试即可。 */
        TRANSIENT,
        /** 其它错误（没有 Xbox 账户、未成年限制、没买游戏等），message 已是可读原因。 */
        OTHER
    }

    /** 带分类的登录 / 续期异常；仍继承 IOException，已有 throws 声明不受影响。 */
    public static final class AuthException extends IOException {

        private static final long serialVersionUID = 1L;

        private final AuthErrorKind kind;
        private final String errorCode;

        public AuthException(AuthErrorKind kind, String errorCode, String message) {
            super(message);
            this.kind = kind;
            this.errorCode = errorCode;
        }

        public AuthException(AuthErrorKind kind, String errorCode, String message, Throwable cause) {
            super(message, cause);
            this.kind = kind;
            this.errorCode = errorCode;
        }

        public AuthErrorKind kind() {
            return kind;
        }

        /** 服务端错误码（如 invalid_grant / InvalidToken）；没有时可能为 null。 */
        public String errorCode() {
            return errorCode;
        }
    }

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
        String userCode = str(json, "user_code");
        String deviceCode = str(json, "device_code");
        if (userCode == null || userCode.isBlank() || deviceCode == null || deviceCode.isBlank()) {
            throw new AuthException(AuthErrorKind.OTHER, null,
                    "微软设备码响应缺少必要字段，请稍后重试");
        }
        return new DeviceCode(
                userCode,
                deviceCode,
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
        JsonObject json;
        try {
            json = postFormRaw(TOKEN_URL, body);
        } catch (IOException e) {
            if (Thread.currentThread().isInterrupted()) {
                throw e;
            }
            // 轮询途中的网络抖动 / 网关错误页不是「登录失败」：返回 Pending 让上层按间隔重试，
            // 直到设备码过期；原因写进 reason，界面可见，不吞掉
            return new Pending("网络或微软服务暂时不可用，稍后自动重试："
                    + shortReason(e, deviceCode));
        }

        if (json.has("access_token")) {
            String access = str(json, "access_token");
            if (access == null || access.isBlank()) {
                return new Pending("微软返回了空的 access_token，稍后自动重试");
            }
            return new Authorized(new MicrosoftToken(
                    access,
                    str(json, "refresh_token"),
                    intOf(json, "expires_in", 3600)
            ));
        }
        String error = str(json, "error");
        if (error == null || error.isBlank()) {
            // 非标准响应（例如代理返回的 HTML 被解析失败时已在上面接住；这里是 JSON 但既没 token 也没 error）
            return new Pending("微软返回了无法识别的响应，稍后自动重试");
        }
        return switch (error) {
            case "authorization_pending" -> new Pending("等待在浏览器中完成登录");
            case "slow_down" -> new Pending("请稍候（轮询过快，稍后自动重试）");
            case "expired_token" -> new Failed("设备码已过期，请重新登录");
            case "authorization_declined" -> new Failed("你取消了登录授权");
            case "bad_verification_code" -> new Failed("设备码无效，请重新登录");
            case "invalid_client", "unauthorized_client" ->
                    new Failed("client_id 无效或未配置为公共客户端（" + error + "），请检查设置里的 Azure 应用 ID");
            case "temporarily_unavailable", "server_error" ->
                    new Pending("微软登录服务暂时不可用，稍后自动重试");
            default -> {
                String desc = shortText(redactSecrets(str(json, "error_description"), deviceCode), 200);
                yield new Failed(redactSecrets("登录失败：" + error + " " + desc, deviceCode));
            }
        };
    }

    /**
     * 用 refresh_token 续期，避免每次都要重新扫码。
     *
     * <p>失败时抛 {@link AuthException}：{@code invalid_grant} / AADSTS 这类授权失效归为
     * {@link AuthErrorKind#REAUTH_REQUIRED}，网络 / 5xx 归为 {@link AuthErrorKind#TRANSIENT}，
     * 不再混成一个笼统的 IOException。</p>
     */
    public MicrosoftToken refresh(String refreshToken) throws IOException {
        requireClientId();
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new AuthException(AuthErrorKind.REAUTH_REQUIRED, "invalid_grant",
                    "没有可用的 refresh_token，请重新登录");
        }
        String body = form(Map.of(
                "grant_type", "refresh_token",
                "client_id", clientId,
                "refresh_token", refreshToken,
                "scope", SCOPE
        ));
        JsonObject json;
        try {
            json = postFormRaw(TOKEN_URL, body);
        } catch (IOException e) {
            throw transportError("微软登录服务暂时不可用，无法续期", e, refreshToken);
        }
        if (json.has("error")) {
            throw tokenError(json, refreshToken);
        }
        String access = str(json, "access_token");
        if (access == null || access.isBlank()) {
            throw new AuthException(AuthErrorKind.OTHER, null,
                    "微软续期响应缺少 access_token，请稍后重试或重新登录");
        }
        // refresh_token 会轮换：服务端给了新的就用新的，没给才沿用旧的
        String newRefresh = str(json, "refresh_token");
        return new MicrosoftToken(
                access,
                (newRefresh == null || newRefresh.isBlank()) ? refreshToken : newRefresh,
                intOf(json, "expires_in", 3600)
        );
    }

    // ===== 3~6. 换成 Minecraft 身份 =====

    /** 完整登录：MS token → XBL → XSTS → MC token → 档案。 */
    public MinecraftSession loginToMinecraft(MicrosoftToken msToken) throws IOException {
        if (msToken == null || msToken.accessToken() == null || msToken.accessToken().isBlank()) {
            throw new AuthException(AuthErrorKind.REAUTH_REQUIRED, "invalid_grant",
                    "微软登录令牌为空，请重新登录");
        }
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
        String userHash = null;
        String xuid = "0";
        try {
            JsonObject xui = xbl.getAsJsonObject("DisplayClaims")
                    .getAsJsonArray("xui").get(0).getAsJsonObject();
            userHash = str(xui, "uhs");
            String xid = str(xui, "xid");
            if (xid != null && !xid.isBlank()) {
                xuid = xid;
            }
        } catch (RuntimeException ignored) {
            // 错误响应没有 DisplayClaims：下面统一按失败处理并带出原因，不再抛 NPE
        }
        if (xblToken == null || xblToken.isBlank() || userHash == null || userHash.isBlank()) {
            throw new AuthException(AuthErrorKind.OTHER, null,
                    describeXboxLiveError(xbl, msToken.accessToken(), msToken.refreshToken()));
        }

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
        String xstsToken = str(xsts, "Token");
        if (xstsToken == null || xstsToken.isBlank()) {
            throw new AuthException(AuthErrorKind.OTHER, str(xsts, "XErr"),
                    describeXstsError(xsts, msToken.accessToken(), msToken.refreshToken(), xblToken));
        }

        // 5. Minecraft access token
        JsonObject mcReq = JsonParser.parseString("""
                {"identityToken": "XBL3.0 x=%s;%s"}
                """.formatted(userHash, xstsToken)).getAsJsonObject();
        JsonObject mc = postJson(MC_LOGIN_URL, mcReq);
        String mcToken = str(mc, "access_token");
        if (mcToken == null || mcToken.isBlank()) {
            // 把服务端给的原因带出来（之前只报「兑换失败」，看不到是权限 / 令牌 / 风控）
            String detail = str(mc, "errorMessage");
            if (detail == null || detail.isBlank()) {
                detail = str(mc, "error");
            }
            if (detail == null || detail.isBlank()) {
                detail = mc.toString();
            }
            detail = shortText(redactSecrets(detail,
                    msToken.accessToken(), msToken.refreshToken(), xstsToken), 300);
            throw new AuthException(AuthErrorKind.OTHER, str(mc, "error"),
                    "兑换 Minecraft 令牌失败：" + detail);
        }
        long expiresIn = longOf(mc, "expires_in", 86400L);
        if (expiresIn <= 0) {
            expiresIn = 86400L;
        }

        // 6. 档案
        JsonObject profile;
        try {
            profile = getJson(MC_PROFILE_URL, mcToken);
        } catch (IOException e) {
            throw transportError("读取 Minecraft 游戏档案失败", e,
                    msToken.refreshToken(), mcToken);
        }
        String uuid = str(profile, "id");
        String name = str(profile, "name");
        if (uuid == null || name == null) {
            String err = str(profile, "error");
            if (err != null && !"NOT_FOUND".equalsIgnoreCase(err)) {
                // 401 Unauthorized / 403 等不是「没买游戏」，不要把原因误报成未购买
                String em = str(profile, "errorMessage");
                String safeEm = em == null || em.isBlank() ? ""
                        : shortText(redactSecrets(em,
                        msToken.accessToken(), msToken.refreshToken(), mcToken), 200);
                throw new AuthException(AuthErrorKind.OTHER, err,
                        "读取 Minecraft 游戏档案失败：" + err + (safeEm.isEmpty() ? "" : " " + safeEm));
            }
            // 没有档案通常是「这个微软账号没买过 Minecraft」
            throw new AuthException(AuthErrorKind.OTHER, err,
                    "该微软账号没有 Minecraft Java 版游戏档案（可能未购买）");
        }

        // 注意：MC 的 expires_in 单位是秒（通常 86400 = 24 小时），MinecraftSession 同样按秒记录；
        // 之前多除了 1000，令牌被当成 86 秒就过期。
        return new MinecraftSession(uuid, name, mcToken, expiresIn, msToken.refreshToken(), xuid);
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
            throw new AuthException(AuthErrorKind.CLIENT_CONFIG, "client_id_missing",
                    "还没设置 client_id。请到 Azure 注册一个公共客户端应用，"
                            + "把「应用程序(客户端) ID」填进设置里");
        }
    }

    /** application/x-www-form-urlencoded 提交；错误响应转成带分类的 {@link AuthException}。 */
    private JsonObject postForm(String url, String body) throws IOException {
        JsonObject json;
        try {
            json = postFormRaw(url, body);
        } catch (IOException e) {
            throw transportError("微软登录服务暂时不可用", e);
        }
        if (json.has("error")) {
            throw tokenError(json);
        }
        return json;
    }

    /**
     * 把微软 OAuth 的 error JSON 转成带分类的异常（不发请求体，不会带出 refresh_token）。
     * secrets 是调用方已知的敏感值，若服务端描述意外回显了就抹掉。
     */
    static AuthException tokenError(JsonObject json, String... secrets) {
        String error = str(json, "error");
        if (error == null || error.isBlank()) {
            error = "unknown_error";
        }
        String desc = shortText(redactSecrets(str(json, "error_description"), secrets), 200);
        AuthErrorKind kind;
        String message;
        switch (error) {
            case "invalid_grant", "interaction_required", "consent_required", "login_required" -> {
                // invalid_grant 含 refresh_token 过期 / 被撤销 / 被改密失效，error_description 里通常带 AADSTS 码
                kind = AuthErrorKind.REAUTH_REQUIRED;
                message = "微软登录授权已失效（" + error + "），请重新登录"
                        + (desc.isEmpty() ? "" : "：" + desc);
            }
            case "invalid_client", "unauthorized_client" -> {
                kind = AuthErrorKind.CLIENT_CONFIG;
                message = "微软登录配置无效（" + error + "）：请检查设置里的 Azure 应用 client_id 是否为公共客户端"
                        + (desc.isEmpty() ? "" : "：" + desc);
            }
            case "temporarily_unavailable", "server_error" -> {
                kind = AuthErrorKind.TRANSIENT;
                message = "微软登录服务暂时不可用（" + error + "），请稍后重试"
                        + (desc.isEmpty() ? "" : "：" + desc);
            }
            default -> {
                kind = AuthErrorKind.OTHER;
                message = "微软返回错误：" + error + (desc.isEmpty() ? "" : " " + desc);
            }
        }
        return new AuthException(kind, error, redactSecrets(message, secrets));
    }

    private static AuthException transportError(String prefix, IOException e, String... secrets) {
        String reason = shortReason(e, secrets);
        if (secrets == null || secrets.length == 0) {
            return new AuthException(AuthErrorKind.TRANSIENT, null, prefix + "：" + reason, e);
        }
        // 网络异常原文可能带响应片段或请求信息；传了敏感值时只保留去掉敏感值后的原因，避免 cause 再泄露
        IOException safeCause = new IOException(reason);
        safeCause.setStackTrace(e.getStackTrace());
        return new AuthException(AuthErrorKind.TRANSIENT, null, prefix + "：" + reason, safeCause);
    }

    /** 敏感值至少要这么长才参与整段匹配，避免把普通短词误伤。 */
    private static final int REDACT_MIN_SECRET_LENGTH = 4;
    /** 文本已经被截断过时，残留的敏感值前缀至少要有这么长才处理，避免误伤普通文字。 */
    private static final int REDACT_MIN_PARTIAL_LENGTH = 8;

    /**
     * 把已知的敏感值从错误文案里抹掉（服务端错误描述或代理错误页偶尔会回显请求内容）。
     * 太短的值不处理，避免把普通文字误替换掉；即使传入的文本已经被截断过，
     * 也会把末尾残留的敏感值前缀一并抹掉，防止截断切在敏感值中间时漏出前缀。
     */
    static String redactSecrets(String text, String... secrets) {
        if (text == null || secrets == null) {
            return text;
        }
        String cleaned = text;
        for (String secret : secrets) {
            if (secret == null || secret.length() < REDACT_MIN_SECRET_LENGTH) {
                continue;
            }
            if (cleaned.contains(secret)) {
                cleaned = cleaned.replace(secret, "***");
            }
            // 防御已经被截断的文本：从长到短匹配敏感值的开头片段，命中就替换掉
            int maxPrefix = Math.min(secret.length() - 1, cleaned.length());
            for (int len = maxPrefix; len >= REDACT_MIN_PARTIAL_LENGTH; len--) {
                String prefix = secret.substring(0, len);
                if (cleaned.contains(prefix)) {
                    cleaned = cleaned.replace(prefix, "***");
                }
            }
        }
        return cleaned;
    }

    private JsonObject postFormRaw(String url, String body) throws IOException {
        return com.yjx.launcher.net.JsonPost.postForm(http, url, body);
    }

    private JsonObject postJson(String url, JsonObject payload) throws IOException {
        String resp;
        try {
            resp = com.yjx.launcher.net.JsonPost.postJson(http, url, payload.toString());
        } catch (IOException e) {
            // Xbox 的错误响应本身也是 JSON，尽量把错误码带出来
            String msg = e.getMessage() == null ? "" : e.getMessage();
            if (msg.contains("InvalidToken")) {
                throw new AuthException(AuthErrorKind.REAUTH_REQUIRED, "InvalidToken",
                        "Xbox 令牌无效，请重新登录", e);
            }
            throw transportError("Xbox/Minecraft 服务请求失败", e);
        }
        try {
            return JsonParser.parseString(resp).getAsJsonObject();
        } catch (RuntimeException e) {
            // 纯文本错误响应（如 InvalidToken）不是合法 JSON：按错误码给出可读原因，不回显原始响应
            if (resp != null && resp.contains("InvalidToken")) {
                throw new AuthException(AuthErrorKind.REAUTH_REQUIRED, "InvalidToken",
                        "Xbox 令牌无效，请重新登录", e);
            }
            throw new AuthException(AuthErrorKind.OTHER, null,
                    "Xbox/Minecraft 服务返回了无法解析的响应，请稍后重试", e);
        }
    }

    private JsonObject getJson(String url, String bearer) throws IOException {
        return com.yjx.launcher.net.JsonPost.getWithBearer(http, url, bearer);
    }

    private static String describeXstsError(JsonObject xsts, String... secrets) {
        String xerr = str(xsts, "XErr");
        String msg = str(xsts, "Message");
        if (msg == null) {
            msg = str(xsts, "message");
        }
        return describeXboxFailure(xerr, msg, "XSTS 授权失败", secrets);
    }

    private static String describeXboxLiveError(JsonObject xbl, String... secrets) {
        String code = str(xbl, "XErr");
        if (code == null) {
            code = str(xbl, "code");
        }
        String msg = str(xbl, "message");
        if (msg == null) {
            msg = str(xbl, "Message");
        }
        if (msg == null) {
            msg = str(xbl, "errorMessage");
        }
        return describeXboxFailure(code, msg, "Xbox Live 认证失败", secrets);
    }

    private static String describeXboxFailure(String code, String message, String fallback, String... secrets) {
        String mapped = mapXboxCode(code);
        if (mapped != null) {
            return mapped;
        }
        StringBuilder sb = new StringBuilder(fallback);
        String safeCode = redactSecrets(code, secrets);
        if (safeCode != null && !safeCode.isBlank()) {
            sb.append("（code=").append(safeCode).append("）");
        }
        String safeMessage = shortText(redactSecrets(message, secrets), 200);
        if (!safeMessage.isEmpty()) {
            sb.append("：").append(safeMessage);
        }
        return sb.toString();
    }

    private static String mapXboxCode(String code) {
        if (code == null) {
            return null;
        }
        return switch (code) {
            case "2148916233" -> "这个微软账号还没有 Xbox 账户，请先登录 xbox.com 创建";
            case "2148916227" -> "这个 Xbox 账号已被封禁，无法登录 Minecraft";
            case "2148916235" -> "你所在地区不支持 Xbox Live";
            case "2148916236", "2148916237" -> "该账号需要先完成成人身份验证";
            case "2148916238" -> "该账号是未成年账号，需要家长同意（加入微软家庭组）";
            default -> null;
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
        if (o == null || !o.has(key) || o.get(key).isJsonNull()) {
            return null;
        }
        try {
            return o.get(key).getAsString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static int intOf(JsonObject o, String key, int def) {
        try {
            return o != null && o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsInt() : def;
        } catch (RuntimeException e) {
            return def;
        }
    }

    private static long longOf(JsonObject o, String key, long def) {
        try {
            return o != null && o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsLong() : def;
        } catch (RuntimeException e) {
            return def;
        }
    }

    /** 异常消息压成一行并限长，用于状态文字里展示原因（不含请求体、不含令牌）；先对完整原文脱敏再截断。 */
    private static String shortReason(Throwable e, String... secrets) {
        String msg = e == null ? null : e.getMessage();
        if (msg == null || msg.isBlank()) {
            return e == null ? "未知错误" : e.getClass().getSimpleName();
        }
        return shortText(redactSecrets(msg, secrets), 140);
    }

    private static String shortText(String s, int max) {
        if (s == null) {
            return "";
        }
        String clean = s.replace('\r', ' ').replace('\n', ' ').strip();
        return clean.length() > max ? clean.substring(0, Math.max(0, max - 1)) + "…" : clean;
    }

    private static String escapeJson(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
