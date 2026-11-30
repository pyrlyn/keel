plugins {
    id("org.jetbrains.kotlin.jvm")
}

val catalog = versionCatalogs.named("libs")

kotlin {
    jvmToolchain(25)
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    implementation(catalog.findLibrary("kotlinx-coroutines-core").get())
    testImplementation(kotlin("test"))
    testImplementation(catalog.findLibrary("kotlinx-coroutines-test").get())
}

tasks.withType<Test>().configureEach {
    // Tests drive the real `git` binary in temp directories; the module directory is a stable base.
    workingDir = projectDir
}
