dependencies {
    implementation("com.google.code.gson:gson:2.11.0")
    // 窗口检测（EnumWindows 找游戏主窗口）：只在 Windows 上用于「等游戏窗口出现再隐藏启动器」
    implementation("net.java.dev.jna:jna:5.14.0")
    implementation("net.java.dev.jna:jna-platform:5.14.0")
}
