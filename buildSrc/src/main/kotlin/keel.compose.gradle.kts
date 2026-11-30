plugins {
    id("keel.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

tasks.withType<Test>().configureEach {
    // Skiko loads its native renderer with System.load; JDK 24+ warns about that and will block it.
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}
