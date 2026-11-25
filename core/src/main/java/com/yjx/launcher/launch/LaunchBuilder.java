package com.yjx.launcher.launch;

import com.yjx.launcher.LauncherPaths;
import com.yjx.launcher.args.ArgumentResolver;
import com.yjx.launcher.auth.AccountInfo;
import com.yjx.launcher.env.FeatureSet;
import com.yjx.launcher.env.SystemEnvironment;
import com.yjx.launcher.install.Installer;
import com.yjx.launcher.model.VersionJson;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 组装并执行启动命令。参数顺序遵循官方：java.exe <jvm args> <mainClass> <game args>。
 */
public final class LaunchBuilder {

    /** 离线账号信息。 */
    public record OfflineAccount(String username, String uuid) {
        public static OfflineAccount of(String username) {
            return new OfflineAccount(username, offlineUuid(username));
        }
    }

    /** 启动配置。 */
    public record LaunchOptions(String javaPath,
                                int maxMemoryMb,
                                int width,
                                int height,
                                String versionType,
                                String extraJvmArgs) {

        public static LaunchOptions defaults(String javaPath) {
            return new LaunchOptions(javaPath, 4096, 854, 480, "NullPointer Launcher", "");
        }
    }

    private final LauncherPaths paths;
    private final SystemEnvironment env;

    public LaunchBuilder(LauncherPaths paths) {
        this(paths, SystemEnvironment.detect());
    }

    public LaunchBuilder(LauncherPaths paths, SystemEnvironment env) {
        this.paths = paths;
        this.env = env;
    }

    public List<String> buildCommand(Installer.Installed installed,
                                     OfflineAccount account,
                                     LaunchOptions options) {
        return buildCommand(installed, AccountInfo.offline(account.username()), options, paths.root());
    }

    /**
     * @param gameDir 实际作为 --gameDir 的目录。加载器版本走「版本隔离」，
     *                指向 versions/&lt;id&gt;/，隔离各自的存档、模组与设置。
     */
    public List<String> buildCommand(Installer.Installed installed,
                                     AccountInfo account,
                                     LaunchOptions options,
                                     Path gameDir) {
        VersionJson json = installed.version();
        FeatureSet features = FeatureSet.defaults()
                .set("has_custom_resolution", options.width() > 0 && options.height() > 0);

        Map<String, String> vars = buildVariables(installed, account, options, gameDir);
        List<String> cmd = new ArrayList<>();
        cmd.add(options.javaPath());

        List<String> jvmArgs = ArgumentResolver.resolve(json.arguments == null ? null : json.arguments.jvm,
                env, features, vars);
        cmd.addAll(jvmArgs);
        cmd.add("-Xmx" + options.maxMemoryMb() + "m");
        if (options.extraJvmArgs() != null && !options.extraJvmArgs().isBlank()) {
            for (String s : options.extraJvmArgs().trim().split("\\s+")) {
                if (!s.isBlank()) {
                    cmd.add(s);
                }
            }
        }

        cmd.add(json.mainClass);

        List<String> gameArgs = ArgumentResolver.resolve(json.arguments == null ? null : json.arguments.game,
                env, features, vars);
        cmd.addAll(gameArgs);
        return cmd;
    }

    private Map<String, String> buildVariables(Installer.Installed installed,
                                               AccountInfo account,
                                               LaunchOptions options,
                                               Path gameDir) {
        VersionJson json = installed.version();
        Map<String, String> vars = new HashMap<>();

        // 账号：离线是 legacy + accessToken "0"；正版是 msa + 真令牌
        vars.put("auth_player_name", account.username());
        vars.put("auth_uuid", account.uuid().replace("-", ""));
        vars.put("auth_access_token", account.accessToken() == null ? "0" : account.accessToken());
        vars.put("user_type", account.userType());
        vars.put("auth_xuid", account.xuid() == null ? "0" : account.xuid());
        vars.put("clientid", "0");

        // 版本与目录
        vars.put("version_name", installed.versionId());
        vars.put("version_type", options.versionType());
        vars.put("game_directory", gameDir.toString());
        vars.put("assets_root", paths.assets().toString());
        vars.put("assets_index_name", json.assetIndex == null ? "legacy" : json.assetIndex.id);
        vars.put("library_directory", paths.libraries().toString());
        vars.put("classpath_separator", File.pathSeparator);
        vars.put("natives_directory", installed.nativesDir().toString());

        // 启动器标识
        vars.put("launcher_name", "NullPointerLauncher");
        vars.put("launcher_version", "0.1.0");

        // classpath
        StringBuilder cp = new StringBuilder();
        for (Path p : installed.classpath()) {
            if (cp.length() > 0) {
                cp.append(File.pathSeparator);
            }
            cp.append(p);
        }
        vars.put("classpath", cp.toString());

        // 分辨率
        vars.put("resolution_width", String.valueOf(options.width()));
        vars.put("resolution_height", String.valueOf(options.height()));

        return vars;
    }

    /** 由用户名生成离线 UUID（与官方 NameUUIDFromString 等价的简化版：MD5 v3）。 */
    public static String offlineUuid(String username) {
        try {
            var md = java.security.MessageDigest.getInstance("MD5");
            byte[] hash = md.digest(("OfflinePlayer:" + username).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            hash[6] = (byte) ((hash[6] & 0x0f) | 0x30);
            hash[8] = (byte) ((hash[8] & 0x3f) | 0x80);
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16; i++) {
                sb.append(String.format("%02x", hash[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 真正启动进程，返回 Process。日志输出到 launcher 自身 stdout。 */
    public Process launch(List<String> command, Path workingDir) throws java.io.IOException {
        Files.createDirectories(workingDir);
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(workingDir.toFile());
        pb.redirectErrorStream(true);
        pb.inheritIO();
        return pb.start();
    }
}
