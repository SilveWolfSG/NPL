package com.yjx.launcher.cli;

import com.yjx.launcher.LauncherPaths;
import com.yjx.launcher.install.Installer;
import com.yjx.launcher.launch.LaunchBuilder;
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
            case "install" -> {
                requireVersion(a);
                new Installer(paths).install(a.get(1), new ConsoleListener());
            }
            case "run" -> {
                requireVersion(a);
                Installer.Installed installed = new Installer(paths).install(a.get(1), new ConsoleListener());
                LaunchBuilder lb = new LaunchBuilder(paths);
                String javaPath = javaExecutable();
                System.out.println("[启动] " + javaPath);
                List<String> command = lb.buildCommand(installed,
                        LaunchBuilder.OfflineAccount.of(username),
                        LaunchBuilder.LaunchOptions.defaults(javaPath));
                System.out.println("[命令] " + String.join(" ", command));
                Process p = lb.launch(command, paths.root());
                System.out.println("[运行中] pid=" + p.pid());
                System.out.println("[退出码] " + p.waitFor());
            }
            default -> usage();
        }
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
                  install <版本>               仅下载
                  run     <版本>               下载并启动
                选项:
                  --dir <目录>                 游戏目录（默认 .minecraft）
                  --username <名字>            离线用户名（默认当前系统用户名）
                示例:
                  run 1.20.1 --dir D:\\MC测试 --username Steve
                """);
    }

    /** 控制台进度输出（节流，避免刷屏）。 */
    private static final class ConsoleListener implements Installer.Listener {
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
