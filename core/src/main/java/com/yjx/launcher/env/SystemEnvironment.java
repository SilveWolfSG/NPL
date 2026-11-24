package com.yjx.launcher.env;

/**
 * 当前运行平台信息，用于判定 version JSON 里的 rules。
 * os.name 取值与 Mojang 约定一致：windows / osx / linux。
 */
public final class SystemEnvironment {

    private final String osName;
    private final String osArch;
    private final String osVersion;
    private final String javaArch;

    public SystemEnvironment(String osName, String osArch, String osVersion, String javaArch) {
        this.osName = osName;
        this.osArch = osArch;
        this.osVersion = osVersion;
        this.javaArch = javaArch;
    }

    /** 探测本机环境。 */
    public static SystemEnvironment detect() {
        return new SystemEnvironment(detectOsName(), detectOsArch(), detectOsVersion(), System.getProperty("os.arch", "x86_64"));
    }

    private static String detectOsName() {
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("win")) {
            return "windows";
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return "osx";
        }
        return "linux";
    }

    private static String detectOsArch() {
        String arch = System.getProperty("os.arch", "").toLowerCase();
        if (arch.equals("x86") || arch.equals("i386") || arch.equals("i686")) {
            return "x86";
        }
        if (arch.equals("aarch64") || arch.equals("arm64")) {
            return "arm64";
        }
        return "x86_64";
    }

    private static String detectOsVersion() {
        String v = System.getProperty("os.version", "0");
        // PowerShell 及 Java 在 Windows 11 上可能报告 10.0；取标准化形式
        return v.trim();
    }

    public String osName() {
        return osName;
    }

    public String osArch() {
        return osArch;
    }

    public String osVersion() {
        return osVersion;
    }

    public String javaArch() {
        return javaArch;
    }

    @Override
    public String toString() {
        return osName + "/" + osArch + " v" + osVersion + " (java " + javaArch + ")";
    }
}
