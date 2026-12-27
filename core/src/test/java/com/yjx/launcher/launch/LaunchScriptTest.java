package com.yjx.launcher.launch;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 导出脚本纯文本与运行期参数解析的单元测试（不触碰真实账号、配置或网络）。
 */
class LaunchScriptTest {

    private static final String ENTRY = "C:\\Program Files\\NullPointer 启动器\\NPL.exe";
    private static final String ROOT = "D:\\MC 启动器开发\\.minecraft";
    private static final String FAKE_ACCESS_TOKEN = "FAKE-ACCESS-TOKEN-H1-NOT-REAL";
    private static final String FAKE_REFRESH_TOKEN = "FAKE-REFRESH-TOKEN-H1-NOT-REAL";
    private static final String FAKE_PREMIUM_NAME = "SampleA";
    private static final String FAKE_OFFLINE_NAME = "OfflinePlayerH1";

    private static LaunchScript.Spec spec(String entry, String workingDir, String gameDir,
                                          String versionId, LaunchScript.Mode mode) {
        return new LaunchScript.Spec(Paths.get(entry), Paths.get(workingDir), Paths.get(gameDir),
                versionId, mode);
    }

    private static LaunchScript.Spec premiumSpec() {
        return spec(ENTRY, ROOT, ROOT, "1.20.1", LaunchScript.Mode.PREMIUM);
    }

    private static void assertNoCredentialOrIdentity(String text) {
        assertFalse(text.contains(FAKE_ACCESS_TOKEN), "脚本不应含 access token");
        assertFalse(text.contains(FAKE_REFRESH_TOKEN), "脚本不应含 refresh token");
        assertFalse(text.contains(FAKE_PREMIUM_NAME), "脚本不应含正版用户名");
        assertFalse(text.contains(FAKE_OFFLINE_NAME), "脚本不应含离线用户名");
        assertFalse(text.contains("auth_access_token"));
        assertFalse(text.contains("auth_session"));
        assertFalse(text.contains("accessToken"));
        assertFalse(text.contains("refreshToken"));
        assertFalse(text.contains("authorization"), "脚本不应含 authorization 字样");
        assertFalse(text.contains("${"), "脚本不应含未展开的占位符");
    }

    @Test
    void premiumBatchContainsOnlyEntryVersionDirsAndMode() {
        String text = LaunchScript.renderBatch(premiumSpec());

        assertTrue(text.startsWith("@echo off\r\n"));
        assertTrue(text.contains("chcp 65001 >nul\r\n"));
        assertTrue(text.contains("cd /d \"" + ROOT + "\"\r\n"));
        assertTrue(text.contains("\"" + ENTRY + "\" --npl-script-launch --mode=premium --game-dir \""
                + ROOT + "\" --version \"1.20.1\"\r\n"), "调用启动器入口的命令行应完整且只带入口/版本/目录/模式");
        assertTrue(text.contains("set \"NPL_EXIT=%ERRORLEVEL%\"\r\n"));
        assertTrue(text.contains("if not \"%NPL_EXIT%\"==\"0\" (\r\n"));
        assertTrue(text.contains("pause\r\n"));
        assertTrue(text.endsWith("exit /b %NPL_EXIT%\r\n"));

        // 不再内嵌展开后的游戏命令：没有 java 路径、classpath、用户名或任何令牌占位符
        assertFalse(text.contains("java.exe"));
        assertFalse(text.contains("javaw"));
        assertFalse(text.contains("-cp "));
        assertFalse(text.contains("--accessToken"));
        assertFalse(text.contains("--username"));
        assertFalse(text.contains("${auth_access_token}"));
        assertNoCredentialOrIdentity(text);
        // 脚本应当很短：不随版本/Mod 数量膨胀
        assertTrue(text.length() < 1200, "脚本不应再内嵌长命令行，实际长度=" + text.length());
        // 统一 CRLF，没有裸 LF / 裸 CR
        String withoutCrlf = text.replace("\r\n", "");
        assertFalse(withoutCrlf.contains("\n"));
        assertFalse(withoutCrlf.contains("\r"));
    }

    @Test
    void offlineModeRendersOfflineFlagOnly() {
        String text = LaunchScript.renderBatch(spec(ENTRY, ROOT, ROOT, "1.20.1", LaunchScript.Mode.OFFLINE));
        assertTrue(text.contains("--npl-script-launch --mode=offline --game-dir "));
        assertFalse(text.contains("--mode=premium"));
        assertNoCredentialOrIdentity(text);
    }

    @Test
    void modeForFollowsOfflinePreferenceAndSavedPremiumAccount() {
        // 保存正版 + 没选离线 → 正版模式
        assertEquals(LaunchScript.Mode.PREMIUM, LaunchScript.modeFor(false, true));
        // 保存正版 + 选了离线 → 离线模式
        assertEquals(LaunchScript.Mode.OFFLINE, LaunchScript.modeFor(true, true));
        // 纯离线（preferOffline 可能是 false 也可能是 true）→ 离线模式
        assertEquals(LaunchScript.Mode.OFFLINE, LaunchScript.modeFor(false, false));
        assertEquals(LaunchScript.Mode.OFFLINE, LaunchScript.modeFor(true, false));
    }

    @Test
    void quotesPathsWithSpacesAndChinese() {
        String version = "1.20.1-Fabric 0.15.11";
        String work = ROOT + "\\versions\\" + version;
        String text = LaunchScript.renderBatch(spec(ENTRY, work, ROOT, version, LaunchScript.Mode.PREMIUM));

        assertTrue(text.contains("cd /d \"" + work + "\"\r\n"));
        assertTrue(text.contains("\"" + ENTRY + "\""));
        assertTrue(text.contains("--game-dir \"" + ROOT + "\""));
        assertTrue(text.contains("--version \"" + version + "\""));
        assertNoCredentialOrIdentity(text);
    }

    @Test
    void escapesPercentAndCmdMetacharacters() {
        String dir = "D:\\100% 游戏 & ^x !y\\mc";
        String entry = "C:\\Program Files (x86)\\100% NPL\\NPL.exe";
        String version = "1.20%测试 & more";
        String text = LaunchScript.renderBatch(spec(entry, dir, dir, version, LaunchScript.Mode.OFFLINE));

        // 批处理里 % 必须双写，否则会被 cmd 当变量展开；特殊字符交给双引号保护
        assertTrue(text.contains("cd /d \"D:\\100%% 游戏 & ^x !y\\mc\"\r\n"));
        assertTrue(text.contains("\"C:\\Program Files (x86)\\100%% NPL\\NPL.exe\""));
        assertTrue(text.contains("--game-dir \"D:\\100%% 游戏 & ^x !y\\mc\""));
        assertTrue(text.contains("--version \"1.20%%测试 & more\""));

        // 参数里的 % 双写、含空格/特殊字符的加引号；不需要引号的原样输出
        assertEquals("plain", LaunchScript.quoteBatchArgument("plain"));
        assertEquals("\"a b\"", LaunchScript.quoteBatchArgument("a b"));
        assertEquals("\"a&b\"", LaunchScript.quoteBatchArgument("a&b"));
        assertEquals("\"a|b<c>d^e(f)\"", LaunchScript.quoteBatchArgument("a|b<c>d^e(f)"));
        assertEquals("a%%PATH%%b", LaunchScript.quoteBatchArgument("a%PATH%b"));
        assertEquals("\"a%%PATH%% b\"", LaunchScript.quoteBatchArgument("a%PATH% b"));
        // 结尾反斜杠要翻倍，否则会把收尾引号转义掉
        assertEquals("\"D:\\dir with space\\\\\"", LaunchScript.quoteBatchArgument("D:\\dir with space\\"));
        // 命令行往返后仍是原来的值
        List<String> argv = LaunchScript.launcherArgs(spec(entry, dir, dir, version, LaunchScript.Mode.OFFLINE));
        LaunchScript.LaunchRequest parsed = LaunchScript.parseArgs(
                argv.subList(1, argv.size()).toArray(new String[0]));
        assertEquals(Paths.get(dir), parsed.gameDir());
        assertEquals(version, parsed.versionId());
        assertEquals(LaunchScript.Mode.OFFLINE, parsed.mode());
    }

    @Test
    void driveRootTrailingBackslashIsHandled() {
        String text = LaunchScript.renderBatch(spec(ENTRY, "D:\\", "D:\\", "1.20.1", LaunchScript.Mode.OFFLINE));
        // cd 是 cmd 内建命令，不经过 CRT 的反斜杠转义
        assertTrue(text.contains("cd /d \"D:\\\"\r\n"));
        // 传给启动器入口的参数按 Windows 命令行规则把结尾反斜杠翻倍
        assertTrue(text.contains("--game-dir \"D:\\\\\""));
    }

    @Test
    void launcherArgsRoundTripThroughParserForBothModes() {
        for (LaunchScript.Mode mode : LaunchScript.Mode.values()) {
            LaunchScript.Spec spec = spec(ENTRY, ROOT, ROOT, "1.20.1-Fabric 0.15.11", mode);
            List<String> argv = LaunchScript.launcherArgs(spec);
            assertEquals(ENTRY, argv.get(0));
            assertEquals(LaunchScript.FLAG, argv.get(1));
            assertEquals("--mode=" + mode.flag(), argv.get(2));

            String[] runtimeArgs = argv.subList(1, argv.size()).toArray(new String[0]);
            assertTrue(LaunchScript.isScriptLaunch(runtimeArgs));
            LaunchScript.LaunchRequest request = LaunchScript.parseArgs(runtimeArgs);
            assertEquals(mode, request.mode());
            assertEquals(Paths.get(ROOT), request.gameDir());
            assertEquals("1.20.1-Fabric 0.15.11", request.versionId());
        }
    }

    @Test
    void parserAcceptsSeparateOptionsEqualsFormAndAnyOrder() {
        String dir = "D:\\MC 启动器开发\\游戏 目录\\.minecraft";
        LaunchScript.LaunchRequest separated = LaunchScript.parseArgs(new String[]{
                LaunchScript.FLAG, "--game-dir", dir, "--version", "1.20.1", "--mode", "offline"});
        assertEquals(LaunchScript.Mode.OFFLINE, separated.mode());
        assertEquals(Paths.get(dir), separated.gameDir());
        assertEquals("1.20.1", separated.versionId());

        LaunchScript.LaunchRequest equalsForm = LaunchScript.parseArgs(new String[]{
                LaunchScript.FLAG, "--mode=premium", "--game-dir=" + dir, "--version=1.20.1"});
        assertEquals(LaunchScript.Mode.PREMIUM, equalsForm.mode());
        assertEquals(Paths.get(dir), equalsForm.gameDir());
        assertEquals("1.20.1", equalsForm.versionId());
    }

    private static void assertInvalid(String[] args) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> LaunchScript.parseArgs(args));
        assertTrue(e.getMessage() != null && !e.getMessage().isBlank(), "错误信息应当可读");
    }

    @Test
    void parserRejectsInvalidAndIncompleteArguments() {
        assertInvalid(null);
        assertInvalid(new String[0]);
        assertInvalid(new String[]{"--mode=offline"});
        assertInvalid(new String[]{LaunchScript.FLAG});
        assertInvalid(new String[]{LaunchScript.FLAG, "--mode=weird", "--game-dir", ROOT, "--version", "1.0"});
        assertInvalid(new String[]{LaunchScript.FLAG, "--mode=offline", "--game-dir", ROOT});
        assertInvalid(new String[]{LaunchScript.FLAG, "--mode=offline", "--version", "1.0"});
        assertInvalid(new String[]{LaunchScript.FLAG, "--game-dir", ROOT, "--version", "1.0"});
        assertInvalid(new String[]{LaunchScript.FLAG, "--mode=", "--game-dir", ROOT, "--version", "1.0"});
        assertInvalid(new String[]{LaunchScript.FLAG, "--mode=offline", "--mode=premium",
                "--game-dir", ROOT, "--version", "1.0"});
        assertInvalid(new String[]{LaunchScript.FLAG, "--mode=offline", "--game-dir", ROOT,
                "--version", "1.0", "--version", "1.0"});
        assertInvalid(new String[]{LaunchScript.FLAG, "--mode=offline", "--game-dir", ROOT, "--version"});
        assertInvalid(new String[]{LaunchScript.FLAG, "--mode=offline", "--game-dir", "--version", "1.0"});
        // 不认识/重复的参数拒绝；错误信息不回显参数内容，避免误传的敏感值被打印出来
        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class,
                () -> LaunchScript.parseArgs(new String[]{LaunchScript.FLAG, "--mode=offline",
                        "--game-dir", ROOT, "--version", "1.0", "--token=FAKE-SECRET-VALUE"}));
        assertFalse(unknown.getMessage().contains("FAKE-SECRET-VALUE"));
        assertInvalid(new String[]{LaunchScript.FLAG, "--mode=offline", "--game-dir", "relative\\.minecraft",
                "--version", "1.0"});
        assertInvalid(new String[]{LaunchScript.FLAG, "--mode=offline", "--game-dir", "D:\\bad\"quote\\mc",
                "--version", "1.0"});
        assertInvalid(new String[]{LaunchScript.FLAG, "--mode=offline", "--game-dir", "D:\\bad\nline\\mc",
                "--version", "1.0"});
        assertInvalid(new String[]{LaunchScript.FLAG, "--mode=offline", "--game-dir", ROOT,
                "--version", "..\\evil"});
        assertInvalid(new String[]{LaunchScript.FLAG, "--mode=offline", "--game-dir", ROOT,
                "--version", "a/b"});
        assertInvalid(new String[]{LaunchScript.FLAG, "--mode=offline", "--game-dir", ROOT,
                "--version", "bad\"id"});
        assertInvalid(new String[]{LaunchScript.FLAG, "--mode=offline", "--game-dir", ROOT,
                "--version", ".."});
        assertInvalid(new String[]{LaunchScript.FLAG, "--mode=offline", "--game-dir", ROOT,
                "--version", " "});
    }

    @Test
    void specRejectsRelativeOrUnsafePathsAndBadMode() {
        assertThrows(IllegalArgumentException.class,
                () -> new LaunchScript.Spec(Paths.get("NPL.exe"), Paths.get(ROOT), Paths.get(ROOT),
                        "1.20.1", LaunchScript.Mode.PREMIUM));
        assertThrows(IllegalArgumentException.class,
                () -> new LaunchScript.Spec(Paths.get(ENTRY), Paths.get("relative\\mc"), Paths.get(ROOT),
                        "1.20.1", LaunchScript.Mode.PREMIUM));
        assertThrows(IllegalArgumentException.class,
                () -> new LaunchScript.Spec(null, Paths.get(ROOT), Paths.get(ROOT),
                        "1.20.1", LaunchScript.Mode.PREMIUM));
        assertThrows(IllegalArgumentException.class,
                () -> new LaunchScript.Spec(Paths.get(ENTRY), Paths.get(ROOT), Paths.get(ROOT),
                        "1.20.1", null));
        assertThrows(IllegalArgumentException.class,
                () -> new LaunchScript.Spec(Paths.get(ENTRY), Paths.get(ROOT), Paths.get(ROOT),
                        "..\\evil", LaunchScript.Mode.PREMIUM));
        assertThrows(IllegalArgumentException.class, () -> LaunchScript.validateVersionId(null));
        assertThrows(IllegalArgumentException.class, () -> LaunchScript.validateVersionId("  "));
        assertThrows(IllegalArgumentException.class, () -> LaunchScript.validateVersionId("a:b"));
    }

    @Test
    void isScriptLaunchOnlyRecognizesLeadingFlag() {
        assertFalse(LaunchScript.isScriptLaunch(null));
        assertFalse(LaunchScript.isScriptLaunch(new String[0]));
        assertFalse(LaunchScript.isScriptLaunch(new String[]{"--mode=offline"}));
        assertFalse(LaunchScript.isScriptLaunch(new String[]{"--mode=offline", LaunchScript.FLAG}));
        assertTrue(LaunchScript.isScriptLaunch(new String[]{LaunchScript.FLAG}));
        assertTrue(LaunchScript.isScriptLaunch(new String[]{LaunchScript.FLAG, "--mode=offline"}));
    }
}
