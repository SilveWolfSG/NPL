package com.yjx.launcher.crash;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class CrashAnalyzerTest {

    @TempDir
    Path gameDir;

    private Path writeReport(String name, String content) throws IOException {
        Path dir = Files.createDirectories(gameDir.resolve("crash-reports"));
        Path p = dir.resolve(name);
        Files.writeString(p, content, StandardCharsets.UTF_8);
        return p;
    }

    private Path writeLog(String content) throws IOException {
        Path dir = Files.createDirectories(gameDir.resolve("logs"));
        Path p = dir.resolve("latest.log");
        Files.writeString(p, content, StandardCharsets.UTF_8);
        return p;
    }

    static Stream<Arguments> knownPatterns() {
        return Stream.of(
                arguments("内存不足", "java.lang.OutOfMemoryError: Java heap space"),
                arguments("内存不足", "java.lang.OutOfMemoryError: GC overhead limit exceeded"),
                arguments("Java 版本不对",
                        "java.lang.UnsupportedClassVersionError: class file major version 65"),
                arguments("Java 版本不对", "java.lang.UnsupportedClassVersionError: Unsupported major.minor version 52.0"),
                arguments("Mod 重复安装", "net.minecraftforge.fml.DuplicateModsFoundException: duplicate mods"),
                arguments("Mod 重复安装", "Found duplicate mod: create"),
                arguments("缺少前置 Mod",
                        "Missing or unsupported mandatory dependencies: Mod ID 'create' requires 'flywheel'"),
                arguments("缺少前置 Mod", "Missing required dependency flywheel"),
                arguments("缺少前置 Mod", "Mod create requires flywheel which is not installed"),
                arguments("缺少前置 Mod", "mandatory dependency not found"),
                arguments("缺少前置 Mod", "missing dependency: flywheel"),
                arguments("某个 Mod 加载崩溃", "Caught exception from sodium (sodium)"),
                arguments("某个 Mod 加载崩溃", "java.lang.ExceptionInInitializerError: null"),
                arguments("某个 Mod 加载崩溃", "Mixin apply failed sodium.mixins.json:renderer"),
                arguments("某个 Mod 加载崩溃", "MixinTransformerError: Mixin apply failed"),
                arguments("某个 Mod 加载崩溃", "Failed to inject class"),
                arguments("某个 Mod 加载崩溃", "failed to transform net.minecraft.client.Main"),
                arguments("缺少依赖类", "java.lang.NoClassDefFoundError: com/example/Missing"),
                arguments("缺少依赖类", "ClassNotFoundException: org.example.Missing"),
                arguments("Mod 版本不匹配", "java.lang.NoSuchMethodError: 'void net.minecraft.class_310.method_1()'"),
                arguments("Mod 版本不匹配", "java.lang.NoSuchFieldError: INSTANCE"),
                arguments("Mod 版本不匹配", "java.lang.AbstractMethodError: Receiver class is not abstract"),
                arguments("Mod 不兼容", "Incompatible mods found"),
                arguments("Mod 不兼容", "Some mods are incompatible with each other"),
                arguments("Mod 不兼容", "found conflicting mods: a, b"),
                arguments("游戏崩溃（原因未识别）", "FATAL: unexpected state"),
                arguments("游戏崩溃（原因未识别）", "java.lang.IllegalStateException: something"),
                arguments("游戏崩溃（原因未识别）", "Something went wrong: NullPointerException")
        );
    }

    @ParameterizedTest(name = "[{index}] {0} <- {1}")
    @MethodSource("knownPatterns")
    void recognizesKnownPatterns(String expectedTitle, String evidence) throws IOException {
        writeReport("crash-2026-01-01_00.00.00-client.txt",
                "---- Minecraft Crash Report ----\nDescription: Test\n\n" + evidence + "\n\tat net.minecraft.Main.run\n");

        CrashAnalyzer.Analysis analysis = CrashAnalyzer.analyze(gameDir);

        assertEquals(expectedTitle, analysis.title());
        assertFalse(analysis.reason().isBlank(), "每种模式都应给出人话建议");
        assertTrue(analysis.logSnippet().contains(evidence), "日志片段应包含命中行: " + analysis.logSnippet());
        assertTrue(analysis.rawLog().contains(evidence), "rawLog 应保留报告原文");
    }

    @Test
    void outOfMemoryWinsOverEveryOtherPattern() throws IOException {
        writeReport("crash-2026-01-01_00.00.00-client.txt",
                "java.lang.NoSuchMethodError: a\n"
                        + "java.lang.NoClassDefFoundError: b\n"
                        + "Incompatible mods found\n"
                        + "Caught exception from c\n"
                        + "DuplicateModsFoundException\n"
                        + "UnsupportedClassVersionError\n"
                        + "java.lang.OutOfMemoryError: Java heap space\n");

        assertEquals("内存不足", CrashAnalyzer.analyze(gameDir).title());
    }

    @Test
    void moreSpecificRulesWinOverLaterGenericRules() throws IOException {
        // 缺前置（第 4 条）应压过缺类（第 6 条）与 Mod 版本不匹配（第 7 条）
        writeReport("crash-a.txt",
                "Missing required dependency: flywheel\n"
                        + "java.lang.NoClassDefFoundError: com/example/Missing\n"
                        + "java.lang.NoSuchMethodError: foo\n");
        assertEquals("缺少前置 Mod", CrashAnalyzer.analyze(gameDir).title());

        // Mod 崩溃（第 5 条）应压过缺类（第 6 条）
        writeReport("crash-b.txt",
                "Caught exception from sodium\njava.lang.NoClassDefFoundError: com/example/Missing\n");
        Files.setLastModifiedTime(gameDir.resolve("crash-reports/crash-b.txt"),
                FileTime.from(Instant.now().plusSeconds(60)));
        assertEquals("某个 Mod 加载崩溃", CrashAnalyzer.analyze(gameDir).title());

        // 缺类（第 6 条）应压过版本不匹配（第 7 条）与不兼容（第 8 条）
        writeReport("crash-c.txt",
                "java.lang.NoClassDefFoundError: com/example/Missing\n"
                        + "java.lang.NoSuchMethodError: foo\n"
                        + "conflicting mods: a, b\n");
        Files.setLastModifiedTime(gameDir.resolve("crash-reports/crash-c.txt"),
                FileTime.from(Instant.now().plusSeconds(120)));
        assertEquals("缺少依赖类", CrashAnalyzer.analyze(gameDir).title());
    }

    @Test
    void unknownCrashWithoutAnyKeywordFallsBackToUnrecognizedReason() throws IOException {
        String report = "line one\nline two\nline three\nnothing familiar here\nline five\n";
        writeReport("crash-2026-01-01_00.00.00-client.txt", report);

        CrashAnalyzer.Analysis analysis = CrashAnalyzer.analyze(gameDir);

        assertEquals("游戏崩溃（原因未识别）", analysis.title());
        assertTrue(analysis.reason().contains("没有匹配到常见错误"), analysis.reason());
        assertEquals(report, analysis.rawLog());
        assertTrue(analysis.logSnippet().contains("nothing familiar here"));
    }

    @Test
    void newestCrashReportIsUsedInsteadOfOlderReportOrLatestLog() throws IOException {
        String olderText = "older report\njava.lang.OutOfMemoryError: Java heap space";
        String newerText = "newer report\njava.lang.NoSuchMethodError: 'void foo()'";
        Path older = writeReport("crash-2026-01-01_10.00.00-client.txt", olderText);
        Path newer = writeReport("crash-2026-01-02_10.00.00-client.txt", newerText);
        Files.setLastModifiedTime(older, FileTime.from(Instant.parse("2026-01-01T10:00:00Z")));
        Files.setLastModifiedTime(newer, FileTime.from(Instant.parse("2026-01-02T10:00:00Z")));
        // crash-reports 里的子目录不算报告
        Files.createDirectories(gameDir.resolve("crash-reports").resolve("archive"));
        // latest.log 的优先级低于任何崩溃报告
        writeLog("java.lang.UnsupportedClassVersionError: class file major version 65");

        CrashAnalyzer.Analysis analysis = CrashAnalyzer.analyze(gameDir);

        assertEquals("Mod 版本不匹配", analysis.title());
        assertEquals(newerText, analysis.rawLog());
        assertFalse(analysis.rawLog().contains("OutOfMemoryError"));
    }

    @Test
    void fallsBackToTailOfLatestLogWhenNoCrashReportExists() throws IOException {
        StringBuilder log = new StringBuilder();
        log.append("HEAD-MARKER-SHOULD-BE-DROPPED\n");
        for (int i = 0; i < 350; i++) {
            log.append("filler line ").append(i).append('\n');
        }
        log.append("Caught exception from sodium (sodium)\n");
        log.append("at net.minecraft.client.Minecraft.run(Minecraft.java:1000)\n");
        writeLog(log.toString());
        Files.createDirectories(gameDir.resolve("crash-reports")); // 空目录 => 回退到日志

        CrashAnalyzer.Analysis analysis = CrashAnalyzer.analyze(gameDir);

        assertEquals("某个 Mod 加载崩溃", analysis.title());
        assertFalse(analysis.rawLog().contains("HEAD-MARKER-SHOULD-BE-DROPPED"), "只保留日志尾部 300 行");
        assertTrue(analysis.rawLog().contains("Caught exception from sodium"));
        assertTrue(analysis.logSnippet().contains("Caught exception from sodium"));
        assertTrue(analysis.logSnippet().contains("at net.minecraft.client.Minecraft.run(Minecraft.java:1000)"));
    }

    @Test
    void blankCrashReportFallsBackToLatestLog() throws IOException {
        writeReport("crash-2026-01-01_00.00.00-client.txt", "   \r\n\t\n");
        writeLog("java.lang.OutOfMemoryError: Java heap space\n\tat foo.Bar\n");

        CrashAnalyzer.Analysis analysis = CrashAnalyzer.analyze(gameDir);

        assertEquals("内存不足", analysis.title());
        assertTrue(analysis.rawLog().contains("OutOfMemoryError"));
        assertFalse(analysis.rawLog().contains("crash-2026"));
    }

    @Test
    void missingReportAndLogReturnEnvironmentOnlyFallback() throws IOException {
        CrashAnalyzer.Analysis analysis = CrashAnalyzer.analyze(gameDir);

        assertEquals("游戏意外退出", analysis.title());
        assertTrue(analysis.reason().contains("没有找到崩溃报告或日志"), analysis.reason());
        assertEquals("", analysis.logSnippet());
        assertEquals("", analysis.rawLog());

        // 只有空白的 latest.log 同样走兜底
        writeLog("  \n\n ");
        CrashAnalyzer.Analysis blankLog = CrashAnalyzer.analyze(gameDir);
        assertEquals("游戏意外退出", blankLog.title());
        assertEquals("", blankLog.rawLog());
    }

    @Test
    void nullGameDirAndOnlyDirectoriesAreHandledSafely() throws IOException {
        CrashAnalyzer.Analysis nullDir = CrashAnalyzer.analyze(null);
        assertEquals("游戏意外退出", nullDir.title());
        assertEquals("", nullDir.rawLog());

        Files.createDirectories(gameDir.resolve("crash-reports").resolve("archive"));
        Files.createDirectories(gameDir.resolve("logs").resolve("latest.log")); // 是目录不是文件
        CrashAnalyzer.Analysis onlyDirs = CrashAnalyzer.analyze(gameDir);
        assertEquals("游戏意外退出", onlyDirs.title());
        assertEquals("", onlyDirs.rawLog());
    }

    @Test
    void snippetIncludesTwoLinesBeforeAndSixAfterTheMatch() throws IOException {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 12; i++) {
            if (i == 4) {
                sb.append("java.lang.NoSuchFieldError: INSTANCE\n");
            } else {
                sb.append("line-").append(i).append('\n');
            }
        }
        writeReport("crash-2026-01-01_00.00.00-client.txt", sb.toString());

        String snippet = CrashAnalyzer.analyze(gameDir).logSnippet();

        assertTrue(snippet.contains("line-2\nline-3\njava.lang.NoSuchFieldError: INSTANCE\nline-5"), snippet);
        assertTrue(snippet.contains("line-10"), snippet);
        assertFalse(snippet.contains("line-1\n"), "匹配行前 2 行之前的内容不应出现在片段里: " + snippet);
        assertFalse(snippet.contains("line-11"), "匹配行后 6 行之后的内容不应出现在片段里: " + snippet);
    }

    @Test
    void snippetIsCappedAtTwelveHundredCharacters() throws IOException {
        String longLine = "x".repeat(400);
        StringBuilder sb = new StringBuilder("java.lang.NoSuchMethodError: foo\n");
        for (int i = 0; i < 6; i++) {
            sb.append(longLine).append('\n');
        }
        writeReport("crash-2026-01-01_00.00.00-client.txt", sb.toString());

        String snippet = CrashAnalyzer.analyze(gameDir).logSnippet();

        assertTrue(snippet.endsWith("\n…"), "超长片段应截断并带省略号");
        assertTrue(snippet.length() <= 1202, "片段长度应被限制，实际 " + snippet.length());
        assertTrue(snippet.startsWith("java.lang.NoSuchMethodError: foo"));
    }

    @Test
    void saveFullLogWritesEnvironmentReportAndSortedModList() throws IOException {
        String raw = "---- Minecraft Crash Report ----\n"
                + "java.lang.OutOfMemoryError: Java heap space\n"
                + "保留的完整日志内容：".repeat(200) + "\n";
        writeReport("crash-2026-01-01_00.00.00-client.txt", raw);
        Path mods = Files.createDirectories(gameDir.resolve("mods"));
        Files.writeString(mods.resolve("z-last.jar"), "x");
        Files.writeString(mods.resolve("a-first.jar"), "x");
        Files.createDirectories(mods.resolve("nested.jar")); // 目录不算 Mod

        CrashAnalyzer.Analysis analysis = CrashAnalyzer.analyze(gameDir);
        assertEquals("内存不足", analysis.title());
        assertEquals(raw, analysis.rawLog(), "rawLog 必须是报告全文，不能只留片段");

        Path saved = CrashAnalyzer.saveFullLog(gameDir, analysis, "1.20.1-forge-47.2.0",
                "Java 17.0.20 (Corretto)", 4096);

        assertEquals(gameDir.toAbsolutePath().normalize(), saved.toAbsolutePath().normalize().getParent());
        assertTrue(saved.getFileName().toString().startsWith("NPL-崩溃日志-"));
        assertTrue(saved.getFileName().toString().endsWith(".txt"));

        String text = Files.readString(saved, StandardCharsets.UTF_8);
        assertTrue(text.startsWith("NullPointer Launcher 崩溃日志\n"), "应包含标题");
        assertTrue(text.contains("生成时间: "), "应包含生成时间");
        assertTrue(text.contains("游戏版本: 1.20.1-forge-47.2.0\n"));
        assertTrue(text.contains("Java: Java 17.0.20 (Corretto)\n"));
        assertTrue(text.contains("内存分配: 4096 MB\n"));
        assertTrue(text.contains("操作系统: " + System.getProperty("os.name") + " "
                + System.getProperty("os.version") + " (" + System.getProperty("os.arch") + ")\n"));
        assertTrue(text.contains("【分析结论】\n内存不足\n"));
        assertTrue(text.contains(analysis.reason()));
        assertTrue(text.contains("【崩溃报告 / 游戏日志】\n" + raw + "\n\n"), "应原样包含完整崩溃报告");
        assertTrue(text.contains("【Mod 列表】\na-first.jar\nz-last.jar\n"), "Mod 列表应排序且只列文件");
        assertFalse(text.contains("nested.jar"));
    }

    @Test
    void saveFullLogHandlesMissingMetadataAndMissingOrEmptyModsDir() throws IOException {
        CrashAnalyzer.Analysis empty = new CrashAnalyzer.Analysis("游戏意外退出", "原因文本", "", "");

        Path saved = CrashAnalyzer.saveFullLog(gameDir, empty, null, null, 2048);
        String text = Files.readString(saved, StandardCharsets.UTF_8);
        assertTrue(text.contains("游戏版本: 未知\n"));
        assertTrue(text.contains("Java: 未知\n"));
        assertTrue(text.contains("内存分配: 2048 MB\n"));
        assertTrue(text.contains("（没有找到崩溃报告或日志）"));
        assertTrue(text.contains("【Mod 列表】\n（没有 mods 目录）\n"));

        Files.createDirectories(gameDir.resolve("mods"));
        Path savedEmpty = CrashAnalyzer.saveFullLog(gameDir, empty, "1.21.1", "Java 21", 1024);
        String textEmpty = Files.readString(savedEmpty, StandardCharsets.UTF_8);
        assertTrue(textEmpty.contains("【Mod 列表】\n（mods 目录为空）\n"));
    }

    @Test
    void saveFullLogOnlyListsJarsAndNeverOverwritesAnExistingReport() throws IOException {
        Path mods = Files.createDirectories(gameDir.resolve("mods"));
        Files.writeString(mods.resolve("sodium.jar"), "x");
        Files.writeString(mods.resolve("old-mod.jar.disabled"), "x");
        Files.writeString(mods.resolve("notes.txt"), "x");
        Files.writeString(mods.resolve("icon.png"), "x");
        CrashAnalyzer.Analysis analysis = new CrashAnalyzer.Analysis("游戏意外退出", "原因文本", "", "");

        Path first = CrashAnalyzer.saveFullLog(gameDir, analysis, "1.20.1", "Java 17", 2048);
        // 同一秒内连续保存两次：以前文件名只到秒会互相覆盖，后一份把前一份悄悄顶掉
        Path second = CrashAnalyzer.saveFullLog(gameDir, analysis, "1.20.1", "Java 17", 2048);

        assertFalse(first.equals(second), "两次保存必须落到不同文件");
        assertTrue(Files.exists(first) && Files.size(first) > 0, "先保存的报告不能被后一次覆盖或删除");
        assertTrue(Files.exists(second) && Files.size(second) > 0);
        String text = Files.readString(first, StandardCharsets.UTF_8);
        assertTrue(text.contains("【Mod 列表】\nold-mod.jar.disabled\nsodium.jar\n"),
                "只列 jar / jar.disabled 并排序，实际: " + text);
        assertFalse(text.contains("notes.txt"));
        assertFalse(text.contains("icon.png"));
    }
}
