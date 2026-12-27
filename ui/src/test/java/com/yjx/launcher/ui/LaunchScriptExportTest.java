package com.yjx.launcher.ui;

import com.yjx.launcher.auth.AccountInfo;
import com.yjx.launcher.auth.AccountStore;
import com.yjx.launcher.launch.LaunchScript;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 导出脚本的界面层测试：用临时 user.home + 假账号（明显假值）驱动真实的
 * {@link LaunchController#writeLaunchScript(String)}，对最终落盘的 launch.bat 断言。
 * 不触碰真实用户目录、不联网、不启动 JavaFX 窗口。
 */
class LaunchScriptExportTest {

    private static final String FAKE_ACCESS = "fake-access-token-for-script-export-test";
    private static final String FAKE_REFRESH = "fake-refresh-token-for-script-export-test";
    private static final String FAKE_PREMIUM_NAME = "SampleA";
    private static final String FAKE_OFFLINE_NAME = "OfflineNameH1";
    private static final String FAKE_UUID = "00000000-0000-0000-0000-000000000001";
    private static final String FAKE_XUID = "1234567890";

    @TempDir
    Path tempDir;

    private String previousHome;
    private String previousAppPath;
    private Path home;
    private Path gameRoot;
    private Path entry;

    @BeforeEach
    void setUp() throws IOException {
        previousHome = System.getProperty("user.home");
        previousAppPath = System.getProperty(ScriptLaunchEntry.APP_PATH_PROPERTY);
        home = tempDir.resolve("home");
        Files.createDirectories(home);
        System.setProperty("user.home", home.toString());
        gameRoot = tempDir.resolve("MC 启动器开发").resolve(".minecraft");
        Path versionDir = gameRoot.resolve("versions").resolve("1.20.1");
        Files.createDirectories(versionDir);
        Files.writeString(versionDir.resolve("1.20.1.json"),
                "{\"id\":\"1.20.1\",\"type\":\"release\"}", StandardCharsets.UTF_8);
        entry = tempDir.resolve("Program Files").resolve("NPL 启动器").resolve("NPL.exe");
        Files.createDirectories(entry.getParent());
        Files.writeString(entry, "fake launcher entry for tests", StandardCharsets.UTF_8);
        System.setProperty(ScriptLaunchEntry.APP_PATH_PROPERTY, entry.toString());
    }

    @AfterEach
    void tearDown() {
        if (previousHome == null) {
            System.clearProperty("user.home");
        } else {
            System.setProperty("user.home", previousHome);
        }
        if (previousAppPath == null) {
            System.clearProperty(ScriptLaunchEntry.APP_PATH_PROPERTY);
        } else {
            System.setProperty(ScriptLaunchEntry.APP_PATH_PROPERTY, previousAppPath);
        }
    }

    private void saveFakeMicrosoftAccount() throws Exception {
        AccountStore.save(new AccountStore.StoredAccount("microsoft", FAKE_PREMIUM_NAME, FAKE_UUID,
                FAKE_ACCESS, FAKE_REFRESH, FAKE_XUID, System.currentTimeMillis()));
    }

    private LaunchController newController(boolean preferOffline) {
        LaunchController controller = new LaunchController(gameRoot, FAKE_OFFLINE_NAME, 2048);
        controller.setPreferOffline(preferOffline);
        return controller;
    }

    private static void assertNoCredentialOrIdentity(String text) {
        assertFalse(text.contains(FAKE_ACCESS), "脚本不应含 access token");
        assertFalse(text.contains(FAKE_REFRESH), "脚本不应含 refresh token");
        assertFalse(text.contains(FAKE_PREMIUM_NAME), "脚本不应含正版用户名");
        assertFalse(text.contains(FAKE_OFFLINE_NAME), "脚本不应含离线用户名");
        assertFalse(text.contains(FAKE_UUID), "脚本不应含账号 UUID");
        assertFalse(text.contains(FAKE_XUID), "脚本不应含 xuid");
        assertFalse(text.contains("fake-access-token"));
        assertFalse(text.contains("fake-refresh-token"));
        assertFalse(text.contains("FAKE-ACCESS"));
        assertFalse(text.contains("accessToken"));
        assertFalse(text.contains("refreshToken"));
        assertFalse(text.contains("auth_access_token"));
        assertFalse(text.contains("auth_session"));
        assertFalse(text.contains("authorization"));
        assertFalse(text.contains("${"));
    }

    @Test
    void savedPremiumInPremiumModeExportsPremiumFlagWithoutAnyCredentials() throws Exception {
        saveFakeMicrosoftAccount();
        Path target = gameRoot.resolve("versions").resolve("1.20.1").resolve("launch.bat");
        Files.writeString(target, "@echo off\r\nrem OLD-TARGET-CONTENT-FAKE\r\n", StandardCharsets.UTF_8);
        Path otherDir = gameRoot.resolve("versions").resolve("other-version");
        Files.createDirectories(otherDir);
        Path otherScript = otherDir.resolve("launch.bat");
        Files.writeString(otherScript, "rem OLD-OTHER-SCRIPT-FAKE\r\n", StandardCharsets.UTF_8);

        try (LaunchController controller = newController(false)) {
            assertEquals(LaunchScript.Mode.PREMIUM, controller.launchScriptMode());
            LaunchController.ExportedLaunchScript exported = controller.writeLaunchScript("1.20.1");

            assertEquals(LaunchScript.Mode.PREMIUM, exported.mode());
            assertEquals(target, exported.script());
            String text = Files.readString(target, StandardCharsets.UTF_8);
            assertEquals(exported.content(), text);

            // 正版模式：入口/版本/游戏目录/模式都在脚本里
            assertTrue(text.startsWith("@echo off\r\n"));
            assertTrue(text.contains("chcp 65001 >nul\r\n"));
            assertTrue(text.contains("cd /d \"" + gameRoot + "\"\r\n"));
            assertTrue(text.contains("\"" + entry + "\" --npl-script-launch --mode=premium --game-dir \""
                    + gameRoot + "\" --version \"1.20.1\"\r\n"));
            assertTrue(text.contains("pause\r\n"));
            assertTrue(text.endsWith("exit /b %NPL_EXIT%\r\n"));

            // 绝不能带出正版令牌、离线/正版用户名、UUID，也不能带旧版那种展开后的 java 命令
            assertNoCredentialOrIdentity(text);
            assertFalse(text.contains("OLD-TARGET-CONTENT-FAKE"), "同路径的旧导出目标应被覆盖");
            assertFalse(text.contains("java.exe"));
            assertFalse(text.contains("javaw"));
            assertFalse(text.contains("-cp"));
            assertFalse(text.contains("--accessToken"));
            assertFalse(text.contains("--username"));
            assertTrue(text.length() < 1200, "脚本应保持短小，实际长度=" + text.length());

            // 其他版本的旧脚本不扫描、不改写、不删除
            assertEquals("rem OLD-OTHER-SCRIPT-FAKE\r\n", Files.readString(otherScript, StandardCharsets.UTF_8));
            // 假账号只落在临时用户目录
            assertTrue(Files.isRegularFile(home.resolve(".nullpointer").resolve("account.json")));
        }
    }

    @Test
    void savedPremiumButOfflinePreferredExportsOfflineModeWithoutCredentials() throws Exception {
        saveFakeMicrosoftAccount();
        Path target = gameRoot.resolve("versions").resolve("1.20.1").resolve("launch.bat");

        try (LaunchController controller = newController(true)) {
            assertEquals(LaunchScript.Mode.OFFLINE, controller.launchScriptMode());
            LaunchController.ExportedLaunchScript exported = controller.writeLaunchScript("1.20.1");

            assertEquals(LaunchScript.Mode.OFFLINE, exported.mode());
            String text = Files.readString(target, StandardCharsets.UTF_8);
            assertTrue(text.contains("--npl-script-launch --mode=offline --game-dir \""));
            assertFalse(text.contains("--mode=premium"));
            assertNoCredentialOrIdentity(text);
            // 离线脚本同样不写离线用户名：运行期由启动器读当前配置
            assertFalse(text.contains(FAKE_OFFLINE_NAME));
        }
    }

    @Test
    void pureOfflineWithoutSavedAccountExportsOfflineMode() throws Exception {
        Path target = gameRoot.resolve("versions").resolve("1.20.1").resolve("launch.bat");
        try (LaunchController controller = newController(false)) {
            assertNull(controller.savedMicrosoftAccount(), "临时用户目录里没有保存正版账号");
            assertEquals(LaunchScript.Mode.OFFLINE, controller.launchScriptMode());
            LaunchController.ExportedLaunchScript exported = controller.writeLaunchScript("1.20.1");

            assertEquals(LaunchScript.Mode.OFFLINE, exported.mode());
            String text = Files.readString(target, StandardCharsets.UTF_8);
            assertTrue(text.contains("--npl-script-launch --mode=offline --game-dir \""));
            assertFalse(text.contains("--mode=premium"));
            assertNoCredentialOrIdentity(text);
            assertFalse(text.contains(FAKE_OFFLINE_NAME));
            assertFalse(text.contains("SampleA"));
        }
    }

    @Test
    void pureOfflineWithOfflinePreferenceAlsoExportsOfflineMode() throws Exception {
        try (LaunchController controller = newController(true)) {
            assertEquals(LaunchScript.Mode.OFFLINE, controller.launchScriptMode());
            LaunchController.ExportedLaunchScript exported = controller.writeLaunchScript("1.20.1");
            assertEquals(LaunchScript.Mode.OFFLINE, exported.mode());
            assertTrue(exported.content().contains("--mode=offline"));
            assertNoCredentialOrIdentity(exported.content());
        }
    }

    @Test
    void isolatedVersionCdsToVersionDirButPassesGameRoot() throws Exception {
        String versionId = "1.20.1-Fabric 0.15.11";
        Path versionDir = gameRoot.resolve("versions").resolve(versionId);
        Files.createDirectories(versionDir.resolve("mods"));
        Files.writeString(versionDir.resolve(versionId + ".json"),
                "{\"id\":\"" + versionId + "\",\"type\":\"release\"}", StandardCharsets.UTF_8);

        try (LaunchController controller = newController(false)) {
            Path isolated = controller.versionGameDir(versionId);
            assertEquals(versionDir, isolated, "带 mods 的版本走版本隔离目录");
            LaunchController.ExportedLaunchScript exported = controller.writeLaunchScript(versionId);
            String text = Files.readString(exported.script(), StandardCharsets.UTF_8);

            // cd 到实际工作目录（隔离目录），但传给启动器入口的是游戏根目录，运行期再定位版本
            assertTrue(text.contains("cd /d \"" + isolated + "\"\r\n"));
            assertTrue(text.contains("--game-dir \"" + gameRoot + "\""));
            assertTrue(text.contains("--version \"" + versionId + "\""));
            assertTrue(text.contains("\"" + entry + "\""));
            assertNoCredentialOrIdentity(text);
        }
    }

    @Test
    void exportFailsClearlyWhenLauncherEntryIsUnavailable() throws Exception {
        Path target = gameRoot.resolve("versions").resolve("1.20.1").resolve("launch.bat");
        try (LaunchController controller = newController(false)) {
            System.clearProperty(ScriptLaunchEntry.APP_PATH_PROPERTY);
            IOException missingProperty = assertThrows(IOException.class,
                    () -> controller.writeLaunchScript("1.20.1"));
            assertTrue(missingProperty.getMessage().contains("无法定位启动器程序入口"));
            assertTrue(missingProperty.getMessage().contains("jpackage.app-path"));
            assertFalse(Files.exists(target), "定位不到启动器入口时不应写出脚本");

            System.setProperty(ScriptLaunchEntry.APP_PATH_PROPERTY,
                    tempDir.resolve("not-here").resolve("NPL.exe").toString());
            IOException missingFile = assertThrows(IOException.class,
                    () -> controller.writeLaunchScript("1.20.1"));
            assertTrue(missingFile.getMessage().contains("找不到启动器程序入口"));
            assertFalse(Files.exists(target));
        }
    }

    @Test
    void exportFailsWithoutTouchingDiskWhenVersionMissingOrIdInvalid() throws Exception {
        try (LaunchController controller = newController(false)) {
            IOException missing = assertThrows(IOException.class,
                    () -> controller.writeLaunchScript("9.9.9"));
            assertTrue(missing.getMessage().contains("还没安装"));
            assertFalse(Files.exists(gameRoot.resolve("versions").resolve("9.9.9").resolve("launch.bat")));

            IOException invalid = assertThrows(IOException.class,
                    () -> controller.writeLaunchScript("..\\evil"));
            assertFalse(Files.exists(gameRoot.resolve("evil").resolve("launch.bat")));
            assertFalse(Files.exists(gameRoot.resolve("versions").resolve("evil").resolve("launch.bat")));
        }
    }

    @Test
    void launcherEntryResolutionValidatesJpackageProperty() throws Exception {
        Path resolved = ScriptLaunchEntry.resolve();
        assertEquals(entry.toAbsolutePath().normalize(), resolved);
        assertThrows(IOException.class, () -> ScriptLaunchEntry.resolve(null));
        assertThrows(IOException.class, () -> ScriptLaunchEntry.resolve("   "));
        assertThrows(IOException.class, () -> ScriptLaunchEntry.resolve("relative\\NPL.exe"));
        IOException missing = assertThrows(IOException.class,
                () -> ScriptLaunchEntry.resolve(tempDir.resolve("missing").resolve("NPL.exe").toString()));
        assertTrue(missing.getMessage().contains("找不到启动器程序入口"));
    }
}
