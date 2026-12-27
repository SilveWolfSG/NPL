package com.yjx.launcher.ui;

import com.yjx.launcher.LauncherService;
import com.yjx.launcher.auth.AccountInfo;
import com.yjx.launcher.auth.AccountStoreException;
import com.yjx.launcher.auth.MicrosoftAuth;
import com.yjx.launcher.launch.LaunchBuilder;
import com.yjx.launcher.launch.LaunchScript;
import com.yjx.launcher.ui.config.LauncherConfig;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 导出脚本的无界面运行入口，由 {@link Launcher#main(String[])} 在进入 JavaFX 之前调用。
 *
 * <p>流程与界面里点「启动游戏」一致：按脚本里带过来的游戏根目录和版本 id 定位版本，
 * 按脚本里固定的模式解析当前账号（正版走 {@code ensureMicrosoftAccount} 续期，
 * 离线读启动器当前配置的离线用户名），再用当前启动设置组装真实的启动命令并拉起游戏。</p>
 *
 * <p>脚本是正版模式时，没有保存账号、读取失败或续期失败都直接输出原因并以非零码退出，
 * 不会退回离线身份；整个流程不会打印令牌，也不会弹出 JavaFX 窗口。</p>
 */
public final class ScriptLaunchRunner {

    /** 成功把游戏的退出码原样带回。 */
    public static final int EXIT_OK = 0;
    /** 定位版本 / 组装或拉起游戏失败。 */
    public static final int EXIT_LAUNCH_FAILED = 1;
    /** 脚本专用参数不合法。 */
    public static final int EXIT_BAD_ARGS = 2;
    /** 脚本要求的身份无法解析（正版不可用 / 没配置离线名）。 */
    public static final int EXIT_ACCOUNT = 3;

    private ScriptLaunchRunner() {
    }

    /** 进程入口：返回应交给 JVM 的退出码（成功时是游戏自己的退出码）。 */
    public static int run(String[] args) {
        try {
            return run(args, System.err, System.out);
        } catch (Throwable t) {
            // 兜底：任何没预料到的异常也要给出可读原因并非零退出，不能把堆栈甩给用户
            System.err.println("启动失败：" + safeMessage(t));
            return EXIT_LAUNCH_FAILED;
        }
    }

    static int run(String[] args, PrintStream err, PrintStream out) {
        LaunchScript.LaunchRequest request;
        try {
            request = LaunchScript.parseArgs(args);
        } catch (IllegalArgumentException e) {
            err.println("启动失败：" + safeMessage(e));
            return EXIT_BAD_ARGS;
        }
        Path gameDir = request.gameDir();
        String versionId = request.versionId();
        if (!Files.isDirectory(gameDir)) {
            err.println("启动失败：游戏目录不存在：" + gameDir);
            return EXIT_LAUNCH_FAILED;
        }
        Path versionJson = gameDir.resolve("versions").resolve(versionId).resolve(versionId + ".json");
        if (!Files.isRegularFile(versionJson)) {
            err.println("启动失败：找不到版本 " + versionId + "（缺少版本描述文件：" + versionJson
                    + "）。请在启动器里确认该版本已安装，再重新导出启动脚本。");
            return EXIT_LAUNCH_FAILED;
        }
        try {
            ScriptLaunchSupport.applyDownloadSources();
        } catch (RuntimeException ignored) {
            // 配置读不到就按核心默认下载源，不挡启动
        }
        LauncherService service = new LauncherService(gameDir);
        try {
            AccountInfo account;
            if (request.mode() == LaunchScript.Mode.OFFLINE) {
                String name;
                try {
                    name = ScriptLaunchSupport.resolveOfflineUsername(
                            LauncherConfig.offlineUsername(), System.getProperty("user.name"));
                } catch (IllegalArgumentException e) {
                    err.println("启动失败：" + e.getMessage());
                    return EXIT_ACCOUNT;
                }
                account = AccountInfo.offline(name);
            } else {
                AccountInfo fresh;
                try {
                    fresh = service.ensureMicrosoftAccount(LauncherConfig.microsoftClientId());
                } catch (MicrosoftAuth.AuthException e) {
                    err.println("启动失败：正版登录续期失败，无法以正版身份启动。" + premiumReason(e)
                            + "。该脚本导出为正版模式，不会自动改用离线身份；请重新打开启动器登录正版后再试。");
                    return EXIT_ACCOUNT;
                } catch (AccountStoreException e) {
                    err.println("启动失败：读取已保存的正版凭据失败：" + safeMessage(e)
                            + "。该脚本导出为正版模式，不会自动改用离线身份。");
                    return EXIT_ACCOUNT;
                } catch (Exception e) {
                    err.println("启动失败：正版登录续期失败：" + safeMessage(e)
                            + "。该脚本导出为正版模式，不会自动改用离线身份。");
                    return EXIT_ACCOUNT;
                }
                if (fresh == null || !fresh.isMicrosoft()
                        || fresh.accessToken() == null || fresh.accessToken().isBlank()) {
                    err.println("启动失败：该脚本导出为正版模式，但本机没有可用的已保存正版账号。"
                            + "请打开启动器登录正版后再运行；正版脚本不会自动改用离线身份。");
                    return EXIT_ACCOUNT;
                }
                account = fresh;
            }
            String token = account.isMicrosoft() ? account.accessToken() : null;
            LaunchBuilder.LaunchOptions options;
            try {
                options = ScriptLaunchSupport.launchOptions(gameDir, versionId);
            } catch (RuntimeException e) {
                err.println("启动失败：读取启动设置失败：" + safeMessage(e, token));
                return EXIT_LAUNCH_FAILED;
            }
            out.println("正在启动版本 " + versionId + "（" + request.mode().displayName() + "）…");
            Process process;
            try {
                // 与界面启动的已安装版本路径一致：本地校验（缺文件时自动补全校验）后按真实参数启动
                process = service.launchInstalled(versionId, account, options);
            } catch (Throwable t) {
                err.println("启动失败：" + safeMessage(t, token));
                return EXIT_LAUNCH_FAILED;
            }
            return awaitExit(process, err);
        } finally {
            service.close();
        }
    }

    /** 等游戏退出并带回它的退出码；被中断时结束游戏并返回非零。 */
    static int awaitExit(Process process, PrintStream err) {
        try {
            return process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroy();
            err.println("启动失败：等待游戏退出时被中断");
            return EXIT_LAUNCH_FAILED;
        }
    }

    /** 把正版续期异常转成可读原因（微软错误信息本身已由 MicrosoftAuth 做过脱敏）。 */
    private static String premiumReason(MicrosoftAuth.AuthException e) {
        String code = e.errorCode();
        String suffix = (code == null || code.isBlank()) ? "" : "（" + code + "）";
        return switch (e.kind()) {
            case REAUTH_REQUIRED -> "正版登录已过期或被撤销" + suffix + "，请重新打开启动器登录正版后再试";
            case CLIENT_CONFIG -> "正版登录续期需要有效的 client_id：" + safeMessage(e);
            case TRANSIENT -> "暂时无法续期正版登录：" + safeMessage(e) + "，请稍后重试";
            default -> "正版登录续期失败：" + safeMessage(e);
        };
    }

    private static String safeMessage(Throwable t, String... secrets) {
        if (t == null) {
            return "未知错误";
        }
        String message = t.getMessage();
        if (message == null || message.isBlank()) {
            message = t.getClass().getSimpleName();
        }
        return ScriptLaunchSupport.redact(message, secrets);
    }
}
