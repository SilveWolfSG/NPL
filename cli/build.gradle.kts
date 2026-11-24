plugins {
    application
}

application {
    mainClass.set("com.yjx.launcher.cli.Main")
}

dependencies {
    implementation(project(":core"))
}
