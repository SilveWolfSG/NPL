package com.yjx.launcher.auth;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.stream.Stream;

/** 账号存储单元测试共用的夹具与断言辅助。所有数据都是明显的假值。 */
final class AuthTestSupport {

    /** 测试夹具统一保留显式 null，才能覆盖 JSON 里写了 "字段": null 的情况。 */
    static final Gson GSON = new GsonBuilder().serializeNulls().setPrettyPrinting().create();

    static final String NAME = "UnitTestPlayer";
    static final String UUID = "00000000-0000-0000-0000-000000000001";
    static final String XUID = "1234567890";
    static final String ACCESS = "fake-access-token-for-unit-test";
    static final String REFRESH = "fake-refresh-token-for-unit-test";
    static final long ACQUIRED_AT = 1700000000000L;

    private AuthTestSupport() {
    }

    static AccountStore.StoredAccount microsoftAccount() {
        return new AccountStore.StoredAccount("microsoft", NAME, UUID, ACCESS, REFRESH, XUID, ACQUIRED_AT);
    }

    static AccountStore.StoredAccount account(String type, String accessToken, String refreshToken) {
        return new AccountStore.StoredAccount(type, NAME, UUID, accessToken, refreshToken, XUID, ACQUIRED_AT);
    }

    static Path newStorePath(Path home) {
        return home.resolve(".nullpointer").resolve("account.json");
    }

    static Path legacyStorePath(Path home) {
        return home.resolve(".ylauncher").resolve("account.json");
    }

    static void write(Path file, String content) throws IOException {
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    static void write(Path file, byte[] content) throws IOException {
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Files.write(file, content);
    }

    static String text(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    static byte[] bytes(Path file) throws IOException {
        return Files.readAllBytes(file);
    }

    /** 账号目录里跨进程锁文件只用于互斥，不含账号数据，可以长期存在。 */
    static boolean isAccountLockFile(Path file) {
        Path name = file.getFileName();
        if (name == null) {
            return false;
        }
        String text = name.toString();
        return "account.lock".equals(text) || "account-refresh.lock".equals(text);
    }

    /** 账号目录里不含凭据的状态 / 一次性迁移标记文件，可以长期存在。 */
    static boolean isAccountStateFile(Path file) {
        Path name = file.getFileName();
        if (name == null) {
            return false;
        }
        String text = name.toString();
        return "account.state.json".equals(text)
                || text.matches("account\\.state\\.json[0-9]+\\.tmp")
                || ".legacy-config-pending".equals(text)
                || ".legacy-account-pending".equals(text);
    }

    /** 账号目录里不属于账号数据 / 临时文件的辅助文件：跨进程锁与状态 / 迁移标记。 */
    static boolean isAccountMetadataFile(Path file) {
        return isAccountLockFile(file) || isAccountStateFile(file);
    }

    /** 列出账号目录里的账号数据 / 临时文件，排除两把锁文件与不含凭据的状态 / 标记文件。 */
    static List<Path> accountDirEntries(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> !isAccountMetadataFile(p)).toList();
        }
    }

    static boolean allZero(byte[] data) {
        if (data == null) {
            return false;
        }
        for (byte b : data) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    static String sealedBase64(AccountCipher cipher, String tokenJson) throws AccountStoreException {
        return Base64.getEncoder().encodeToString(cipher.protect(tokenJson.getBytes(StandardCharsets.UTF_8)));
    }

    /** 合法 v2 结构的 JsonObject；测试按需删改字段。 */
    static JsonObject v2Object(String sealed) {
        JsonObject o = new JsonObject();
        o.addProperty("version", 2);
        o.addProperty("protection", "dpapi");
        o.addProperty("type", "microsoft");
        o.addProperty("name", NAME);
        o.addProperty("uuid", UUID);
        o.addProperty("xuid", XUID);
        o.addProperty("acquiredAtMillis", ACQUIRED_AT);
        o.addProperty("sealed", sealed);
        return o;
    }

    static String v2Json(FakeCipher cipher, String tokenJson) throws AccountStoreException {
        return GSON.toJson(v2Object(sealedBase64(cipher, tokenJson)));
    }

    static String defaultTokenJson() {
        return "{\"accessToken\":\"" + ACCESS + "\",\"refreshToken\":\"" + REFRESH + "\"}";
    }

    static JsonObject legacyObject(AccountStore.StoredAccount account) {
        JsonObject o = new JsonObject();
        o.addProperty("type", account.type());
        o.addProperty("name", account.name());
        o.addProperty("uuid", account.uuid());
        o.addProperty("accessToken", account.accessToken());
        o.addProperty("refreshToken", account.refreshToken());
        o.addProperty("xuid", account.xuid());
        o.addProperty("acquiredAtMillis", account.acquiredAtMillis());
        return o;
    }

    static String legacyJson(AccountStore.StoredAccount account) {
        return GSON.toJson(legacyObject(account));
    }

    /** 断言错误信息不泄露任何凭据或密文片段。 */
    static void assertNoSecret(String message, String sealed) {
        if (message == null) {
            return;
        }
        String lower = message.toLowerCase();
        if (lower.contains(ACCESS.toLowerCase()) || lower.contains(REFRESH.toLowerCase())
                || (sealed != null && !sealed.isEmpty() && message.contains(sealed))) {
            throw new AssertionError("提示信息泄露了凭据内容：" + message);
        }
    }
}
