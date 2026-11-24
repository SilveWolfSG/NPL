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
}
