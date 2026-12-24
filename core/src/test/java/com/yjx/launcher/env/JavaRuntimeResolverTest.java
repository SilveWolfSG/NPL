package com.yjx.launcher.env;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JavaRuntimeResolverTest {

    @TempDir
    Path tempDir;

    private String originalJavaDirs;

    @BeforeEach
    void rememberProperty() {
        originalJavaDirs = System.getProperty("ylauncher.javaDirs");
    }

    @AfterEach
    void restoreProperty() {
        if (originalJavaDirs == null) {
            System.clearProperty("ylauncher.javaDirs");
        } else {
            System.setProperty("ylauncher.javaDirs", originalJavaDirs);
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    private static String exeName() {
        return isWindows() ? "java.exe" : "java";
    }

    /** 造一个带 release 文件的假 JDK 目录（无需真的可执行，detectMajorVersion 会先读 release）。 */
    private static Path fakeJdkHome(Path home, String javaVersion) throws IOException {
        Files.createDirectories(home.resolve("bin"));
        Files.writeString(home.resolve("bin").resolve(exeName()), "fake", StandardCharsets.UTF_8);
        Files.writeString(home.resolve("release"),
                "IMPLEMENTOR=\"Fake\"\nJAVA_VERSION=\"" + javaVersion + "\"\n", StandardCharsets.UTF_8);
        return home.resolve("bin").resolve(exeName()).toAbsolutePath().normalize();
    }

    @Test
    void parseMajorHandlesLegacyAndModernVersionStrings() {
        assertEquals(8, JavaRuntimeResolver.parseMajor("1.8.0_292"));
        assertEquals(8, JavaRuntimeResolver.parseMajor("1.8"));
        assertEquals(7, JavaRuntimeResolver.parseMajor("1.7.0_80"));
        assertEquals(11, JavaRuntimeResolver.parseMajor("11.0.2"));
        assertEquals(17, JavaRuntimeResolver.parseMajor("17"));
        assertEquals(17, JavaRuntimeResolver.parseMajor("17.0.20.1"));
        assertEquals(21, JavaRuntimeResolver.parseMajor("21.0.13.1"));
        assertEquals(21, JavaRuntimeResolver.parseMajor("21-ea+35"));

        assertEquals(-1, JavaRuntimeResolver.parseMajor(null));
        assertEquals(-1, JavaRuntimeResolver.parseMajor(""));
        assertEquals(-1, JavaRuntimeResolver.parseMajor("abc"));
        assertEquals(-1, JavaRuntimeResolver.parseMajor("1.x"));
        assertEquals(-1, JavaRuntimeResolver.parseMajor("java-17"));
    }

    @Test
    void configurableDirsAreScannedDeduplicatedAndSortedByMajor() throws IOException {
        Path base = Files.createDirectories(tempDir.resolve("runtimes"));
        Path home98 = base.resolve("fake-98");
        Path exe98 = fakeJdkHome(home98, "98.0.1");

        // 自动下载的 JRE 解压后多一层：fake-99/jdk-99.5.0/bin/java
        Path root99 = Files.createDirectories(base.resolve("fake-99"));
        Path home99 = root99.resolve("jdk-99.5.0");
        Path exe99 = fakeJdkHome(home99, "99.5.0");

        // 重复列出同一目录 + 多一层目录，验证去重与嵌套识别
        System.setProperty("ylauncher.javaDirs",
                home98 + "," + root99 + "," + home98);

        List<JavaRuntimeResolver.JavaRuntime> all = JavaRuntimeResolver.scan();

        List<JavaRuntimeResolver.JavaRuntime> fake98 = all.stream()
                .filter(r -> r.javaExe().equals(exe98)).toList();
        List<JavaRuntimeResolver.JavaRuntime> fake99 = all.stream()
                .filter(r -> r.javaExe().equals(exe99)).toList();
        assertEquals(1, fake98.size(), "同一路径只应出现一次");
        assertEquals(1, fake99.size(), "多一层子目录里的 java 也应被发现");
        assertEquals(98, fake98.get(0).majorVersion());
        assertEquals("fake-98", fake98.get(0).label());
        assertEquals(99, fake99.get(0).majorVersion());
        assertEquals("jdk-99.5.0", fake99.get(0).label());
        assertTrue(fake99.get(0).toString().contains("jdk-99.5.0")
                && fake99.get(0).toString().contains("Java 99"));

        // 整个列表按 majorVersion 升序
        for (int i = 1; i < all.size(); i++) {
            assertTrue(all.get(i - 1).majorVersion() <= all.get(i).majorVersion(),
                    "scan() 结果应按 majorVersion 升序: " + all);
        }

        // select(required)：选 >= required 的最小版本
        JavaRuntimeResolver.JavaRuntime selected98 = JavaRuntimeResolver.select(98);
        assertNotNull(selected98);
        assertEquals(98, selected98.majorVersion());
        assertEquals(exe98, selected98.javaExe());

        JavaRuntimeResolver.JavaRuntime selected99 = JavaRuntimeResolver.select(99);
        assertNotNull(selected99);
        assertEquals(99, selected99.majorVersion());
        assertEquals(exe99, selected99.javaExe());

        // 这台机器不可能装 Java 100+，所以要求 100 应返回 null（没有满足条件的运行时）
        assertNull(JavaRuntimeResolver.select(100));
    }

    @Test
    void selectZeroPrefersCurrentJvm() {
        JavaRuntimeResolver.JavaRuntime current = JavaRuntimeResolver.select(0);
        assertNotNull(current);
        assertEquals(JavaRuntimeResolver.currentJvmExecutable(), current.javaExe(),
                "required<=0 表示优先用当前 JVM");
        assertEquals(17, current.majorVersion(), "测试由 JDK 17 toolchain 运行");
    }

    @Test
    void runtimeWhoseVersionCannotBeDetectedIsSkipped() throws IOException {
        Path broken = Files.createDirectories(tempDir.resolve("runtimes").resolve("broken"));
        Files.createDirectories(broken.resolve("bin"));
        // 假的可执行文件 + 没有 release：读不到版本，探测进程也会失败
        Files.writeString(broken.resolve("bin").resolve(exeName()), "not an executable", StandardCharsets.UTF_8);
        Files.writeString(broken.resolve("release"), "IMPLEMENTOR=\"Fake\"\n", StandardCharsets.UTF_8);
        System.setProperty("ylauncher.javaDirs", broken.toString());

        Path brokenExe = broken.resolve("bin").resolve(exeName()).toAbsolutePath().normalize();
        List<JavaRuntimeResolver.JavaRuntime> all = JavaRuntimeResolver.scan();

        assertTrue(all.stream().noneMatch(r -> r.javaExe().equals(brokenExe)),
                "版本号无法识别的目录不应进入候选列表");
        assertFalse(all.isEmpty(), "当前 JVM 本身应仍在候选列表里");
    }

    @Test
    void currentJvmExecutablePointsIntoJavaHomeBin() {
        Path expected = Path.of(System.getProperty("java.home"), "bin", exeName())
                .toAbsolutePath().normalize();
        assertEquals(expected, JavaRuntimeResolver.currentJvmExecutable());
    }
}
