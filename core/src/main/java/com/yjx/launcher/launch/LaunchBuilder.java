package com.yjx.launcher.launch;

import com.yjx.launcher.LauncherPaths;
import com.yjx.launcher.args.ArgumentResolver;
import com.yjx.launcher.auth.AccountInfo;
import com.yjx.launcher.env.FeatureSet;
import com.yjx.launcher.env.SystemEnvironment;
import com.yjx.launcher.install.Installer;
import com.yjx.launcher.model.VersionJson;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * 组装并执行启动命令。参数顺序遵循官方：java.exe &lt;jvm args&gt; &lt;mainClass&gt; &lt;game args&gt;。
 *
 * <p>本启动器自己的 JVM 参数顺序（PCL 同款）：</p>
 * <pre>
 * java.exe [版本 JSON 的 jvm 参数] -Xmx&lt;N&gt;m [自定义 JVM 参数（已去掉 GC 相关）] [GC 档位参数] mainClass ...
 * </pre>
 *
 * <p>GC 档位参数一定放在自定义 JVM 参数<b>之后</b>，并且注入前先用
 * {@link #stripGcArguments(List)} 把用户自己写的 GC 参数清掉：
 * JVM 对重复参数取后者，两者同时存在会静默打架。</p>
 */
public final class LaunchBuilder {

    /**
     * 默认 JVM 参数（与 PCL 的默认值一致）：
     * 关掉 FastThrow 隐藏堆栈、允许 Process 参数含歧义、忽略 Forge 的证书/补丁校验。
     */
    public static final String DEFAULT_JVM_ARGS =
            "-XX:-OmitStackTraceInFastThrow "
                    + "-Djdk.lang.Process.allowAmbiguousCommands=True "
                    + "-Dfml.ignoreInvalidMinecraftCertificates=True "
                    + "-Dfml.ignorePatchDiscrepancies=True";

    /** GC 档位（与 PCL 的配置值对齐）。 */
    public static final int GC_MODE_NONE = 0;
    public static final int GC_MODE_G1_STANDARD = 2;
    public static final int GC_MODE_G1_TUNED = 4;
    public static final int GC_MODE_ZGC = 5;
    public static final int GC_MODE_ZGC_GENERATIONAL = 6;

    /**
     * 用户 JVM 参数里「GC / 堆相关」的写法（PCL 的正则）。
     * 命中就整条丢弃 —— 只删除匹配片段会留下 {@code =20} 这种残渣。
     */
    private static final Pattern GC_ARGUMENT = Pattern.compile(
            "( )*-XX:[+-]?(Use\\w+GC|ZGenerational|UseCompactObjectHeaders"
                    + "|G1\\w+Percent|G1\\w+Size|(Max|Min)(GCPauseMillis|HeapFreeRatio))",
            Pattern.CASE_INSENSITIVE);

    /** 离线账号信息。 */
    public record OfflineAccount(String username, String uuid) {
        public static OfflineAccount of(String username) {
            return new OfflineAccount(username, offlineUuid(username));
        }
    }

    /**
     * 启动配置。
     *
     * @param extraJvmArgs     旧的「额外 JVM 参数」入口（保留兼容，实际由设置面板的 jvmArgs 接管）
     * @param jvmArgs          设置面板里的 JVM 参数文本（按空格拆分，支持引号）
     * @param gameArgs         追加到游戏参数末尾的自定义参数（支持 ${...} 替换）
     * @param gcMode           0 不指定 / 2 标准 G1GC / 4 调优 G1GC / 5 尽量 ZGC / 6 尽量分代 ZGC
     * @param javaMajor        目标 java.exe 的大版本（&lt;=0 表示未知，GC 参数按当前 JVM 推测）
     * @param fullscreen       是否追加 --fullscreen
     * @param highPerformanceGpu 启动前把 java.exe 写进 Windows 高性能显卡偏好
     * @param processPriority  high / normal / low
     */
    public record LaunchOptions(String javaPath,
                                int maxMemoryMb,
                                int width,
                                int height,
                                String versionType,
                                String extraJvmArgs,
                                String jvmArgs,
                                String gameArgs,
                                int gcMode,
                                int javaMajor,
                                boolean fullscreen,
                                boolean highPerformanceGpu,
                                String processPriority) {

        public static LaunchOptions defaults(String javaPath) {
            return forMemory(javaPath, 4096);
        }

        /** 只关心内存的老调用方（CLI / 旧接口）用这个。 */
        public static LaunchOptions forMemory(String javaPath, int maxMemoryMb) {
            return new LaunchOptions(javaPath, maxMemoryMb, 854, 480,
                    "NullPointer Launcher", "", "", "", GC_MODE_NONE, -1, false, false, "normal");
        }

        /** 设置面板渲染出来的完整配置。 */
        public static LaunchOptions of(String javaPath,
                                       int maxMemoryMb,
                                       String jvmArgs,
                                       String gameArgs,
                                       int gcMode,
                                       int width,
                                       int height,
                                       boolean fullscreen,
                                       boolean highPerformanceGpu,
                                       String processPriority) {
            return new LaunchOptions(javaPath, maxMemoryMb,
                    width > 0 ? width : 854,
                    height > 0 ? height : 480,
                    "NullPointer Launcher", "",
                    jvmArgs == null ? "" : jvmArgs,
                    gameArgs == null ? "" : gameArgs,
                    gcMode, -1, fullscreen, highPerformanceGpu,
                    processPriority == null ? "normal" : processPriority);
        }

        /** 内存版（保留旧字段语义）。 */
        public LaunchOptions withMemory(int mb) {
            return new LaunchOptions(javaPath, mb, width, height, versionType, extraJvmArgs,
                    jvmArgs, gameArgs, gcMode, javaMajor, fullscreen, highPerformanceGpu, processPriority);
        }

        /** 运行时挑好 java.exe 之后回填路径与版本（GC 参数依赖版本号）。 */
        public LaunchOptions withJava(String javaPath, int javaMajor) {
            return new LaunchOptions(javaPath, maxMemoryMb, width, height, versionType, extraJvmArgs,
                    jvmArgs, gameArgs, gcMode, javaMajor, fullscreen, highPerformanceGpu, processPriority);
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
        // 老版本（1.12.2 及更早）的 JSON 没有 arguments.jvm：classpath 和 natives 路径要自己补，
        // 否则启动时找不到主类 / 原生库（新版的 -cp 写在 arguments.jvm 里）
        boolean legacyArguments = json.arguments == null
                || json.arguments.jvm == null || json.arguments.jvm.isEmpty();
        if (legacyArguments) {
            jvmArgs.add("-Djava.library.path=" + vars.get("natives_directory"));
            jvmArgs.add("-Dorg.lwjgl.librarypath=" + vars.get("natives_directory"));
            jvmArgs.add("-cp");
            jvmArgs.add(vars.get("classpath"));
        }
        cmd.addAll(jvmArgs);
        cmd.add("-Xmx" + options.maxMemoryMb() + "m");

        // 自定义 JVM 参数：先拆词、再清掉 GC 相关，最后才注入 GC 档位（顺序即优先级）
        List<String> custom = splitArguments(options.extraJvmArgs());
        custom.addAll(splitArguments(options.jvmArgs()));
        cmd.addAll(stripGcArguments(custom));
        cmd.addAll(gcArguments(options.gcMode(), options.javaMajor()));

        cmd.add(json.mainClass);

        List<String> gameArgs;
        if (json.arguments != null && json.arguments.game != null && !json.arguments.game.isEmpty()) {
            gameArgs = ArgumentResolver.resolve(json.arguments.game, env, features, vars);
        } else if (json.minecraftArguments != null && !json.minecraftArguments.isBlank()) {
            // 老版本（1.12.2 及更早）：启动参数是空格分隔的字符串，逐个 token 替换占位符
            gameArgs = new ArrayList<>();
            for (String token : splitArguments(json.minecraftArguments)) {
                String resolved = ArgumentResolver.substitute(token, vars);
                if (resolved != null && !resolved.isEmpty()) {
                    gameArgs.add(resolved);
                }
            }
        } else {
            gameArgs = List.of();
        }
        cmd.addAll(gameArgs);

        // 设置面板里的自定义游戏参数（支持 ${game_directory} 等变量），追加到末尾
        for (String arg : splitArguments(options.gameArgs())) {
            String resolved = ArgumentResolver.substitute(arg, vars);
            if (resolved != null && !resolved.isEmpty()) {
                cmd.add(resolved);
            }
        }
        if (options.fullscreen()) {
            cmd.add("--fullscreen");
        }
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
        vars.put("launcher_version", "0.1.1");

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

    // ===== 参数拆分 / GC 去重 / GC 档位 =====

    /**
     * 按空格拆分参数，但保留引号里的空格：
     * {@code -Dfoo="a b"} → 一个 token {@code -Dfoo=a b}。
     * 引号本身不保留（ProcessBuilder 用 argv 数组，不需要再转义）。
     */
    public static List<String> splitArguments(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        StringBuilder current = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    current.append(c);
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (Character.isWhitespace(c)) {
                if (current.length() > 0) {
                    out.add(current.toString());
                    current.setLength(0);
                }
            } else {
                current.append(c);
            }
        }
        if (current.length() > 0) {
            out.add(current.toString());
        }
        return out;
    }

    /** 清掉用户 JVM 参数里的 GC / 堆参数（命中正则整条丢弃，避免和 GC 档位打架）。 */
    public static List<String> stripGcArguments(List<String> args) {
        List<String> out = new ArrayList<>();
        if (args == null) {
            return out;
        }
        for (String arg : args) {
            if (arg == null || arg.isBlank()) {
                continue;
            }
            if (GC_ARGUMENT.matcher(arg).find()) {
                continue;
            }
            out.add(arg);
        }
        return out;
    }

    /** 判断一条参数是否属于会被清掉的 GC / 堆参数（设置面板提示用）。 */
    public static boolean isGcArgument(String arg) {
        return arg != null && GC_ARGUMENT.matcher(arg).find();
    }

    /**
     * GC 档位对应的 JVM 参数。低于该档位要求的 Java 版本直接忽略（返回空），
     * 具体原因用 {@link #gcModeWarning(int, int)} 取，供调用方打印。
     */
    public static List<String> gcArguments(int gcMode, int javaMajor) {
        List<String> out = new ArrayList<>();
        int major = javaMajor > 0 ? javaMajor : Runtime.version().feature();
        switch (gcMode) {
            case GC_MODE_G1_STANDARD -> addStandardG1(out);
            case GC_MODE_G1_TUNED -> {
                addStandardG1(out);
                out.add("-XX:+PerfDisableSharedMem");
                // 这两个参数只有 Java 12+ 才认
                if (major >= 12) {
                    out.add("-XX:MinHeapFreeRatio=25");
                    out.add("-XX:MaxHeapFreeRatio=40");
                }
            }
            case GC_MODE_ZGC -> {
                if (major >= 15) {
                    out.add("-XX:+UseZGC");
                }
            }
            case GC_MODE_ZGC_GENERATIONAL -> {
                if (major >= 23) {
                    // Java 23 起 ZGC 默认就是分代，再写 +ZGenerational 会报 Unrecognized VM option
                    out.add("-XX:+UseZGC");
                } else if (major >= 21) {
                    out.add("-XX:+UseZGC");
                    out.add("-XX:+ZGenerational");
                } else if (major >= 15) {
                    // 15~20 只有非分代 ZGC，降级成普通 ZGC
                    out.add("-XX:+UseZGC");
                }
            }
            default -> {
                // 0 / 未知：不注入
            }
        }
        return out;
    }

    private static void addStandardG1(List<String> out) {
        out.add("-XX:+UnlockExperimentalVMOptions");
        out.add("-XX:+UseG1GC");
        out.add("-XX:G1NewSizePercent=20");
        out.add("-XX:G1ReservePercent=20");
        out.add("-XX:G1HeapRegionSize=32M");
        out.add("-XX:MaxGCPauseMillis=50");
    }

    /** 该 GC 档位在当前 Java 版本下的降级提示；不需要提示时返回 null。 */
    public static String gcModeWarning(int gcMode, int javaMajor) {
        if (javaMajor <= 0) {
            return null;
        }
        return switch (gcMode) {
            case GC_MODE_ZGC -> javaMajor < 15
                    ? "ZGC 需要 Java 15+，当前 Java " + javaMajor + "，已忽略该档位" : null;
            case GC_MODE_ZGC_GENERATIONAL -> {
                if (javaMajor >= 21) {
                    yield null;
                }
                if (javaMajor >= 15) {
                    yield "分代 ZGC 需要 Java 21+，当前 Java " + javaMajor + "，已降级为普通 ZGC";
                }
                yield "分代 ZGC 需要 Java 21+，当前 Java " + javaMajor + "，已忽略该档位";
            }
            default -> null;
        };
    }

    // ===== 启动前 / 启动后的系统级小动作（失败一律静默，不影响启动） =====

    /**
     * Windows：把目标 java.exe 在「图形设置」里登记为高性能显卡
     * （HKCU\Software\Microsoft\DirectX\UserGpuPreferences，值名就是 exe 全路径）。
     *
     * @return 是否写入成功；非 Windows / 失败都返回 false，只打一行调试日志
     */
    public static boolean preferHighPerformanceGpu(String javaExe) {
        if (!isWindows() || javaExe == null || javaExe.isBlank()) {
            return false;
        }
        try {
            Process p = new ProcessBuilder("reg", "add",
                    "HKCU\\Software\\Microsoft\\DirectX\\UserGpuPreferences",
                    "/v", javaExe, "/t", "REG_SZ", "/d", "GpuPreference=2;", "/f")
                    .redirectErrorStream(true)
                    .start();
            String output = waitAndRead(p, 5, TimeUnit.SECONDS);
            boolean finished = !p.isAlive();
            boolean ok = finished && p.exitValue() == 0;
            System.out.println("[launch] 高性能显卡偏好" + (ok ? "已写入" : "写入失败（忽略）")
                    + "：" + javaExe + (ok ? "" : " · " + output));
            return ok;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.out.println("[launch] 高性能显卡偏好写入被中断（忽略）");
            return false;
        } catch (Exception e) {
            System.out.println("[launch] 高性能显卡偏好写入失败（忽略）：" + e.getMessage());
            return false;
        }
    }

    /**
     * 设置游戏进程优先级（Windows 用 PowerShell 的 PriorityClass）。
     * 中/Normal 是默认值，不做任何事。失败静默。
     */
    public static boolean applyProcessPriority(long pid, String priority) {
        String className = switch (priority == null ? "" : priority.strip().toLowerCase()) {
            case "high" -> "High";
            case "low" -> "BelowNormal";
            default -> null;
        };
        if (className == null || pid <= 0 || !isWindows()) {
            return false;
        }
        try {
            Process p = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-Command",
                    "(Get-Process -Id " + pid + ").PriorityClass = '" + className + "'")
                    .redirectErrorStream(true)
                    .start();
            String output = waitAndRead(p, 5, TimeUnit.SECONDS);
            boolean finished = !p.isAlive();
            boolean ok = finished && p.exitValue() == 0;
            System.out.println("[launch] 进程优先级设为 " + className
                    + (ok ? "" : "失败（忽略）") + (output.isEmpty() ? "" : " · " + output));
            return ok;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.out.println("[launch] 进程优先级设置被中断（忽略）");
            return false;
        } catch (Exception e) {
            System.out.println("[launch] 进程优先级设置失败（忽略）：" + e.getMessage());
            return false;
        }
    }

    /**
     * 等辅助进程最多 {@code timeout} 并收集合并后的输出（守护线程读流，避免管道写满死锁）。
     * 以前先 readAllBytes 再 waitFor(timeout)，进程不退出时读流会无限阻塞，超时形同虚设。
     * 超时会强杀进程；无论是否超时都返回已收集到的输出。
     */
    private static String waitAndRead(Process p, long timeout, TimeUnit unit) throws InterruptedException {
        java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try (var in = p.getInputStream()) {
                in.transferTo(captured);
            } catch (java.io.IOException ignored) {
                // 进程被强杀时流会断开，已读到的输出仍可用于错误提示
            }
        }, "npl-helper-output");
        reader.setDaemon(true);
        reader.start();
        boolean finished;
        try {
            finished = p.waitFor(timeout, unit);
        } catch (InterruptedException e) {
            p.destroyForcibly();
            throw e;
        }
        if (!finished) {
            p.destroyForcibly();
        }
        reader.join(finished ? 1000 : 500);
        return captured.toString(java.nio.charset.StandardCharsets.UTF_8).strip();
    }

    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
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

    // ===== 导出启动脚本：argv → 一行 Windows 命令行 =====

    /**
     * 把 {@link #buildCommand} 出来的 argv 拼成一条可直接写进 {@code .bat} 的命令行。
     *
     * <p>含空格 / cmd 特殊字符的参数一律加引号；参数内部的 {@code "} 转成 {@code \"}
     * ——这既是 cmd 能原样透传的写法，也正好是 java.exe 在 Windows 上解析参数的规则。</p>
     */
    public static String toWindowsCommandLine(List<String> command) {
        StringBuilder sb = new StringBuilder();
        if (command == null) {
            return "";
        }
        for (String arg : command) {
            if (arg == null) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(quoteWindowsArg(arg));
        }
        return sb.toString();
    }

    private static String quoteWindowsArg(String arg) {
        if (arg.isEmpty()) {
            return "\"\"";
        }
        // 写进 .bat 时 % 会被 cmd 当成变量引用展开（例如用户名 / JVM 参数里的 %），
        // 必须写成 %%；双写后 cmd 解析出来正好是单个 %。
        String value = arg.replace("%", "%%");
        boolean needsQuote = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == ' ' || c == '\t' || c == '"' || c == '&' || c == '|'
                    || c == '<' || c == '>' || c == '^' || c == '(' || c == ')'
                    || c == ';') {
                needsQuote = true;
                break;
            }
        }
        if (!needsQuote) {
            return value;
        }
        // 按 Windows 命令行（MSVC CRT）规则转义：
        // - 引号前的反斜杠要翻倍，引号本身写成 \"；
        // - 结尾的反斜杠要翻倍，否则 "\" 会被 java.exe 当成转义后的字面引号，
        //   参数字符串被拼坏（如 -Dfoo=C:\Program Files\ 这类带空格的目录）。
        StringBuilder sb = new StringBuilder(value.length() + 2);
        sb.append('"');
        int backslashes = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\') {
                backslashes++;
                sb.append(c);
            } else if (c == '"') {
                for (int j = 0; j < backslashes; j++) {
                    sb.append('\\');
                }
                sb.append("\\\"");
                backslashes = 0;
            } else {
                backslashes = 0;
                sb.append(c);
            }
        }
        for (int j = 0; j < backslashes; j++) {
            sb.append('\\');
        }
        sb.append('"');
        return sb.toString();
    }
}
