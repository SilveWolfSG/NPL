package com.yjx.launcher.launch;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 导出启动脚本（{@code launch.bat}）的文本生成，以及脚本运行时的专用参数解析。
 *
 * <p>脚本里只写启动器程序入口、版本 id、游戏目录和导出那一刻确定的身份模式，
 * 不写展开后的启动命令：正版令牌、离线用户名、账号 UUID 等都由启动器入口在运行时
 * 按本机当时的账号与配置解析。这样脚本被转发出去也不会带出任何凭据或身份快照。</p>
 *
 * <p>真正的命令组装仍走 {@link LaunchBuilder}（与点「启动游戏」同一条路径），
 * 这里只负责生成 {@code launch.bat} 的文本，以及解析脚本回传的参数。</p>
 */
public final class LaunchScript {

    /** 脚本调用启动器入口时放在最前面的识别标志；没有它就走正常的图形界面流程。 */
    public static final String FLAG = "--npl-script-launch";
    public static final String OPTION_MODE = "--mode";
    public static final String OPTION_GAME_DIR = "--game-dir";
    public static final String OPTION_VERSION = "--version";

    private static final String MODE_PREMIUM = "premium";
    private static final String MODE_OFFLINE = "offline";
    private static final int MAX_VERSION_LENGTH = 200;

    /** 导出脚本时的身份模式：在导出那一刻确定，运行期只认脚本里的模式参数。 */
    public enum Mode {
        /** 正版模式：运行期解析本机保存的正版账号并续期，失败直接报错，不会改用离线身份。 */
        PREMIUM(MODE_PREMIUM, "正版模式"),
        /** 离线模式：运行期读取启动器当前配置的离线用户名。 */
        OFFLINE(MODE_OFFLINE, "离线模式");

        private final String flag;
        private final String displayName;

        Mode(String flag, String displayName) {
            this.flag = flag;
            this.displayName = displayName;
        }

        /** 写进脚本 {@code --mode=} 的值。 */
        public String flag() {
            return flag;
        }

        /** 给人看的中文名称。 */
        public String displayName() {
            return displayName;
        }

        /** 解析脚本参数里的模式值；只认 premium / offline。 */
        public static Mode fromFlag(String value) {
            String normalized = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
            for (Mode mode : values()) {
                if (mode.flag.equals(normalized)) {
                    return mode;
                }
            }
            throw new IllegalArgumentException("启动模式无效：只支持 premium 或 offline");
        }
    }

    /**
     * 导出时决定脚本模式。
     *
     * @param preferOffline            启动器当前是否选了离线身份（保存的正版账号仍然保留）
     * @param hasSavedMicrosoftAccount 本机是否保存了可读的正版账号
     */
    public static Mode modeFor(boolean preferOffline, boolean hasSavedMicrosoftAccount) {
        if (preferOffline) {
            return Mode.OFFLINE;
        }
        return hasSavedMicrosoftAccount ? Mode.PREMIUM : Mode.OFFLINE;
    }

    /**
     * 一份导出脚本需要的全部信息。
     *
     * @param launcherEntry 启动器可执行入口（打包后的 NPL.exe）
     * @param workingDir    脚本 {@code cd /d} 到的实际游戏工作目录（版本隔离时是 versions/&lt;id&gt;）
     * @param gameDir       游戏根目录（.minecraft），运行期据此定位 versions/&lt;id&gt;
     * @param versionId     版本 id
     * @param mode          导出时确定的身份模式
     */
    public record Spec(Path launcherEntry, Path workingDir, Path gameDir, String versionId, Mode mode) {
        public Spec {
            if (mode == null) {
                throw new IllegalArgumentException("缺少启动模式");
            }
            launcherEntry = requireAbsolutePath(launcherEntry, "启动器入口");
            workingDir = requireAbsolutePath(workingDir, "工作目录");
            gameDir = requireAbsolutePath(gameDir, "游戏目录");
            versionId = validateVersionId(versionId);
        }
    }

    /** 运行期从脚本参数里解析出的启动请求。 */
    public record LaunchRequest(Mode mode, Path gameDir, String versionId) {
    }

    private LaunchScript() {
    }

    /** 第一参数是脚本专用标志时才走无界面启动，其余情况一律保持原来的图形界面启动。 */
    public static boolean isScriptLaunch(String[] args) {
        return args != null && args.length > 0 && FLAG.equals(args[0]);
    }

    /** 校验版本标识：只允许 versions/ 下的一级目录名，不能带路径分隔符、引号或控制字符。 */
    public static String validateVersionId(String versionId) {
        if (versionId == null || versionId.isBlank()) {
            throw new IllegalArgumentException("缺少版本标识");
        }
        if (versionId.length() > MAX_VERSION_LENGTH) {
            throw new IllegalArgumentException("版本标识过长");
        }
        if (".".equals(versionId) || "..".equals(versionId)) {
            throw new IllegalArgumentException("版本标识无效");
        }
        for (int i = 0; i < versionId.length(); i++) {
            char c = versionId.charAt(i);
            if (c < 0x20 || c == 0x7f || c == '/' || c == '\\' || c == ':' || c == '*'
                    || c == '?' || c == '"' || c == '<' || c == '>' || c == '|') {
                throw new IllegalArgumentException("版本标识包含不支持的字符（路径分隔符、引号或控制字符）");
            }
        }
        return versionId;
    }

    /** 校验一个绝对路径并规范化；引号、控制字符和非绝对路径都直接拒绝。 */
    public static Path parseAbsolutePath(String raw, String label) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(label + "不能为空");
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '"' || c == '\r' || c == '\n' || c == 0 || c < 0x20 || c == 0x7f) {
                throw new IllegalArgumentException(label + "包含不支持的字符（引号或控制字符），无法安全写入启动脚本");
            }
        }
        Path path;
        try {
            path = Paths.get(raw);
        } catch (InvalidPathException e) {
            throw new IllegalArgumentException(label + "不是有效的路径：" + e.getReason());
        }
        if (!path.isAbsolute()) {
            throw new IllegalArgumentException(label + "必须是绝对路径");
        }
        return path.normalize();
    }

    private static Path requireAbsolutePath(Path path, String label) {
        if (path == null) {
            throw new IllegalArgumentException(label + "不能为空");
        }
        return parseAbsolutePath(path.toString(), label);
    }

    /**
     * 解析启动器入口收到的脚本参数。
     *
     * <p>选项支持 {@code --mode=offline} 和 {@code --mode offline} 两种写法，顺序任意；
     * 不认识的参数、重复参数、缺少的值都直接拒绝，不会把半截参数当成正常启动。</p>
     */
    public static LaunchRequest parseArgs(String[] args) {
        if (!isScriptLaunch(args)) {
            throw new IllegalArgumentException("不是导出脚本的启动参数");
        }
        int[] cursor = {0};
        Mode mode = null;
        Path gameDir = null;
        String version = null;
        while (cursor[0] + 1 < args.length) {
            cursor[0]++;
            String arg = args[cursor[0]];
            if (arg == null) {
                throw new IllegalArgumentException("启动参数无效");
            }
            if (arg.equals(OPTION_MODE) || arg.startsWith(OPTION_MODE + "=")) {
                if (mode != null) {
                    throw new IllegalArgumentException("启动参数重复：" + OPTION_MODE);
                }
                mode = Mode.fromFlag(optionValue(args, cursor, arg, OPTION_MODE));
            } else if (arg.equals(OPTION_GAME_DIR) || arg.startsWith(OPTION_GAME_DIR + "=")) {
                if (gameDir != null) {
                    throw new IllegalArgumentException("启动参数重复：" + OPTION_GAME_DIR);
                }
                String value = optionValue(args, cursor, arg, OPTION_GAME_DIR);
                gameDir = parseAbsolutePath(value, "游戏目录");
            } else if (arg.equals(OPTION_VERSION) || arg.startsWith(OPTION_VERSION + "=")) {
                if (version != null) {
                    throw new IllegalArgumentException("启动参数重复：" + OPTION_VERSION);
                }
                version = validateVersionId(optionValue(args, cursor, arg, OPTION_VERSION));
            } else {
                // 不回显参数内容：避免调用方误传的敏感信息被打印到错误输出里
                throw new IllegalArgumentException("存在无法识别的启动参数");
            }
        }
        if (mode == null) {
            throw new IllegalArgumentException("缺少启动模式参数（--mode=premium 或 --mode=offline）");
        }
        if (gameDir == null) {
            throw new IllegalArgumentException("缺少游戏目录参数（--game-dir）");
        }
        if (version == null) {
            throw new IllegalArgumentException("缺少版本参数（--version）");
        }
        return new LaunchRequest(mode, gameDir, version);
    }

    private static String optionValue(String[] args, int[] cursor, String arg, String option) {
        String value;
        if (arg.equals(option)) {
            int next = cursor[0] + 1;
            if (next >= args.length || args[next] == null || args[next].isEmpty()) {
                throw new IllegalArgumentException("缺少参数值：" + option);
            }
            cursor[0] = next;
            value = args[next];
        } else {
            value = arg.substring(option.length() + 1);
            if (value.isEmpty()) {
                throw new IllegalArgumentException("缺少参数值：" + option);
            }
        }
        if (value.isBlank()) {
            throw new IllegalArgumentException("缺少参数值：" + option);
        }
        return value;
    }

    /**
     * 脚本实际会传给启动器入口的 argv（第 0 项是启动器可执行文件本身）。
     * 路径与版本 id 都原样传递，不在脚本里展开任何游戏参数。
     */
    public static List<String> launcherArgs(Spec spec) {
        if (spec == null) {
            throw new IllegalArgumentException("缺少脚本参数");
        }
        List<String> args = new ArrayList<>();
        args.add(spec.launcherEntry().toString());
        args.add(FLAG);
        args.add(OPTION_MODE + "=" + spec.mode().flag());
        args.add(OPTION_GAME_DIR);
        args.add(spec.gameDir().toString());
        args.add(OPTION_VERSION);
        args.add(spec.versionId());
        return List.copyOf(args);
    }

    /**
     * 生成 {@code launch.bat} 全文（CRLF 换行，UTF-8 落盘）。
     *
     * <p>文件按 UTF-8 写，所以先 {@code chcp 65001}：中文路径在系统默认代码页（936）下
     * 会被 cmd 读成乱码。{@code setlocal DisableDelayedExpansion} 保证路径里的 {@code !}
     * 不会被延迟展开吃掉。脚本最后把启动器入口的退出码原样返回，失败时暂停方便看原因。</p>
     */
    public static String renderBatch(Spec spec) {
        StringBuilder sb = new StringBuilder(640);
        sb.append("@echo off\r\n");
        sb.append("setlocal DisableDelayedExpansion\r\n");
        sb.append("chcp 65001 >nul\r\n");
        sb.append("cd /d ").append(quoteBatchPath(spec.workingDir().toString())).append("\r\n");
        sb.append(quoteBatchPath(spec.launcherEntry().toString()));
        sb.append(' ').append(FLAG);
        sb.append(' ').append(OPTION_MODE).append('=').append(spec.mode().flag());
        // 游戏目录与版本 id 是外部输入，始终整体加引号（引号内的特殊字符由 cmd 当字面量）
        sb.append(' ').append(OPTION_GAME_DIR).append(' ')
                .append(quoteBatchArgument(spec.gameDir().toString(), true));
        sb.append(' ').append(OPTION_VERSION).append(' ')
                .append(quoteBatchArgument(spec.versionId(), true));
        sb.append("\r\n");
        sb.append("set \"NPL_EXIT=%ERRORLEVEL%\"\r\n");
        sb.append("if not \"%NPL_EXIT%\"==\"0\" (\r\n");
        sb.append("  echo 启动失败，退出码 %NPL_EXIT%。请查看上方错误原因，或重新打开启动器。\r\n");
        sb.append("  pause\r\n");
        sb.append(")\r\n");
        sb.append("exit /b %NPL_EXIT%\r\n");
        return sb.toString();
    }

    /**
     * 把一个参数按 cmd + Windows 命令行（MSVC CRT）规则写成 .bat 里的一段。
     *
     * <p>批处理里的 {@code %} 会先被 cmd 当成变量引用展开，所以字面量要双写；
     * 含空格或 cmd 特殊字符时整体加双引号（引号内的 {@code & | < > ^ ( )} 是字面量）；
     * 参数里的反斜杠按 CRT 规则处理，结尾的反斜杠要翻倍，否则会把收尾引号转义掉。</p>
     */
    public static String quoteBatchArgument(String value) {
        return quoteBatchArgument(value, false);
    }

    private static String quoteBatchArgument(String value, boolean forceQuote) {
        if (value == null) {
            throw new IllegalArgumentException("启动参数不能为空");
        }
        String escaped = escapePercent(value);
        if (escaped.isEmpty()) {
            return "\"\"";
        }
        boolean needsQuote = forceQuote;
        if (!needsQuote) {
            for (int i = 0; i < escaped.length(); i++) {
                char c = escaped.charAt(i);
                if (c == ' ' || c == '\t' || c == '"' || c == '&' || c == '|' || c == '<'
                        || c == '>' || c == '^' || c == '(' || c == ')' || c == ';' || c == ',') {
                    needsQuote = true;
                    break;
                }
            }
        }
        if (!needsQuote) {
            return escaped;
        }
        StringBuilder sb = new StringBuilder(escaped.length() + 8);
        sb.append('"');
        int backslashes = 0;
        for (int i = 0; i < escaped.length(); i++) {
            char c = escaped.charAt(i);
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

    /** 路径（可执行入口 / cd 目标）在批处理里整体加双引号，并把 % 双写。 */
    static String quoteBatchPath(String value) {
        return "\"" + escapePercent(value) + "\"";
    }

    private static String escapePercent(String value) {
        return value.indexOf('%') < 0 ? value : value.replace("%", "%%");
    }
}
