package com.yjx.launcher.launch;

import com.google.gson.Gson;
import com.yjx.launcher.LauncherPaths;
import com.yjx.launcher.auth.AccountInfo;
import com.yjx.launcher.install.Installer;
import com.yjx.launcher.model.VersionJson;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真实启动路径（{@link LaunchBuilder#buildCommand}）的参数组装不回退：
 * 旧版 {@code minecraftArguments}、现代 {@code arguments.game/jvm} 与自定义
 * {@code gameArgs/jvmArgs} 都正常进入启动 argv，{@code ${auth_access_token}} 在运行期
 * 用真实账号令牌替换；而导出的脚本文本里只有版本 id 与入口参数，不含令牌或这些游戏参数。
 */
class LaunchBuilderAuthArgsTest {

    private static final String FAKE_ACCESS_TOKEN = "FAKE-ACCESS-TOKEN-H1-NOT-REAL";
    private static final String FAKE_PLAYER = "SampleA";
    private static final AccountInfo PREMIUM = new AccountInfo(
            FAKE_PLAYER, "00000000000000000000000000000001", FAKE_ACCESS_TOKEN, "msa", "1234567890");

    @TempDir
    Path tempDir;

    private Installer.Installed installed(String id, String jsonText) {
        VersionJson json = new Gson().fromJson(jsonText, VersionJson.class);
        Path clientJar = tempDir.resolve("versions").resolve(id).resolve(id + ".jar");
        Path libJar = tempDir.resolve("libraries").resolve("demo").resolve("demo-1.0.jar");
        Path natives = tempDir.resolve("versions").resolve(id).resolve(id + "-natives");
        return new Installer.Installed(id, json, clientJar, List.of(clientJar, libJar), natives, 0, 0);
    }

    private LaunchBuilder.LaunchOptions options(String jvmArgs, String gameArgs) {
        return LaunchBuilder.LaunchOptions.of("C:\\fake-jre\\bin\\java.exe", 2048,
                jvmArgs, gameArgs, LaunchBuilder.GC_MODE_NONE, 854, 480, false, false, "normal");
    }

    private static int indexOf(List<String> args, String value) {
        return args.indexOf(value);
    }

    private static void assertTokenSubstituted(List<String> command, String expectedToken) {
        int idx = indexOf(command, expectedToken);
        assertTrue(idx > 0, "启动命令里应出现真实令牌（供游戏认证），实际参数=" + command);
        assertFalse(command.contains("${auth_access_token}"), "占位符应在运行期被替换");
        assertFalse(command.stream().anyMatch(a -> a != null && a.contains("${auth_access_token}")));
    }

    private static String scriptFor(Path gameDir, String versionId) {
        LaunchScript.Spec spec = new LaunchScript.Spec(
                Paths.get("C:\\Program Files\\NPL\\NPL.exe"), gameDir, gameDir, versionId,
                LaunchScript.Mode.PREMIUM);
        return LaunchScript.renderBatch(spec);
    }

    @Test
    void legacyMinecraftArgumentsResolveRealTokenAtRuntime() {
        Installer.Installed installed = installed("1.12.2", """
                {
                  "id": "1.12.2",
                  "type": "release",
                  "mainClass": "net.minecraft.client.main.Main",
                  "minecraftArguments": "--username ${auth_player_name} --version ${version_name} --gameDir ${game_directory} --accessToken ${auth_access_token} --userType ${user_type} --uuid ${auth_uuid}"
                }
                """);
        Path gameDir = tempDir.resolve("legacy-game");
        List<String> command = new LaunchBuilder(new LauncherPaths(tempDir))
                .buildCommand(installed, PREMIUM, options("", ""), gameDir);

        assertTokenSubstituted(command, FAKE_ACCESS_TOKEN);
        int access = indexOf(command, "--accessToken");
        assertTrue(access > 0);
        assertTrue(access + 1 < command.size());
        assertTrue(FAKE_ACCESS_TOKEN.equals(command.get(access + 1)));
        int user = indexOf(command, "--username");
        assertTrue(user > 0 && FAKE_PLAYER.equals(command.get(user + 1)));
        assertTrue(command.contains(gameDir.toString()));
        // 老版本自己补的 classpath / natives 参数仍在
        assertTrue(command.contains("-cp"));
        assertTrue(command.stream().anyMatch(a -> a != null && a.startsWith("-Djava.library.path=")));

        // 同版本的导出脚本：只有入口/版本/目录/模式，没有令牌、用户名或展开后的参数
        String script = scriptFor(gameDir, "1.12.2");
        assertTrue(script.contains("--mode=premium"));
        assertTrue(script.contains("--version \"1.12.2\""));
        assertFalse(script.contains(FAKE_ACCESS_TOKEN));
        assertFalse(script.contains(FAKE_PLAYER));
        assertFalse(script.contains("--accessToken"));
        assertFalse(script.contains("--username"));
        assertFalse(script.contains("net.minecraft.client.main.Main"));
        assertFalse(script.contains("${auth_access_token}"));
    }

    @Test
    void modernArgumentsGameAndJvmResolveRealTokenAtRuntime() {
        Installer.Installed installed = installed("1.20.1", """
                {
                  "id": "1.20.1",
                  "type": "release",
                  "mainClass": "net.minecraft.client.main.Main",
                  "assetIndex": {"id": "5"},
                  "arguments": {
                    "game": ["--username", "${auth_player_name}", "--version", "${version_name}",
                             "--gameDir", "${game_directory}", "--accessToken", "${auth_access_token}",
                             "--userType", "${user_type}", "--uuid", "${auth_uuid}"],
                    "jvm": ["-Djava.library.path=${natives_directory}", "-cp", "${classpath}"]
                  }
                }
                """);
        Path gameDir = tempDir.resolve("modern-game");
        List<String> command = new LaunchBuilder(new LauncherPaths(tempDir))
                .buildCommand(installed, PREMIUM, options("", ""), gameDir);

        assertTokenSubstituted(command, FAKE_ACCESS_TOKEN);
        int access = indexOf(command, "--accessToken");
        assertTrue(access > 0 && FAKE_ACCESS_TOKEN.equals(command.get(access + 1)));
        int user = indexOf(command, "--username");
        assertTrue(user > 0 && FAKE_PLAYER.equals(command.get(user + 1)));
        // arguments.jvm 里的 natives / classpath 也照常解析
        assertTrue(command.contains("-Djava.library.path=" + installed.nativesDir()));
        assertTrue(command.contains("-cp"));
        int cp = indexOf(command, "-cp");
        assertTrue(cp + 1 < command.size());
        assertTrue(command.get(cp + 1).contains("demo-1.0.jar"));
        assertTrue(command.get(cp + 1).contains("1.20.1.jar"));

        String script = scriptFor(gameDir, "1.20.1");
        assertTrue(script.contains("--mode=premium"));
        assertFalse(script.contains(FAKE_ACCESS_TOKEN));
        assertFalse(script.contains(FAKE_PLAYER));
        assertFalse(script.contains("--accessToken"));
        assertFalse(script.contains("demo-1.0.jar"));
        assertFalse(script.contains("${auth_access_token}"));
    }

    @Test
    void customGameArgsAndJvmArgsAreAppliedAtRuntimeOnly() {
        Installer.Installed installed = installed("1.20.1-custom", """
                {
                  "id": "1.20.1-custom",
                  "type": "release",
                  "mainClass": "net.minecraft.client.main.Main",
                  "arguments": {
                    "game": ["--username", "${auth_player_name}", "--accessToken", "${auth_access_token}"],
                    "jvm": ["-cp", "${classpath}"]
                  }
                }
                """);
        Path gameDir = tempDir.resolve("custom-game");
        LaunchBuilder.LaunchOptions options = options(
                "-Dcustom.flag=1 -Ddemo.name=NullPointer",
                "--customArg=1 --customToken=${auth_access_token} --customDir=${game_directory}");
        List<String> command = new LaunchBuilder(new LauncherPaths(tempDir))
                .buildCommand(installed, PREMIUM, options, gameDir);

        assertTrue(command.contains("-Dcustom.flag=1"));
        assertTrue(command.contains("-Ddemo.name=NullPointer"));
        assertTrue(command.contains("--customArg=1"));
        assertTrue(command.contains("--customToken=" + FAKE_ACCESS_TOKEN));
        assertTrue(command.contains("--customDir=" + gameDir));
        assertTokenSubstituted(command, FAKE_ACCESS_TOKEN);

        // 自定义参数只在运行期由启动器从当前设置读出；导出脚本里没有它们，也没有令牌
        String script = scriptFor(gameDir, "1.20.1-custom");
        assertTrue(script.contains("--mode=premium"));
        assertFalse(script.contains("customArg"));
        assertFalse(script.contains("customToken"));
        assertFalse(script.contains("-Dcustom.flag=1"));
        assertFalse(script.contains("demo.name"));
        assertFalse(script.contains(FAKE_ACCESS_TOKEN));
        assertFalse(script.contains(FAKE_PLAYER));
        assertFalse(script.contains("${auth_access_token}"));
    }
}
