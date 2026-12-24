package com.yjx.launcher.env;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 扫描本机可用的 Java 运行时，并按版本要求挑选合适的 JRE。
 *
 * 候选来源（按优先级）：
 * 1. 系统属性 ylauncher.javaDirs（逗号分隔的目录，用户可强制指定）
 * 2. JAVA_HOME
 * 3. 当前 JVM（java.home）
 * 4. %APPDATA%\.minecraft\runtime\*（官方启动器下载的 JRE）
 * 5. 常见安装目录（Program Files 下的 Java / Eclipse Adoptium / Microsoft / Zulu）
 */
public final class JavaRuntimeResolver {

    /** 一套可用的 Java 运行时。 */
    public record JavaRuntime(Path javaExe, int majorVersion, String label) {
        @Override
        public String toString() {
            return label + " (Java " + majorVersion + ") -> " + javaExe;
        }
    }

    private JavaRuntimeResolver() {
    }

    /** 扫描所有可用运行时，按 majorVersion 升序返回，同一路径去重。 */
    public static List<JavaRuntime> scan() {
        Map<String, JavaRuntime> found = new LinkedHashMap<>();

        for (Path dir : candidateRoots()) {
            collect(dir, found);
        }

        List<JavaRuntime> list = new ArrayList<>(found.values());
        list.sort(Comparator.comparingInt(JavaRuntime::majorVersion));
        return list;
    }

    /** 选择一个 majorVersion >= required 的最小运行时；required<=0 表示用当前 JVM。 */
    public static JavaRuntime select(int requiredMajor) {
        if (requiredMajor <= 0) {
            return findCurrent(scan());
        }
        List<JavaRuntime> all = scan();
        return all.stream()
                .filter(r -> r.majorVersion() >= requiredMajor)
                .min(Comparator.comparingInt(JavaRuntime::majorVersion))
                .orElse(null);
    }

    private static JavaRuntime findCurrent(List<JavaRuntime> all) {
        Path current = currentJvmExecutable();
        for (JavaRuntime r : all) {
            if (r.javaExe().equals(current)) {
                return r;
            }
        }
        // 当前 JVM 不在扫描结果里（例如 release 文件缺失且 -version 探测失败），
        // 也要返回正在跑的这个 JVM。以前返回 all.get(0) 是最老的那个运行时，
        // 可能拿 Java 8 去跑要求 Java 17 的东西。
        return new JavaRuntime(current, Runtime.version().feature(), "当前 JVM");
    }

    public static Path currentJvmExecutable() {
        String home = System.getProperty("java.home");
        boolean win = isWindows();
        return Path.of(home, "bin", win ? "java.exe" : "java").toAbsolutePath().normalize();
    }

    private static List<Path> candidateRoots() {
        List<Path> roots = new ArrayList<>();
        boolean win = isWindows();
        String exe = win ? "java.exe" : "java";

        String custom = System.getProperty("ylauncher.javaDirs", "");
        for (String s : custom.split(",")) {
            Path p = safePath(s);
            if (p != null) {
                roots.add(p);
            }
        }
        Path javaHome = safePath(System.getenv("JAVA_HOME"));
        if (javaHome != null) {
            roots.add(javaHome);
        }
        Path currentHome = safePath(System.getProperty("java.home"));
        if (currentHome != null) {
            roots.add(currentHome);
        }

        Path appData = safePath(System.getenv("APPDATA"));
        if (appData != null) {
            Path official = appData.resolve(".minecraft").resolve("runtime");
            if (Files.isDirectory(official)) {
                try (var children = Files.list(official)) {
                    children.filter(Files::isDirectory).forEach(roots::add);
                } catch (IOException ignored) {
                    // 忽略枚举失败
                }
            }
        }

        if (win) {
            for (String base : List.of(
                    "C:\\Program Files\\Java",
                    "C:\\Program Files\\Eclipse Adoptium",
                    "C:\\Program Files\\Microsoft",
                    "C:\\Program Files\\Zulu",
                    "C:\\Program Files\\BellSoft")) {
                Path p = Path.of(base);
                if (Files.isDirectory(p)) {
                    try (var children = Files.list(p)) {
                        children.filter(Files::isDirectory).forEach(roots::add);
                    } catch (IOException ignored) {
                        // 忽略
                    }
                }
            }
        }

        // 启动器自己下载管理的 JRE（~/.nullpointer/jre/temurin-XX/）
        Path managed = com.yjx.launcher.AppPaths.configDir().resolve("jre");
        if (Files.isDirectory(managed)) {
            try (var children = Files.list(managed)) {
                children.filter(Files::isDirectory).forEach(roots::add);
            } catch (IOException ignored) {
                // 忽略
            }
        }

        // 去重；根目录本身或它的一层子目录里有 java 可执行文件才算有效
        // （自动下载的 Temurin 解压后是多一层：temurin-21/jdk-21.x-jre/bin/java.exe）
        List<Path> valid = new ArrayList<>();
        for (Path root : roots) {
            if (root == null) {
                continue;
            }
            try {
                if (!hasJavaExe(root, exe)) {
                    continue;
                }
                Path normalized = root.toAbsolutePath().normalize();
                if (!valid.contains(normalized)) {
                    valid.add(normalized);
                }
            } catch (RuntimeException ignored) {
                // 单个候选路径非法（换目录、被删等）不能拖垮整个扫描
            }
        }
        return valid;
    }

    /**
     * 把环境变量 / 系统属性里的目录字符串转成 Path。
     *
     * <p>Windows 上 JAVA_HOME 带首尾引号（"C:\Program Files\Java\jdk-17"）很常见，
     * 直接 Path.of 会抛 InvalidPathException，以前会让整个 scan() 失败。空串、
     * 非法路径（含 &lt; &gt; | 等）一律返回 null 跳过。</p>
     */
    private static Path safePath(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.strip();
        if (s.length() >= 2
                && ((s.startsWith("\"") && s.endsWith("\""))
                || (s.startsWith("'") && s.endsWith("'")))) {
            s = s.substring(1, s.length() - 1).strip();
        }
        if (s.isEmpty()) {
            return null;
        }
        try {
            return Path.of(s);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean hasJavaExe(Path root, String exeName) {
        if (Files.isRegularFile(root.resolve("bin").resolve(exeName))) {
            return true;
        }
        if (!Files.isDirectory(root)) {
            return false;
        }
        try (var children = Files.list(root)) {
            return children.filter(Files::isDirectory)
                    .anyMatch(sub -> Files.isRegularFile(sub.resolve("bin").resolve(exeName)));
        } catch (IOException e) {
            return false;
        }
    }

    private static void collect(Path root, Map<String, JavaRuntime> found) {
        boolean win = isWindows();
        Path exe = root.resolve("bin").resolve(win ? "java.exe" : "java");
        if (Files.isRegularFile(exe)) {
            addRuntime(root, exe, found);
            return;
        }
        // 下载解压后的 JRE 常多一层（jdk-21.0.x-jre/bin/java.exe）
        if (Files.isDirectory(root)) {
            try (var children = Files.list(root)) {
                children.filter(Files::isDirectory).forEach(sub -> {
                    Path nested = sub.resolve("bin").resolve(win ? "java.exe" : "java");
                    if (Files.isRegularFile(nested)) {
                        addRuntime(sub, nested, found);
                    }
                });
            } catch (IOException ignored) {
                // 忽略
            }
        }
    }

    private static void addRuntime(Path root, Path exe, Map<String, JavaRuntime> found) {
        Path normalized = exe.toAbsolutePath().normalize();
        String key = normalized.toString().toLowerCase();
        if (found.containsKey(key)) {
            return;
        }
        int major = detectMajorVersion(root, exe);
        if (major <= 0) {
            return;
        }
        found.put(key, new JavaRuntime(normalized, major, describe(root)));
    }

    /** 优先读 release 文件，失败再跑 java -version。 */
    private static int detectMajorVersion(Path root, Path exe) {
        Path release = root.resolve("release");
        if (Files.isRegularFile(release)) {
            try {
                for (String line : Files.readAllLines(release, StandardCharsets.UTF_8)) {
                    if (line.startsWith("JAVA_VERSION=")) {
                        String v = line.substring("JAVA_VERSION=".length()).replace("\"", "").trim();
                        int major = parseMajor(v);
                        if (major > 0) {
                            return major;
                        }
                    }
                }
            } catch (IOException ignored) {
                // 落到进程探测
            }
        }
        return probeByProcess(exe);
    }

    /** "1.8.0_292" -> 8；"21.0.13.1" -> 21；"17" -> 17。 */
    public static int parseMajor(String version) {
        if (version == null) {
            return -1;
        }
        String[] parts = version.split("[.\\-_+]");
        if (parts.length == 0) {
            return -1;
        }
        try {
            if ("1".equals(parts[0]) && parts.length > 1) {
                return Integer.parseInt(parts[1]);
            }
            return Integer.parseInt(parts[0]);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static int probeByProcess(Path exe) {
        Process p = null;
        try {
            p = new ProcessBuilder(exe.toString(), "-version")
                    .redirectErrorStream(true)
                    .start();
            final Process process = p;
            java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
            Thread reader = new Thread(() -> {
                try (var in = process.getInputStream()) {
                    in.transferTo(captured);
                } catch (IOException ignored) {
                    // 进程超时被强杀时流会断开，已读到的部分仍可尝试解析
                }
            }, "npl-java-probe");
            reader.setDaemon(true);
            reader.start();
            // 以前先 readAllBytes 再 waitFor，没有超时：某个 java.exe 卡住不退出时
            // 整个运行时扫描会永远阻塞（进而卡住启动）。现在最多等 10 秒，超时强杀。
            if (!p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return -1;
            }
            reader.join(2000);
            String out = captured.toString(StandardCharsets.UTF_8);
            // 形如: openjdk version "17.0.20.1" 2026-08-18 LTS
            int q1 = out.indexOf('"');
            if (q1 < 0) {
                return -1;
            }
            int q2 = out.indexOf('"', q1 + 1);
            if (q2 < 0) {
                return -1;
            }
            return parseMajor(out.substring(q1 + 1, q2));
        } catch (InterruptedException e) {
            if (p != null) {
                p.destroyForcibly();
            }
            Thread.currentThread().interrupt();
            return -1;
        } catch (IOException | RuntimeException e) {
            if (p != null) {
                p.destroyForcibly();
            }
            return -1;
        }
    }

    private static String describe(Path root) {
        String name = root.getFileName() == null ? root.toString() : root.getFileName().toString();
        return name;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }
}
