plugins {
    id("keel.jvm")
    // Other modules test against real repositories too, and share the temp-repository fixture from here.
    `java-test-fixtures`
}

dependencies {
    implementation(libs.java.diff.utils)
    testFixturesImplementation(libs.kotlinx.coroutines.core)
}
