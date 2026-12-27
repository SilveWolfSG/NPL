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
            case "search" -> {
                if (a.size() < 2) {
                    System.out.println("用法: search <关键词> [MC版本] [加载器: fabric/forge/neoforge]");
                    return;
                }
                String q = a.get(1);
                String mc = a.size() > 2 ? a.get(2) : null;
                com.yjx.launcher.loader.LoaderType lt = a.size() > 3
                        ? com.yjx.launcher.loader.LoaderType.fromId(a.get(3))
                        : com.yjx.launcher.loader.LoaderType.FABRIC;
                try (LauncherService svc = new LauncherService(Path.of(dir))) {
                    var r = svc.modrinth().search(q, mc, lt, 0, 8);
                    System.out.println("Modrinth 共 " + r.totalHits() + " 个结果（显示前 " + r.hits().size() + "）：");
                    for (var h : r.hits()) {
                        System.out.println();
                        System.out.println("  " + h.title() + "   [" + h.author() + "]   "
                                + String.format("%,d", h.downloads()) + " 次下载");
                        System.out.println("    " + h.description());
                    }
                }
            }
            case "runtimes" -> listRuntimes();
            case "resource" -> {
                if (a.size() < 2) {
                    ResourceCommand.run(List.of("--help"));
                    return;
                }
                ResourceCommand.run(new ArrayList<>(a.subList(1, a.size())));
            }
            case "jre" -> {
                if (a.size() < 2) {
                    System.out.println("用法: jre <大版本>   例如 jre 21 / jre 25（缺失时自动下载 Temurin）");
                    return;
                }
                int ver;
                try {
                    ver = Integer.parseInt(a.get(1));
                } catch (NumberFormatException e) {
                    System.out.println("版本号不合法: " + a.get(1));
                    return;
                }
                if (com.yjx.launcher.env.JreDownloader.isInstalled(ver)) {
                    System.out.println("Java " + ver + " 已存在: "
                            + com.yjx.launcher.env.JreDownloader.findJavaExe(
                                    com.yjx.launcher.env.JreDownloader.installDir(ver)));
                    return;
                }
                var exe = com.yjx.launcher.env.JreDownloader.download(ver, (stage, done, total) -> {
                    if (total > 0) {
                        System.out.print("\r  " + stage + "  " + (done * 100 / total) + "%   ");
                    } else {
                        System.out.print("\r  " + stage + "   ");
                    }
                });
                System.out.println("\nJava " + ver + " 已就绪: " + exe);
            }
            case "login" -> {
                if (a.size() < 2) {
                    System.out.println("用法: login <client_id>   （在 Azure 门户注册公共客户端应用后获得）");
                    return;
                }
                doLogin(Path.of(dir), a.get(1));
            }
            case "account" -> {
                try (LauncherService svc = new LauncherService(Path.of(dir))) {
                    var loaded = svc.loadSavedAccount();
                    var acc = loaded.account() == null
                            ? null
                            : com.yjx.launcher.auth.AccountStore.toAccountInfo(loaded.account());
                    if (acc == null) {
                        System.out.println("尚未登录正版账号（当前使用离线身份）");
                    } else {
                        System.out.println("已登录: " + acc.username() + "  uuid=" + acc.uuid()
                                + "  userType=" + acc.userType());
                    }
                    // 读取 / 迁移失败原因、旧目录明文副本残留提醒都走标准错误，不吞告警
                    printAccountWarning(loaded.message());
                }
            }
            case "logout" -> {
                try (LauncherService svc = new LauncherService(Path.of(dir))) {
                    svc.logout();
                    System.out.println("已退出正版账号");
                    // 登出只删主账号文件；旧目录里的明文副本还在的话，再读一次把残留提醒带给用户
                    printAccountWarning(svc.loadSavedAccount().message());
                }
            }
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
            case "fabric", "forge", "neoforge", "loader" -> {
                // loader <fabric|forge|neoforge> <MC版本> [加载器版本]；
                // fabric / forge / neoforge 是老写法，等价于对应类型的 loader
                boolean generic = "loader".equals(cmd);
                int base = generic ? 2 : 1;
                LoaderType type = LoaderType.fromId(generic ? (a.size() > 1 ? a.get(1) : null) : cmd);
                if (type == null || a.size() <= base) {
                    System.out.println("用法: loader <fabric|forge|neoforge> <MC版本> [加载器版本]");
                    System.out.println("      fabric/forge/neoforge <MC版本> [加载器版本] 也可（老写法）");
                    return;
                }
                String mc = a.get(base);
                String loaderVersion = a.size() > base + 1 ? a.get(base + 1) : null;
                try (LauncherService svc = new LauncherService(Path.of(dir))) {
                    ConsoleListener listener = new ConsoleListener();
                    if (loaderVersion == null) {
                        var list = svc.listLoaderVersions(type, mc);
                        if (list.isEmpty()) {
                            System.out.println("没有找到 " + mc + " 可用的 " + type.displayName() + " 版本");
                            return;
                        }
                        loaderVersion = list.stream()
                                .filter(com.yjx.launcher.loader.LoaderVersion::recommended)
                                .findFirst().orElse(list.get(0)).version();
                        System.out.println("[选用加载器] " + type.displayName() + " " + loaderVersion + "（推荐）");
                    }
                    if (loaderVersion != null) {
                        String newId = svc.installLoader(type, mc, loaderVersion, listener);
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

    /** 设备码登录：终端显示代码，用户去浏览器输入，这里轮询等待。 */
    private static void doLogin(Path dir, String clientId) throws Exception {
        try (LauncherService svc = new LauncherService(dir)) {
            var auth = svc.microsoftAuth(clientId);
            System.out.println("[1/3] 请求设备码…");
            var dc = auth.requestDeviceCode();

            System.out.println();
            System.out.println("  请打开浏览器访问: " + dc.verificationUri());
            System.out.println("  输入代码:         " + dc.userCode());
            System.out.println("  （有效期 " + dc.expiresIn() + " 秒）");
            System.out.println();

            long deadline = System.currentTimeMillis() + dc.expiresIn() * 1000L;
            com.yjx.launcher.auth.MicrosoftToken token = null;
            System.out.print("[2/3] 等待授权");
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(Math.max(1, dc.interval()) * 1000L);
                var r = auth.pollToken(dc.deviceCode());
                if (r instanceof com.yjx.launcher.auth.MicrosoftAuth.Authorized ok) {
                    token = ok.token();
                    break;
                }
                if (r instanceof com.yjx.launcher.auth.MicrosoftAuth.Failed bad) {
                    System.out.println();
                    System.out.println("[失败] " + bad.reason());
                    return;
                }
                System.out.print(".");
            }
            System.out.println();
            if (token == null) {
                System.out.println("[失败] 等待超时，请重新登录");
                return;
            }

            System.out.println("[3/3] 换取 Minecraft 身份…");
            var account = svc.completeMicrosoftLogin(clientId, token);
            System.out.println();
            System.out.println("登录成功: " + account.username() + "  uuid=" + account.uuid());
            System.out.println("现在启动游戏会自动使用正版身份");
            printAccountWarning(svc.loadSavedAccount().message());
        }
    }

    /** 把账号读取 / 迁移告警打到标准错误；没有告警时什么都不输出。 */
    private static void printAccountWarning(String message) {
        if (message == null || message.isBlank()) {
            return;
        }
        for (String line : message.split("\\R")) {
            if (!line.isBlank()) {
                System.err.println("警告: " + line);
            }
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
        if (m == null) {
            throw new java.io.IOException("版本清单解析失败（响应为空）: " + MojangSource.MANIFEST_URL);
        }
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
                  loader  <fabric|forge|neoforge> <MC版本> [加载器版本]
                                             安装任意加载器（Forge/NeoForge 会运行官方 installer）

                资源搜索（CurseForge 镜像 + Modrinth 双源）:
                  resource <类型> [关键词] [--mc 版本] [--loader fabric] [--source all]
                  resource categories [类型]           打印分类表
                  resource versions --project mr:sodium
                  resource download --project mr:sodium
                  （完整参数见 cli resource --help）

                账号:
                  login   <client_id>         微软正版登录（设备码流程）
                  account                     查看当前登录的账号
                  logout                      退出正版账号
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
