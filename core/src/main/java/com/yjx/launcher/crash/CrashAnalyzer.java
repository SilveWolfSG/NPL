package com.yjx.launcher.crash;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 游戏崩溃分析：读 {@code crash-reports} 最新报告（没有就用 {@code logs/latest.log} 尾部），
 * 按常见错误匹配出「大概是什么问题」，再给一段人话建议。
 *
 * <p>匹配顺序即优先级（越具体的越先命中）：内存不足 → Java 版本 → Mod 重复 →
 * 缺前置 → 某个 Mod 崩溃 → 缺类 → 版本不匹配 → Mixin 冲突 → 不兼容。</p>
 *
 * <p>分析结果同时提供给「保存完整日志」：完整日志里带版本 / Java / 内存 / 系统 /
 * 崩溃报告原文 / Mod 列表，方便发给别人排查。</p>
 */
public final class CrashAnalyzer {

    /** 分析结果。{@code rawLog} 是崩溃报告（或日志尾部）原文，用于完整日志。 */
    public record Analysis(String title, String reason, String logSnippet, String rawLog) {
    }

    private record Rule(String title, String reason, Pattern pattern) {
    }

    /** 越靠前优先级越高。 */
    private static final List<Rule> RULES = List.of(
            new Rule("内存不足",
                    "游戏分到的内存不够（或者某个 Mod 特别吃内存）。去「设置 → 启动参数」把内存调大一点，"
                            + "比如 4~8 GB；如果已经很大了，检查是不是装了一堆大型 Mod / 高清材质包。",
                    Pattern.compile("OutOfMemoryError|Java heap space|GC overhead limit exceeded")),
            new Rule("Java 版本不对",
                    "游戏或某个 Mod 需要更高版本的 Java。去「设置 → 启动参数」换一个 Java 17 / 21，"
                            + "再启动试试。",
                    Pattern.compile("UnsupportedClassVersionError|class file major version|"
                            + "Unsupported major\\.minor version")),
            new Rule("Mod 重复安装",
                    "同一个 Mod 装了多个版本 / 多个副本。打开 mods 文件夹，把多余的删掉，只留一个。",
                    Pattern.compile("DuplicateModsFoundException|duplicate mod|Duplicate mod")),
            new Rule("缺少前置 Mod",
                    "有 Mod 依赖别的 Mod 而你没装（或版本不对）。看日志里「requires」/「缺少」提到的 Mod 名字，"
                            + "去下载中心补上对应的前置 Mod。",
                    Pattern.compile("Missing or unsupported mandatory dependencies|"
                            + "Missing required|requires .* which is not installed|"
                            + "mandatory dependency|missing dependency")),
            new Rule("某个 Mod 加载崩溃",
                    "有个 Mod 在加载时直接崩了。看日志里「Caught exception from」后面的 Mod 名字，"
                            + "先把它删掉试试，或者换成和当前 MC 版本匹配的 Mod。",
                    Pattern.compile("Caught exception from|ExceptionInInitializerError|"
                            + "Mixin apply failed|MixinTransformerError|"
                            + "Failed to inject|failed to transform")),
            new Rule("缺少依赖类",
                    "通常和「缺少前置 Mod」或「Mod 版本不匹配」一起出现。先确认前置 Mod 都装了、版本对。",
                    Pattern.compile("NoClassDefFoundError|ClassNotFoundException")),
            new Rule("Mod 版本不匹配",
                    "某个 Mod 是给别的 Minecraft / 加载器版本编译的（方法不存在）。"
                            + "换成和当前版本匹配的 Mod。",
                    Pattern.compile("NoSuchMethodError|NoSuchFieldError|AbstractMethodError")),
            new Rule("Mod 不兼容",
                    "检测到互不兼容的 Mod 组合。看日志里列出的 Mod 名字，先删掉冲突的那个再试。",
                    Pattern.compile("Incompatible mods found|incompatible|conflicting mods")),
            new Rule("游戏崩溃（原因未识别）",
                    "启动器没能认出具体原因。把下面的日志片段（尤其最后几行 Exception）发出来，"
                            + "或者点「保存完整日志」把完整报告发给别人帮忙看。",
                    Pattern.compile("FATAL|Exception|Error"))
    );

    /** 分析一次崩溃；gameDir 是实际游戏目录（版本隔离时是 versions/&lt;id&gt;）。 */
    public static Analysis analyze(Path gameDir) {
        String reportText = "";
        String source = "";
        Path reportPath = findLatestCrashReport(gameDir);
        if (reportPath != null) {
            reportText = readSafe(reportPath);
            source = reportPath.getFileName().toString();
        }
        if (reportText.isBlank()) {
            // 没有 crash-report（比如加载器直接退出）：退回 latest.log 尾部
            Path log = gameDir == null ? null : gameDir.resolve("logs").resolve("latest.log");
            reportText = log == null ? "" : tail(readSafe(log), 300);
            source = "logs/latest.log";
        }
        if (reportText.isBlank()) {
            return new Analysis("游戏意外退出",
                    "没有找到崩溃报告或日志。点「保存完整日志」会生成一份环境信息，"
                            + "也许能看出是启动参数 / Java 的问题。",
                    "", "");
        }
        for (Rule rule : RULES) {
            Matcher matcher = rule.pattern().matcher(reportText);
            if (matcher.find()) {
                return new Analysis(rule.title(), rule.reason(),
                        buildSnippet(reportText, matcher), reportText);
            }
        }
        return new Analysis("游戏崩溃（原因未识别）",
                "日志里没有匹配到常见错误。看日志最后几行的 Exception 信息。",
                tail(reportText, 20), reportText);
    }

    /** 生成完整日志文件（含环境信息 + 崩溃报告 + Mod 列表），返回保存路径。 */
    public static Path saveFullLog(Path gameDir, Analysis analysis, String versionId,
                                   String javaInfo, int memoryMb) throws IOException {
        StringBuilder text = new StringBuilder();
        text.append("NullPointer Launcher 崩溃日志\n")
                .append("生成时间: ").append(LocalDateTime.now().format(
                        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))).append('\n')
                .append("游戏版本: ").append(versionId == null ? "未知" : versionId).append('\n')
                .append("Java: ").append(javaInfo == null ? "未知" : javaInfo).append('\n')
                .append("内存分配: ").append(memoryMb).append(" MB\n")
                .append("操作系统: ").append(System.getProperty("os.name"))
                .append(' ').append(System.getProperty("os.version"))
                .append(" (").append(System.getProperty("os.arch")).append(")\n")
                .append("========================================\n\n")
                .append("【分析结论】\n").append(analysis.title()).append('\n')
                .append(analysis.reason()).append("\n\n")
                .append("【崩溃报告 / 游戏日志】\n")
                .append(analysis.rawLog().isBlank() ? "（没有找到崩溃报告或日志）" : analysis.rawLog())
                .append("\n\n")
                .append("【Mod 列表】\n").append(listMods(gameDir)).append('\n');
        Files.createDirectories(gameDir);
        // 文件名精确到毫秒；同一毫秒内重复保存（或系统时钟被回拨）时再加序号，避免互相覆盖
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"));
        Path out = gameDir.resolve("NPL-崩溃日志-" + stamp + ".txt");
        for (int i = 2; Files.exists(out); i++) {
            out = gameDir.resolve("NPL-崩溃日志-" + stamp + "-" + i + ".txt");
        }
        Files.writeString(out, text.toString(), StandardCharsets.UTF_8);
        return out;
    }

    // ===== 内部 =====

    /** crash-reports 目录里最新的报告；没有返回 null。 */
    private static Path findLatestCrashReport(Path gameDir) {
        if (gameDir == null) {
            return null;
        }
        Path dir = gameDir.resolve("crash-reports");
        if (!Files.isDirectory(dir)) {
            return null;
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(Files::isRegularFile)
                    .sorted((a, b) -> Long.compare(
                            b.toFile().lastModified(), a.toFile().lastModified()))
                    .findFirst().orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    private static String readSafe(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            try {
                // 老版本日志可能是平台默认编码
                return Files.readString(file, java.nio.charset.Charset.defaultCharset());
            } catch (IOException | RuntimeException ignored) {
                return "";
            }
        }
    }

    /** 取匹配行前后几行作为展示片段。 */
    private static String buildSnippet(String text, Matcher matcher) {
        int lineStart = text.lastIndexOf('\n', Math.max(0, matcher.start())) + 1;
        int lineEnd = text.indexOf('\n', matcher.end());
        if (lineEnd < 0) {
            lineEnd = text.length();
        }
        // 往前多取 2 行、往后多取 6 行，方便看到上下文
        int start = lineStart;
        for (int i = 0; i < 2 && start > 0; i++) {
            start = text.lastIndexOf('\n', start - 2) + 1;
        }
        int end = lineEnd;
        for (int i = 0; i < 6 && end < text.length(); i++) {
            int next = text.indexOf('\n', end + 1);
            if (next < 0) {
                end = text.length();
                break;
            }
            end = next;
        }
        String snippet = text.substring(start, Math.min(end, text.length())).strip();
        return snippet.length() > 1200 ? snippet.substring(0, 1200) + "\n…" : snippet;
    }

    private static String tail(String text, int lines) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String[] parts = text.split("\n", -1);
        int start = Math.max(0, parts.length - lines);
        return String.join("\n", java.util.Arrays.copyOfRange(parts, start, parts.length)).strip();
    }

    /** mods 目录下的 jar 文件名列表。 */
    private static String listMods(Path gameDir) {
        if (gameDir == null) {
            return "（无法读取游戏目录）";
        }
        Path mods = gameDir.resolve("mods");
        if (!Files.isDirectory(mods)) {
            return "（没有 mods 目录）";
        }
        List<String> names = new ArrayList<>();
        try (Stream<Path> files = Files.list(mods)) {
            files.filter(Files::isRegularFile)
                    .filter(CrashAnalyzer::isModFileName)
                    .map(p -> p.getFileName().toString())
                    .sorted()
                    .forEach(names::add);
        } catch (IOException e) {
            return "（读取 mods 目录失败）";
        }
        return names.isEmpty() ? "（mods 目录为空）" : String.join("\n", names);
    }

    /** mods 目录里只有 jar（含被启动器禁用的 .jar.disabled）才算 Mod；说明文本、缩略图缓存等不计入。 */
    private static boolean isModFileName(Path file) {
        String name = file.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        return name.endsWith(".jar") || name.endsWith(".jar.disabled");
    }
}
