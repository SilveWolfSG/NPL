package com.yjx.launcher.cli;

import com.yjx.launcher.LauncherPaths;
import com.yjx.launcher.LauncherService;
import com.yjx.launcher.env.JavaRuntimeResolver;
import com.yjx.launcher.install.Installer;
import com.yjx.launcher.loader.LoaderType;
import com.yjx.launcher.model.VersionManifest;
import com.yjx.launcher.net.Http;
import com.yjx.launcher.net.MojangSource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 命令行入口，MVP 用于验证完整链路：
 *   list                     列出版本
 *   install  <版本>          仅下载
 *   run      <版本>          下载并启动
 */
public final class Main {

    public static void main(String[] args) {
        try {
            run(args);
        } catch (Exception e) {
            System.err.println("[失败] " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static void run(String[] args) throws Exception {
        List<String> a = new ArrayList<>(List.of(args));
        String dir = ".minecraft";
        String username = System.getProperty("user.name");
        int idx = a.indexOf("--dir");
        if (idx >= 0 && idx + 1 < a.size()) {
            dir = a.remove(idx + 1);
            a.remove(idx);
        }
        idx = a.indexOf("--username");
        if (idx >= 0 && idx + 1 < a.size()) {
            username = a.remove(idx + 1);
            a.remove(idx);
        }

        if (a.isEmpty()) {
            usage();
            return;
        }
        String cmd = a.get(0);
        LauncherPaths paths = new LauncherPaths(Path.of(dir));

        switch (cmd) {
            case "list" -> listVersions();
            case "runtimes" -> listRuntimes();
            case "installed" -> {
                try (LauncherService svc = new LauncherService(Path.of(dir))) {
                    var list = svc.installedVersionDetails();
                    System.out.println("目录 " + svc.paths().root() + " 下已安装 " + list.size() + " 个版本：");
                    for (var v : list) {
                        String loader = v.loaderType() == null
                                ? "原版"
                                : v.loaderType().displayName() + " " + v.loaderVersion();
                        System.out.println("  " + v.id() + "   [" + loader + "]   mc=" + v.mcVersion());
                    }
                }
            }
            case "install" -> {
                requireVersion(a);
                new Installer(paths).install(a.get(1), new ConsoleListener());
            }
            case "run" -> {
                requireVersion(a);
                // 走 LauncherService：自动按版本要求挑选合适的 JRE
                try (LauncherService svc = new LauncherService(Path.of(dir))) {
                    ConsoleListener listener = new ConsoleListener();
                    Installer.Installed installed = svc.install(a.get(1), listener);
                    int required = LauncherService.requiredJavaOf(installed);
                    System.out.println("[Java] 该版本要求 Java " + (required > 0 ? required : "未知"));
                    Process p = svc.launch(installed, username, 4096);
                    System.out.println("[运行中] pid=" + p.pid());
                    System.out.println("[退出码] " + p.waitFor());
                }
            }
            case "fabric" -> {
                requireVersion(a);
                String mc = a.get(1);
                try (LauncherService svc = new LauncherService(Path.of(dir))) {
                    ConsoleListener listener = new ConsoleListener();
                    String loaderVersion = a.size() > 2 ? a.get(2) : null;
                    if (loaderVersion == null) {
                        var list = svc.listLoaderVersions(LoaderType.FABRIC, mc);
                        if (list.isEmpty()) {
                            System.out.println("没有找到 " + mc + " 可用的 Fabric 版本");
                        } else {
                            loaderVersion = list.stream()
                                    .filter(com.yjx.launcher.loader.LoaderVersion::recommended)
                                    .findFirst().orElse(list.get(0)).version();
                            System.out.println("[选用加载器] Fabric " + loaderVersion + "（推荐）");
                        }
                    }
                    if (loaderVersion != null) {
                        String newId = svc.installLoader(LoaderType.FABRIC, mc, loaderVersion, listener);
                        System.out.println("[完成] 已安装 " + newId);
                        System.out.println("启动: cli run " + newId + " --dir " + dir);
                    }
                }
            }
            default -> usage();
        }
    }

    private static void listRuntimes() {
        var list = JavaRuntimeResolver.scan();
        if (list.isEmpty()) {
            System.out.println("没有找到任何 Java 运行时");
            return;
        }
        System.out.println("检测到 " + list.size() + " 个 Java 运行时：");
        for (var r : list) {
            System.out.println("  Java " + r.majorVersion() + "  " + r.javaExe());
        }
        System.out.println();
        System.out.println("当前 JVM: Java " + Runtime.version().feature());
    }

    private static void requireVersion(List<String> a) {
        if (a.size() < 2) {
            usage();
            System.exit(2);
        }
    }

    private static void listVersions() throws Exception {
        MojangSource src = new MojangSource(new Http());
        VersionManifest m = src.fetchManifest();
        System.out.println("最新正式版: " + (m.latest == null ? "?" : m.latest.release)
                + "   最新快照: " + (m.latest == null ? "?" : m.latest.snapshot));
        System.out.println("共 " + (m.versions == null ? 0 : m.versions.size()) + " 个版本，前 20 个：");
        if (m.versions != null) {
            m.versions.stream().limit(20)
                    .forEach(v -> System.out.println("  " + v.id + "  [" + v.type + "]  " + v.releaseTime));
        }
    }

    private static String javaExecutable() {
        String home = System.getProperty("java.home");
        Path p = Path.of(home, "bin", isWindows() ? "java.exe" : "java");
        return p.toString();
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }
    private static void usage() {
        System.out.println("""
                用法: cli <命令> [参数]
                  list                        列出版本
                  installed                   列出本地已安装版本（含加载器归属）
                  runtimes                    列出本机可用的 Java 运行时
                  install <版本>               仅下载
                  run     <版本>               下载并启动
                  fabric  <MC版本> [加载器版本]  安装 Fabric（不填加载器版本则用推荐版）
                选项:
                  --dir <目录>                 游戏目录（默认 .minecraft）
                  --username <名字>            离线用户名（默认当前系统用户名）
                示例:
                  run 1.20.1 --dir D:\\MC测试 --username Steve
                """);
    }

    /** 控制台进度输出（节流，避免刷屏）。两个 Listener 接口方法签名一致，一处实现即可。 */
    private static final class ConsoleListener implements Installer.Listener, LauncherService.Listener {
        private String lastStage = "";
        private long lastPrint;

        @Override
        public void onStage(String stage, String detail) {
            if (!stage.equals(lastStage)) {
                System.out.println("\n[" + stage + "] " + detail);
                lastStage = stage;
            }
        }

        @Override
        public void onProgress(int done, int total, String current) {
            long now = System.currentTimeMillis();
            if (done == total || now - lastPrint > 300) {
                lastPrint = now;
                int pct = total == 0 ? 100 : (int) (done * 100L / total);
                System.out.print("\r  " + pct + "%  (" + done + "/" + total + ") " + shorten(current) + "      ");
                if (done == total) {
                    System.out.println();
                }
            }
        }

        private static String shorten(String s) {
            if (s == null) {
                return "";
            }
            return s.length() > 48 ? s.substring(0, 45) + "..." : s;
        }
    }
}
