---
title: Building Keel
tags:
  - keel
  - guide
---

# Building Keel

How the build is put together and which commands it has. Running the application, the test
strategy and the stored files are described in [[GUIDE]]; this note covers the toolchain, the
Gradle layout and the checks.

## Toolchain

| What | Version | Where it is set |
| --- | --- | --- |
| JDK | 25 (Temurin) | [mise.toml](../mise.toml); `jvmToolchain(25)` in [keel.jvm.gradle.kts](../buildSrc/src/main/kotlin/keel.jvm.gradle.kts) |
| mise | 2026.11.14 or newer | `min_version` in [mise.toml](../mise.toml) |
| Gradle | 9.8.2, through the wrapper | [gradle-wrapper.properties](../gradle/wrapper/gradle-wrapper.properties) |
| Kotlin | 2.4.21 | [libs.versions.toml](../gradle/libs.versions.toml) |
| Compose Multiplatform | 1.12.2 | [libs.versions.toml](../gradle/libs.versions.toml) |
| Git | 2.38 or newer on `PATH` | Needed at run time and by the tests |

`mise install` installs the JDK. The complete list of programs, Gradle plugins and libraries, with
the reason each one is there, is in [toolchain.md](../toolchain.md); why each library was chosen
is in [[RESEARCH#5. Dependencies]].

## Shared build settings

> [!warning]
> The build does not work from a checkout of this repository alone.
> [settings.gradle.kts](../settings.gradle.kts) includes a build named `shared-settings`, which
> provides the `shared.settings` settings plugin and the ktlint and detekt configuration. It looks
> for a `packages/shared-settings` directory in every ancestor of the checkout and fails with
> "packages/shared-settings not found" when there is none.

Set the `SHARED_SETTINGS_DIR` environment variable to point at the directory when it is not above
the checkout. A relative value is resolved against the repository root.

The root [build.gradle.kts](../build.gradle.kts) applies `shared.settings.ktlint` and
`shared.settings.detekt` to every module that uses the Kotlin JVM plugin. Keel's own detekt
overrides are in [config/detekt/detekt.yml](../config/detekt/detekt.yml), merged after the shared
file.

## Gradle layout

- Modules: `:git`, `:core`, `:ui`, `:app` ([[Modules]]).
- [buildSrc/](../buildSrc) holds the convention plugins `keel.jvm` and `keel.compose`
  ([[Modules#buildSrc]]). `keel.jvm` turns all Kotlin warnings into errors.
- Versions of libraries and plugins are in the version catalog
  [gradle/libs.versions.toml](../gradle/libs.versions.toml).
- [gradle.properties](../gradle.properties) switches on the build cache, parallel execution and
  the configuration cache, and holds the application `version`, the one place it is written.
- [.editorconfig](../.editorconfig) sets a maximum line length of 120 for Kotlin and the
  `ktlint_official` code style.

## Commands

All of these are in [AGENTS.md](../AGENTS.md) or [[GUIDE]].

| Task | Command |
| --- | --- |
| Run the application | `./gradlew :app:run` |
| Everything that is checked: ktlint, detekt and the tests of every module | `./gradlew check` |
| Format | `./gradlew ktlintFormat` |
| One module's tests | `./gradlew :core:test` |
| One test class | `./gradlew :core:test --tests 'keel.core.WorkspaceTest'` |
| Installer for this operating system | `./gradlew :app:packageDistributionForCurrentOS` |

Run `ktlintFormat` and `check` as two separate invocations: in one invocation the check reads the
files before the formatter has rewritten them.

## Tests

- `git` and `core` tests run the real `git` in temporary repositories with an isolated Git
  configuration (`TempRepo`, `workspaceTest`). Remotes are bare repositories on disk; no test uses
  the network.
- `ui` tests render the screens off-screen with the Compose UI test framework (`workspaceUiTest`).
- Tests run with the module directory as the working directory, and Compose modules pass
  `--enable-native-access=ALL-UNNAMED` to the test JVM because Skiko loads a native library.

More detail is in [[GUIDE#Test]] and [[RESEARCH#4.19 Testing]].

## Static checks

- **ktlint** formats and checks style.
- **detekt** runs with the shared configuration plus
  [config/detekt/detekt.yml](../config/detekt/detekt.yml). The magic-number rule is active outside
  tests (property declarations are exempt), so a number in code needs a named constant.

## Packaging

[app/build.gradle.kts](../app/build.gradle.kts) configures Compose's packaging:

- Formats: `.dmg`, `.msi` and `.deb`. Each operating system builds its own; the output is in
  `app/build/compose/binaries/`.
- Package name `Keel`; the package version is the `version` in
  [gradle.properties](../gradle.properties).
- The runtime includes the `jdk.accessibility` module, which screen readers on Windows need.
- The application runs and is packaged with the JDK 25 toolchain, whichever JDK runs Gradle.

The installers are not signed or notarized, and there is no update channel.

## Continuous integration

The repository has no CI workflow; a workflow that runs `./gradlew check` is listed as an idea in
[ideas.md](../ideas.md). Dependency updates are proposed by Renovate
([renovate.json](../renovate.json)).
