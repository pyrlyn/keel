// Every screen, the theme and the shared components. No Git here: screens talk to the models in :core.
plugins {
    id("keel.compose")
}

dependencies {
    api(project(":core"))
    api(compose.desktop.currentOs)
    api(compose.material3)
    @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
    testImplementation(compose.uiTest)
    testImplementation(testFixtures(project(":core")))
}
