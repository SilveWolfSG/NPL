package com.yjx.launcher.ui;

import com.yjx.launcher.launch.LaunchScript;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 脚本运行期入口的错误路径测试：非法参数、缺版本、缺正版账号/凭据损坏、离线名为空，
 * 都必须安全输出可读原因并非零退出；全程不联网、不写真实用户目录、不启动 JavaFX。
 */
class ScriptLaunchRunnerTest {

    private static final String FAKE_VERSION = "1.20.1";

    @TempDir
    Path tempDir;

    private String previousHome;
    private String previousUserName;
    private Path home;
    private Path gameRoot;

    @BeforeEach
    void setUp() throws IOException {
        previousHome = System.getProperty("user.home");
        previousUserName = System.getProperty("user.name");
        home = tempDir.resolve("home");
        Files.createDirectories(home);
        System.setProperty("user.home", home.toString());
        gameRoot = tempDir.resolve("MC 启动器开发").resolve(".minecraft");
        Files.createDirectories(gameRoot);
    }

    @AfterEach
    void tearDown() throws IOException {
        if (previousHome == null) {
            System.clearProperty("user.home");
        } else {
            System.setProperty("user.home", previousHome);
        }
        if (previousUserName == null) {
            System.clearProperty("user.name");
        } else {
            System.setProperty("user.name", previousUserName);
        }
    }

    private void writeMinimalVersionJson(String versionId) throws IOException {
        Path dir = gameRoot.resolve("versions").resolve(versionId);
        Files.createDirectories(dir);
        // 只验证运行期入口在拉起游戏之前的前置检查；内容不必是完整可启动的版本
        Files.writeString(dir.resolve(versionId + ".json"), "{}", StandardCharsets.UTF_8);
    }

    private record Result(int code, String out, String err) {
    }

    private static Result run(String... args) {
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        int code;
        try (PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
             PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8)) {
            code = ScriptLaunchRunner.run(args, err, out);
        }
        return new Result(code, outBytes.toString(StandardCharsets.UTF_8),
                errBytes.toString(StandardCharsets.UTF_8));
    }

    @Test
    void invalidArgumentsExitNonZeroWithReadableReason() {
        Result badMode = run(LaunchScript.FLAG, "--mode=weird", "--game-dir", gameRoot.toString(),
                "--version", FAKE_VERSION);
        assertEquals(ScriptLaunchRunner.EXIT_BAD_ARGS, badMode.code());
        assertTrue(badMode.out().isEmpty());
        assertTrue(badMode.err().contains("启动失败"));
        assertTrue(badMode.err().contains("启动模式无效"));

        Result unknown = run(LaunchScript.FLAG, "--mode=offline", "--game-dir", gameRoot.toString(),
                "--version", FAKE_VERSION, "--token=FAKE-SECRET-VALUE");
        assertEquals(ScriptLaunchRunner.EXIT_BAD_ARGS, unknown.code());
        assertFalse(unknown.err().contains("FAKE-SECRET-VALUE"), "错误输出不应回显不认识的参数值");

        Result missingValue = run(LaunchScript.FLAG, "--mode=offline", "--game-dir", gameRoot.toString(),
                "--version");
        assertEquals(ScriptLaunchRunner.EXIT_BAD_ARGS, missingValue.code());

        Result badPath = run(LaunchScript.FLAG, "--mode=offline", "--game-dir", "D:\\bad\"quote\\mc",
                "--version", FAKE_VERSION);
        assertEquals(ScriptLaunchRunner.EXIT_BAD_ARGS, badPath.code());
        assertTrue(badPath.err().contains("游戏目录"));
    }

    @Test
    void missingGameDirOrVersionExitsNonZero() {
        Result missingDir = run(LaunchScript.FLAG, "--mode=offline", "--game-dir",
                tempDir.resolve("no-such-game-dir").toString(), "--version", FAKE_VERSION);
        assertEquals(ScriptLaunchRunner.EXIT_LAUNCH_FAILED, missingDir.code());
        assertTrue(missingDir.out().isEmpty());
        assertTrue(missingDir.err().contains("游戏目录不存在"));

        Result missingVersion = run(LaunchScript.FLAG, "--mode=offline", "--game-dir", gameRoot.toString(),
                "--version", FAKE_VERSION);
        assertEquals(ScriptLaunchRunner.EXIT_LAUNCH_FAILED, missingVersion.code());
        assertTrue(missingVersion.out().isEmpty());
        assertTrue(missingVersion.err().contains("找不到版本 " + FAKE_VERSION));
        assertTrue(missingVersion.err().contains(FAKE_VERSION + ".json"));
    }

    @Test
    void premiumModeWithoutSavedAccountFailsInsteadOfFallingBackToOffline() throws Exception {
        writeMinimalVersionJson(FAKE_VERSION);
        Result result = run(LaunchScript.FLAG, "--mode=premium", "--game-dir", gameRoot.toString(),
                "--version", FAKE_VERSION);

        assertEquals(ScriptLaunchRunner.EXIT_ACCOUNT, result.code());
        assertTrue(result.out().isEmpty(), "身份没解析成功就不应进入启动阶段");
        assertTrue(result.err().contains("正版模式"));
        assertTrue(result.err().contains("不会自动改用离线身份"));
        assertFalse(result.err().toLowerCase().contains("offline"), "不能出现悄悄回退离线的迹象");
        assertFalse(Files.exists(gameRoot.resolve("versions").resolve(FAKE_VERSION).resolve("launch.bat")));
    }

    @Test
    void premiumModeWithCorruptAccountFileFailsWithoutLeakingSecrets() throws Exception {
        writeMinimalVersionJson(FAKE_VERSION);
        Path account = home.resolve(".nullpointer").resolve("account.json");
        Files.createDirectories(account.getParent());
        Files.writeString(account, "{not-valid-json FAKE-ACCESS-TOKEN-H1", StandardCharsets.UTF_8);

        Result result = run(LaunchScript.FLAG, "--mode=premium", "--game-dir", gameRoot.toString(),
                "--version", FAKE_VERSION);

        assertEquals(ScriptLaunchRunner.EXIT_ACCOUNT, result.code());
        assertTrue(result.out().isEmpty());
        assertTrue(result.err().contains("读取已保存的正版凭据失败"));
        assertTrue(result.err().contains("不会自动改用离线身份"));
        assertFalse(result.err().contains("FAKE-ACCESS-TOKEN-H1"));
    }

    @Test
    void offlineModeWithEmptyUsernameExitsNonZero() throws Exception {
        writeMinimalVersionJson(FAKE_VERSION);
        // 临时用户目录没有 offlineUsername 配置，系统用户名也为空 → 明确报错，不用默认名顶替
        System.setProperty("user.name", "   ");
        Result result = run(LaunchScript.FLAG, "--mode=offline", "--game-dir", gameRoot.toString(),
                "--version", FAKE_VERSION);

        assertEquals(ScriptLaunchRunner.EXIT_ACCOUNT, result.code());
        assertTrue(result.out().isEmpty());
        assertTrue(result.err().contains("没有配置离线用户名"));
    }

    @Test
    void awaitExitPassesThroughGameExitCode() throws Exception {
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        try (PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8)) {
            Process seven = new ProcessBuilder("cmd.exe", "/c", "exit", "7")
                    .redirectErrorStream(true).start();
            assertEquals(7, ScriptLaunchRunner.awaitExit(seven, err));
            Process zero = new ProcessBuilder("cmd.exe", "/c", "exit", "0")
                    .redirectErrorStream(true).start();
            assertEquals(0, ScriptLaunchRunner.awaitExit(zero, err));
        }
        assertEquals("", errBytes.toString(StandardCharsets.UTF_8));
    }
}
