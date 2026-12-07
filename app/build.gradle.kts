// app — Compose Desktop UI, theming, mascot. Depends on engine (and its deps), never the reverse.
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.desktop)
}

dependencies {
    implementation(project(":engine"))
    implementation(project(":rules"))
    implementation(project(":platform"))
    implementation(libs.coroutines.core)
    implementation(libs.serialization.json)

    implementation(compose.runtime)
    implementation(compose.foundation)
    implementation(compose.material3)
    implementation(compose.ui)
    implementation(compose.desktop.currentOs)

    testImplementation(libs.kotlin.test)
    @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
    testImplementation(compose.uiTest)
}

compose.desktop {
    application {
        mainClass = "trashpanda.app.MainKt"

        nativeDistributions {
            // jpackage can only build formats for the host OS. Keep both definitions
            // so the same checkout packages natively wherever it is built.
            val onLinux = System.getProperty("os.name").lowercase().contains("linux")
            if (onLinux) {
                targetFormats(TargetFormat.Deb, TargetFormat.Rpm, TargetFormat.AppImage)
            } else {
                targetFormats(TargetFormat.Msi, TargetFormat.Exe)
            }
            packageName = "Trashpanda"
            packageVersion = "0.3.0"
            vendor = "Trashpanda"
            description = "Eats your digital garbage. Leaves your files alone."

            linux {
                iconFile = project.file("src/main/resources/icon.png")
                menuGroup = "Utility"
                shortcut = true
                appCategory = "Utility"
                appRelease = "1"
                packageName = "trashpanda"
            }

            if (!onLinux) {
                windows {
                    menu = true
                    menuGroup = "Trashpanda"
                    shortcut = true
                    dirChooser = true
                    iconFile = project.file("icon.ico")
                    upgradeUuid = "8e3b7c52-6a1d-4f0e-9c4a-2f5b8d9e7713"
                }
            }
        }
    }
}

kotlin {
    jvmToolchain(21)
}
