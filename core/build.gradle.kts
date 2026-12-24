dependencies {
    implementation("com.google.code.gson:gson:2.11.0")
    // 窗口检测（EnumWindows 找游戏主窗口）：只在 Windows 上用于「等游戏窗口出现再隐藏启动器」
    implementation("net.java.dev.jna:jna:5.14.0")
    implementation("net.java.dev.jna:jna-platform:5.14.0")

    // 单元测试：JUnit 5（Jupiter）
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.10.2")
}
