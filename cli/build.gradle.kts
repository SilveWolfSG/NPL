plugins {
    application
}

application {
    mainClass.set("com.yjx.launcher.cli.Main")
}

dependencies {
    implementation(project(":core"))

    // 单元测试：JUnit 5（Jupiter）
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.10.2")
}
