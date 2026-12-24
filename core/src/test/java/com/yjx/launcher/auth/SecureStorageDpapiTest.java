package com.yjx.launcher.auth;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecureStorageDpapiTest {

    @TempDir
    Path tempDir;

    private String previousHome;
    private Path home;

    @BeforeEach
    void setUp() throws IOException {
        previousHome = System.getProperty("user.home");
        home = tempDir.resolve("home");
        Files.createDirectories(home);
        System.setProperty("user.home", home.toString());
        AccountStore.resetCipherForTests();
    }

    @AfterEach
    void tearDown() {
        AccountStore.resetCipherForTests();
        if (previousHome == null) {
            System.clearProperty("user.home");
        } else {
            System.setProperty("user.home", previousHome);
        }
    }

    @Test
    void protectAndUnprotectRejectEmptyInputOnAnyPlatform() {
        AccountStoreException encrypt = assertThrows(AccountStoreException.class,
                () -> SecureStorage.DPAPI.protect(new byte[0]));
        assertEquals(AccountStoreException.Reason.ENCRYPT_FAILED, encrypt.reason());
        AccountStoreException encryptNull = assertThrows(AccountStoreException.class,
                () -> SecureStorage.DPAPI.protect(null));
        assertEquals(AccountStoreException.Reason.ENCRYPT_FAILED, encryptNull.reason());
        AccountStoreException decrypt = assertThrows(AccountStoreException.class,
                () -> SecureStorage.DPAPI.unprotect(new byte[0]));
        assertEquals(AccountStoreException.Reason.DECRYPT_FAILED, decrypt.reason());
        AccountStoreException decryptNull = assertThrows(AccountStoreException.class,
                () -> SecureStorage.DPAPI.unprotect(null));
        assertEquals(AccountStoreException.Reason.DECRYPT_FAILED, decryptNull.reason());
    }

    @Test
    void realDpapiSaveAndLoadRoundTrip() throws Exception {
        Assumptions.assumeTrue(SecureStorage.isWindows(), "Windows DPAPI 仅在 Windows 上可用");
        AccountStore.StoredAccount account = AuthTestSupport.microsoftAccount();

        AccountStore.save(account);

        Path file = AccountStore.storePath();
        assertTrue(file.toAbsolutePath().startsWith(home.toAbsolutePath()), "只能读写临时测试目录");
        assertTrue(Files.isRegularFile(file));
        String onDisk = Files.readString(file, StandardCharsets.UTF_8);
        assertFalse(onDisk.contains(AuthTestSupport.ACCESS));
        assertFalse(onDisk.contains(AuthTestSupport.REFRESH));
        assertTrue(onDisk.contains("\"version\": 2"));
        assertTrue(onDisk.contains("\"protection\": \"dpapi\""));
        assertTrue(onDisk.contains("\"sealed\""));

        AccountStore.LoadResult result = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, result.status(), "真实 DPAPI 往返读取失败：" + result.message());
        assertNull(result.message());
        assertNotNull(result.account());
        assertEquals(account, result.account());

        // 再读一次仍一致
        AccountStore.LoadResult again = AccountStore.load();
        assertEquals(AccountStore.LoadStatus.OK, again.status());
        assertEquals(account, again.account());
        assertTrue(AccountStore.storePath().toAbsolutePath().startsWith(home.toAbsolutePath()));
    }

    @Test
    void realDpapiProtectAndUnprotectDirectly() throws Exception {
        Assumptions.assumeTrue(SecureStorage.isWindows(), "Windows DPAPI 仅在 Windows 上可用");
        byte[] plain = ("{\"accessToken\":\"" + AuthTestSupport.ACCESS + "\"}").getBytes(StandardCharsets.UTF_8);
        byte[] blob = null;
        byte[] roundTrip = null;
        try {
            blob = SecureStorage.DPAPI.protect(plain);
            assertNotNull(blob);
            assertTrue(blob.length > plain.length);
            assertFalse(Arrays.equals(blob, plain), "密文不应与明文相同");
            String blobText = new String(blob, StandardCharsets.ISO_8859_1);
            assertFalse(blobText.contains(AuthTestSupport.ACCESS), "密文里不应出现明文令牌");

            roundTrip = SecureStorage.DPAPI.unprotect(blob);
            assertArrayEquals(plain, roundTrip);
        } finally {
            Arrays.fill(plain, (byte) 0);
            if (roundTrip != null) {
                Arrays.fill(roundTrip, (byte) 0);
            }
            if (blob != null) {
                Arrays.fill(blob, (byte) 0);
            }
        }
    }

    @Test
    void realDpapiReportsDecryptFailedForDamagedCiphertext() throws Exception {
        Assumptions.assumeTrue(SecureStorage.isWindows(), "Windows DPAPI 仅在 Windows 上可用");
        AccountStore.resetCipherForTests();
        byte[] random = "not-a-valid-dpapi-blob-fake".getBytes(StandardCharsets.UTF_8);
        String sealed = Base64.getEncoder().encodeToString(random);
        Path file = AuthTestSupport.newStorePath(home);
        AuthTestSupport.write(file, AuthTestSupport.GSON.toJson(AuthTestSupport.v2Object(sealed)));
        byte[] before = AuthTestSupport.bytes(file);

        AccountStore.LoadResult result = AccountStore.load();

        assertEquals(AccountStore.LoadStatus.DECRYPT_FAILED, result.status());
        assertNull(result.account());
        assertNotNull(result.message());
        assertFalse(result.message().isBlank());
        assertFalse(result.message().contains(AuthTestSupport.ACCESS));
        assertFalse(result.message().contains(sealed), "提示不应回显密文");
        assertArrayEquals(before, AuthTestSupport.bytes(file));
    }
}
