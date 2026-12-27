package com.yjx.launcher.ui;

import com.yjx.launcher.launch.LaunchBuilder;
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
 * 运行期辅助逻辑：离线名解析、按当前启动器配置组装 LaunchOptions、错误文本脱敏。
 * 全部使用临时 user.home 的假配置，不触碰真实配置目录。
 */
class ScriptLaunchSupportTest {

    @TempDir
    Path tempDir;

    private String previousHome;
    private Path home;
    private Path gameRoot;

    @BeforeEach
    void setUp() throws IOException {
        previousHome = System.getProperty("user.home");
        home = tempDir.resolve("home");
        Files.createDirectories(home);
        System.setProperty("user.home", home.toString());
        gameRoot = tempDir.resolve("MC 启动器开发").resolve(".minecraft");
        Files.createDirectories(gameRoot);
    }

    @AfterEach
    void tearDown() {
        if (previousHome == null) {
            System.clearProperty("user.home");
        } else {
            System.setProperty("user.home", previousHome);
        }
    }

    @Test
    void resolveOfflineUsernamePrefersConfiguredNameAndRejectsBlank() {
        assertEquals("ConfiguredName", ScriptLaunchSupport.resolveOfflineUsername("ConfiguredName", "WindowsUser"));
        assertEquals("TrimmedName", ScriptLaunchSupport.resolveOfflineUsername("  TrimmedName  ", "WindowsUser"));
        assertEquals("WindowsUser", ScriptLaunchSupport.resolveOfflineUsername(null, "WindowsUser"));
        assertEquals("WindowsUser", ScriptLaunchSupport.resolveOfflineUsername("   ", "WindowsUser"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> ScriptLaunchSupport.resolveOfflineUsername("  ", "  "));
        assertTrue(e.getMessage().contains("离线用户名"));
        assertThrows(IllegalArgumentException.class,
                () -> ScriptLaunchSupport.resolveOfflineUsername(null, null));
    }

    @Test
    void redactRemovesSecretsAndBlankSecretsAreIgnored() {
        assertEquals("before *** after", ScriptLaunchSupport.redact("before FAKE-TOKEN-123 after", "FAKE-TOKEN-123"));
        assertEquals("x *** y ***", ScriptLaunchSupport.redact("x AA y BB", "AA", "BB"));
        assertEquals("unchanged", ScriptLaunchSupport.redact("unchanged", (String) null));
        assertEquals("unchanged", ScriptLaunchSupport.redact("unchanged"));
        assertEquals("", ScriptLaunchSupport.redact(null, "AA"));
        assertEquals("***", ScriptLaunchSupport.redact("FAKE-ACCESS", "FAKE-ACCESS"));
    }

    @Test
    void launchOptionsReadsCurrentGlobalLaunchSettings() throws IOException {
        Path configDir = home.resolve(".nullpointer");
        Files.createDirectories(configDir);
        Files.writeString(configDir.resolve("launcher.properties"), String.join("\n",
                "memoryMb=3072",
                "ramMode=custom",
                "gcMode=0",
                "jvmArgs=-Dcustom.flag=1 -Ddemo.name=NullPointer",
                "gameArgs=--customArg=1",
                "highPerformanceGpu=false",
                "processPriority=high",
                "windowType=custom",
                "windowWidth=1280",
                "windowHeight=720"), StandardCharsets.UTF_8);

        LaunchBuilder.LaunchOptions options = ScriptLaunchSupport.launchOptions(gameRoot, "1.20.1");

        assertNull(options.javaPath(), "java 路径由 LauncherService 在启动时挑选，不在这里扫描");
        assertEquals(3072, options.maxMemoryMb());
        assertEquals(0, options.gcMode());
        assertEquals("-Dcustom.flag=1 -Ddemo.name=NullPointer", options.jvmArgs());
        assertEquals("--customArg=1", options.gameArgs());
        assertFalse(options.highPerformanceGpu());
        assertEquals("high", options.processPriority());
        assertEquals(1280, options.width());
        assertEquals(720, options.height());
        assertFalse(options.fullscreen());
    }

    @Test
    void launchOptionsHonorsVersionSpecificOverrides() throws IOException {
        Path configDir = home.resolve(".nullpointer");
        Files.createDirectories(configDir);
        Files.writeString(configDir.resolve("launcher.properties"), String.join("\n",
                "memoryMb=3072",
                "ramMode=custom",
                "gcMode=4",
                "jvmArgs=-Dglobal=1",
                "gameArgs=--globalArg",
                "highPerformanceGpu=true",
                "processPriority=normal",
                "windowType=default"), StandardCharsets.UTF_8);
        Path versionSettings = configDir.resolve("version-settings");
        Files.createDirectories(versionSettings);
        Files.writeString(versionSettings.resolve("1.20.1.properties"), String.join("\n",
                "ramMode=custom",
                "memoryMb=1536",
                "gcMode=2",
                "jvmArgs=-Dversion.only=1",
                "gameArgs=--versionArg",
                "highPerformanceGpu=false",
                "processPriority=low",
                "windowType=custom",
                "windowWidth=1024",
                "windowHeight=600"), StandardCharsets.UTF_8);

        LaunchBuilder.LaunchOptions options = ScriptLaunchSupport.launchOptions(gameRoot, "1.20.1");

        assertEquals(1536, options.maxMemoryMb());
        assertEquals(2, options.gcMode(), "版本级 GC 档位应覆盖全局");
        assertEquals("-Dversion.only=1", options.jvmArgs());
        assertEquals("--versionArg", options.gameArgs());
        assertFalse(options.highPerformanceGpu());
        assertEquals("low", options.processPriority());
        assertEquals(1024, options.width());
        assertEquals(600, options.height());
    }
}
