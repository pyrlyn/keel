import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// Skiko loads its native renderer with System.load; JDK 24+ warns about that and will block it.
val nativeAccess = "--enable-native-access=ALL-UNNAMED"

plugins {
    id("keel.compose")
}

dependencies {
    implementation(project(":ui"))
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.filekit.dialogs)
}

compose.desktop {
    application {
        mainClass = "keel.app.MainKt"
        // Run and package on the toolchain's JDK, not whichever JDK runs Gradle: the classes need 25.
        javaHome =
            javaToolchains
                .launcherFor { languageVersion = JavaLanguageVersion.of(25) }
                .get()
                .metadata.installationPath.asFile.absolutePath
        jvmArgs += nativeAccess
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "Keel"
            packageVersion = project.version.toString()
            // Screen readers on Windows reach a Java application through the Java Access Bridge.
            modules("jdk.accessibility")
        }
    }
}
