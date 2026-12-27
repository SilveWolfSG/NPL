plugins {
    application
    id("org.openjfx.javafxplugin") version "0.1.0"
}

application {
    mainClass.set("com.yjx.launcher.ui.LauncherApp")
}

javafx {
    version = "21"
    modules = listOf("javafx.controls", "javafx.fxml")
}

dependencies {
    implementation(project(":core"))

    // 单元测试：JUnit 5（Jupiter）
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.10.2")
}

// ===== client_id 构建注入守卫 =====
// build-exe.ps1 只在确实提供 client_id 时把注入文件写进 src/main/resources/com/yjx/launcher/ui/，
// 并显式传入 -PnplAllowClientIdInjection=true。普通（公开）构建即使源码树里被强杀残留了该文件，
// 也会把它排除并在打包前清掉 build/resources 里的旧副本，不会带进 jar。
val allowClientIdInjection = providers.gradleProperty("nplAllowClientIdInjection").orNull
    ?.trim()?.equals("true", ignoreCase = true) ?: false

tasks.named<org.gradle.language.jvm.tasks.ProcessResources>("processResources") {
    if (!allowClientIdInjection) {
        exclude("client-id.properties", "**/client-id.properties")
        doFirst {
            delete(layout.buildDirectory.file("resources/main/com/yjx/launcher/ui/client-id.properties"))
        }
        // 每次都重新过滤一遍资源，保证上一次私人构建留在 build/resources 的副本被清掉
        outputs.upToDateWhen { false }
    } else {
        // 带 client_id 的资源不进本机 Gradle 构建缓存，避免私人配置在缓存里多留一份
        outputs.doNotCacheIf("client_id 由本次构建注入") { true }
    }
}

tasks.named<org.gradle.api.tasks.bundling.Jar>("jar") {
    if (allowClientIdInjection) {
        // 同上：含注入 ID 的 jar 不进本机构建缓存
        outputs.doNotCacheIf("jar 内含构建注入的 client_id") { true }
    }
}
