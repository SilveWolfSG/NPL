plugins {
    java
}

allprojects {
    group = "com.yjx.launcher"
    version = "0.1.1"
}

subprojects {
    apply(plugin = "java")

    repositories {
        // 国内优先，阿里云公共仓库
        maven("https://maven.aliyun.com/repository/public")
        mavenCentral()
    }

    extensions.configure<JavaPluginExtension> {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(17))
        }
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
    }

    tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
        useJUnitPlatform()
    }
}
