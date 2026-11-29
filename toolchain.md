# Toolchain

## Programs

| Program | How to install | Why here | Source |
| --- | --- | --- | --- |
| JDK 25 (Temurin) | mise (`mise install`) | Compiles and runs the application and its tests | https://github.com/adoptium/temurin-build |
| Gradle 9.8.2 | Gradle wrapper (`./gradlew`) | Build | https://github.com/gradle/gradle |
| Git 2.38 or newer | System package | The Git backend at run time and in tests | https://github.com/git/git |
| jpackage | Part of the JDK | Installers (`packageDistributionForCurrentOS`) | https://github.com/openjdk/jdk |

## Gradle plugins

| Package | Where | Source | Why here |
| --- | --- | --- | --- |
| org.jetbrains.kotlin.jvm 2.4.21 | local | https://github.com/JetBrains/kotlin | Kotlin compiler |
| org.jetbrains.kotlin.plugin.compose 2.4.21 | local | https://github.com/JetBrains/kotlin | Compose compiler plugin |
| org.jetbrains.kotlin.plugin.serialization 2.4.21 | local | https://github.com/Kotlin/kotlinx.serialization | Serializers for the settings files |
| org.jetbrains.compose 1.12.2 | local | https://github.com/JetBrains/compose-multiplatform | Compose for Desktop, run and packaging tasks |
| shared.settings (ktlint, detekt) | local, included build `packages/shared-settings` | Workspace package | Formatting and static checks shared by every Kotlin project |

## Gradle libraries

| Package | Where | Source | Why here |
| --- | --- | --- | --- |
| org.jetbrains.compose desktop, material3 1.12.2 | local | https://github.com/JetBrains/compose-multiplatform | UI toolkit and widgets |
| org.jetbrains.compose ui-test 1.12.2 | local (tests) | https://github.com/JetBrains/compose-multiplatform | Screen tests without a display |
| kotlinx-coroutines-core 1.11.0 | local | https://github.com/Kotlin/kotlinx.coroutines | Git runs off the UI thread; state flows |
| kotlinx-coroutines-swing 1.11.0 | local | https://github.com/Kotlin/kotlinx.coroutines | The UI dispatcher on the desktop |
| kotlinx-coroutines-test 1.11.0 | local (tests) | https://github.com/Kotlin/kotlinx.coroutines | Virtual time in model tests |
| kotlinx-serialization-json 1.12.0 | local | https://github.com/Kotlin/kotlinx.serialization | Keel's settings and state files |
| java-diff-utils 4.18 | local | https://github.com/java-diff-utils/java-diff-utils | Word-level diff highlights |
| filekit-dialogs 0.17.1 | local | https://github.com/vinceglb/FileKit | Native folder picker |
| kotlin-test 2.4.21 | local (tests) | https://github.com/JetBrains/kotlin | Assertions |
