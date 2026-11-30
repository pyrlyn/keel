// Application state and one model per screen. No UI toolkit here, so all of it is testable headless.
plugins {
    id("keel.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
    // The UI tests need the same "workspace over a temporary repository" helper as the tests here.
    `java-test-fixtures`
}

dependencies {
    api(project(":git"))
    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    testFixturesApi(testFixtures(project(":git")))
    testFixturesApi(libs.kotlinx.coroutines.test)
}

// Settings shows the version, and reads it from this jar rather than repeating the number in code.
tasks.jar {
    manifest { attributes("Implementation-Version" to project.version) }
}
