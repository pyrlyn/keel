---
title: Keel modules
tags:
  - keel
  - module
---

# Keel modules

The build has four Gradle modules, declared in [settings.gradle.kts](../settings.gradle.kts), plus
`buildSrc` for the convention plugins. Each module depends only on the one below it; see
[[Architecture]] for how they work together.

## git

Package `keel.git`, in [git/](../git). Runs the system `git` and parses its output. It has no UI
and no application state, and it is the only module that starts `git`.

Entry points:

- `Git` ([Git.kt](../git/src/main/kotlin/keel/git/Git.kt)): `run` and `exec` start one `git`
  process; `RunOptions` carries stdin, extra environment, accepted exit codes and a progress
  callback.
- `Repository` ([Repository.kt](../git/src/main/kotlin/keel/git/Repository.kt)): one working tree.
  `Repository.open`, `Repository.init` and `Repository.clone` create one; `GitVersion` checks the
  installed Git.
- `GitErrorKind`, `GitFailure`, `GitException` and `Redactor`
  ([Errors.kt](../git/src/main/kotlin/keel/git/Errors.kt)): failure classification and redaction.

Each Git area adds its commands as extension functions on `Repository`, in its own file:

| File | Area |
| --- | --- |
| [Status.kt](../git/src/main/kotlin/keel/git/Status.kt) | Status (`RepoStatus`, `FileChange`, `BranchState`) |
| [Changes.kt](../git/src/main/kotlin/keel/git/Changes.kt) | Staging, unstaging and discarding files |
| [Diff.kt](../git/src/main/kotlin/keel/git/Diff.kt) | Diffs and the patch parser (`FileDiff`, `Hunk`, `DiffLine`) |
| [Patch.kt](../git/src/main/kotlin/keel/git/Patch.kt) | Patches for hunk and line staging (`PatchBuilder`), rows for the split view |
| [IntraLine.kt](../git/src/main/kotlin/keel/git/IntraLine.kt) | Word-level highlights within a changed line |
| [Commit.kt](../git/src/main/kotlin/keel/git/Commit.kt) | Committing (`CommitRequest`, `CoAuthor`, `Identity`) |
| [Log.kt](../git/src/main/kotlin/keel/git/Log.kt) | History in pages (`LogQuery`, `Commit`, `CommitDetail`) |
| [Graph.kt](../git/src/main/kotlin/keel/git/Graph.kt) | Lane layout of the commit graph (`GraphLayout`) |
| [HistoryActions.kt](../git/src/main/kotlin/keel/git/HistoryActions.kt) | Checkout, cherry-pick, revert, reset |
| [Branches.kt](../git/src/main/kotlin/keel/git/Branches.kt) | Branches and name validation |
| [Operations.kt](../git/src/main/kotlin/keel/git/Operations.kt) | Merge and rebase, their previews, the operation in progress |
| [Conflicts.kt](../git/src/main/kotlin/keel/git/Conflicts.kt) | Conflicted files, sides, conflict-block parsing (`ConflictText`) |
| [Blame.kt](../git/src/main/kotlin/keel/git/Blame.kt) | Blame |
| [Stash.kt](../git/src/main/kotlin/keel/git/Stash.kt) | Stashes |
| [Remotes.kt](../git/src/main/kotlin/keel/git/Remotes.kt) | Remotes, fetch, pull, push, web address of a remote (`HostUrl`) |
| [Tags.kt](../git/src/main/kotlin/keel/git/Tags.kt) | Tags |
| [Config.kt](../git/src/main/kotlin/keel/git/Config.kt) | `git config` at global or repository scope |

Test fixture: `TempRepo`
([TempRepo.kt](../git/src/testFixtures/kotlin/keel/git/testing/TempRepo.kt)), a throwaway
repository in a temporary directory with a Git configuration that replaces the user's own. The
other modules use it through `testFixtures(project(":git"))`.

Depends on: kotlinx-coroutines-core, java-diff-utils (word-level highlights).

## core

Package `keel.core`, in [core/](../core). Application state and one model per screen. No Compose.

Entry points:

- `AppContext` and `AppModel` ([AppModel.kt](../core/src/main/kotlin/keel/core/AppModel.kt)): the
  shared services, the open workspaces, opening, cloning and creating repositories.
- `Workspace`, `Destination`, `Section` and `Task`
  ([Workspace.kt](../core/src/main/kotlin/keel/core/Workspace.kt)): one open repository and the
  `perform`/`attempt` gate every change goes through.
- `WorkspaceModels`
  ([WorkspaceModels.kt](../core/src/main/kotlin/keel/core/WorkspaceModels.kt)): every model of one
  workspace window and their commands.

Screen models:

| Model | File | Screen |
| --- | --- | --- |
| `PickerModel` | [PickerModel.kt](../core/src/main/kotlin/keel/core/PickerModel.kt) | Welcome and repository picker |
| `ChangesModel` | [ChangesModel.kt](../core/src/main/kotlin/keel/core/ChangesModel.kt) | Changes; owns a `DiffModel` and the `CommitModel` |
| `CommitModel` | [CommitModel.kt](../core/src/main/kotlin/keel/core/CommitModel.kt) | Commit composer |
| `DiffModel` | [DiffModel.kt](../core/src/main/kotlin/keel/core/DiffModel.kt) | Diff pane; also used by history, blame and stash |
| `HistoryModel` | [HistoryModel.kt](../core/src/main/kotlin/keel/core/HistoryModel.kt) | History and graph, commit actions |
| `BranchesModel` | [BranchesModel.kt](../core/src/main/kotlin/keel/core/BranchesModel.kt) | Branches |
| `OperationModel` | [OperationModel.kt](../core/src/main/kotlin/keel/core/OperationModel.kt) | Merge and rebase setup, conflict resolver |
| `BlameModel` | [BlameModel.kt](../core/src/main/kotlin/keel/core/BlameModel.kt) | Blame |
| `StashModel` | [StashModel.kt](../core/src/main/kotlin/keel/core/StashModel.kt) | Stash |
| `SyncModel` | [SyncModel.kt](../core/src/main/kotlin/keel/core/SyncModel.kt) | Remotes and sync |
| `TagsModel` | [TagsModel.kt](../core/src/main/kotlin/keel/core/TagsModel.kt) | Tags |
| `SettingsModel` | [SettingsModel.kt](../core/src/main/kotlin/keel/core/SettingsModel.kt) | Settings |
| `PaletteModel` | [Commands.kt](../core/src/main/kotlin/keel/core/Commands.kt) | Command palette and branch switcher |

Shared pieces:

- [Keymap.kt](../core/src/main/kotlin/keel/core/Keymap.kt): `Shortcut`, `KeyContext`, `KeyAction`,
  `Keymap`.
- [Commands.kt](../core/src/main/kotlin/keel/core/Commands.kt): `Command`, `Availability`, the
  `Fuzzy` matcher.
- [Notifications.kt](../core/src/main/kotlin/keel/core/Notifications.kt): `Notifier`, `Notice`,
  `Severity`.
- [Errors.kt](../core/src/main/kotlin/keel/core/Errors.kt): `UserError`, `Loadable`, `ErrorAdvice`
  (a title and advice per `GitErrorKind`).
- [Stores.kt](../core/src/main/kotlin/keel/core/Stores.kt): `Store`, `Settings`, `Session`,
  `RecentsStore`, `DraftStore`.
- [AppPaths.kt](../core/src/main/kotlin/keel/core/AppPaths.kt): `Platform` and the locations of
  Keel's files.
- [ChromeText.kt](../core/src/main/kotlin/keel/core/ChromeText.kt) and
  [TimeText.kt](../core/src/main/kotlin/keel/core/TimeText.kt): text for the window chrome and for
  dates.

Test fixtures ([TestApp.kt](../core/src/testFixtures/kotlin/keel/core/testing/TestApp.kt)):
`testContext`, `testWorkspace`, `testApp` and `workspaceTest { workspace, repo -> }`, which runs a
model test against a workspace over a fresh `TempRepo`.

Depends on: `git` (exported as `api`), kotlinx-coroutines-core, kotlinx-serialization-json. The
jar manifest carries the version, which Settings reads
([core/build.gradle.kts](../core/build.gradle.kts)).

## ui

Package `keel.ui`, in [ui/](../ui). The Compose screens, the theme and the shared components. No
Git here: screens talk to the models in `core`.

Entry points:

- `WorkspaceContent` and `PickerContent`
  ([Windows.kt](../ui/src/main/kotlin/keel/ui/Windows.kt)): everything inside a workspace window
  and inside the picker window.
- `WorkspaceShell` ([Shell.kt](../ui/src/main/kotlin/keel/ui/Shell.kt)): the chrome around every
  screen.
- `KeelTheme`, `KeelColors` and `Dimens` ([Theme.kt](../ui/src/main/kotlin/keel/ui/Theme.kt)).
- `KeyDispatcher`, `KeyHandler` and `LocalKeys` ([Keys.kt](../ui/src/main/kotlin/keel/ui/Keys.kt)).
- `DesktopActions`, `NoDesktop` and `LocalDesktop`
  ([Desktop.kt](../ui/src/main/kotlin/keel/ui/Desktop.kt)).

Screens follow one pattern: `XScreen(model)` draws the screen and `XDialogs(model)` draws its
dialogs.

| File | Composables |
| --- | --- |
| [PickerScreen.kt](../ui/src/main/kotlin/keel/ui/PickerScreen.kt) | `PickerScreen`, `PickerDialogs` |
| [ChangesScreen.kt](../ui/src/main/kotlin/keel/ui/ChangesScreen.kt) | `ChangesScreen`, `ChangesDialogs` |
| [CommitComposer.kt](../ui/src/main/kotlin/keel/ui/CommitComposer.kt) | `CommitComposer`, `CommitDialogs` |
| [DiffPane.kt](../ui/src/main/kotlin/keel/ui/DiffPane.kt) | `DiffPane` |
| [HistoryScreen.kt](../ui/src/main/kotlin/keel/ui/HistoryScreen.kt) | `HistoryScreen`, `HistoryDialogs` |
| [BranchesScreen.kt](../ui/src/main/kotlin/keel/ui/BranchesScreen.kt) | `BranchesScreen`, `BranchesDialogs` |
| [OperationScreen.kt](../ui/src/main/kotlin/keel/ui/OperationScreen.kt) | `OperationScreen`, `OperationDialogs` |
| [BlameScreen.kt](../ui/src/main/kotlin/keel/ui/BlameScreen.kt) | `BlameScreen`, `BlameDialogs` |
| [StashScreen.kt](../ui/src/main/kotlin/keel/ui/StashScreen.kt) | `StashScreen`, `StashDialogs` |
| [RemotesScreen.kt](../ui/src/main/kotlin/keel/ui/RemotesScreen.kt) | `RemotesScreen`, `SyncDialogs` |
| [TagsScreen.kt](../ui/src/main/kotlin/keel/ui/TagsScreen.kt) | `TagsScreen`, `TagsDialogs` |
| [SettingsScreen.kt](../ui/src/main/kotlin/keel/ui/SettingsScreen.kt) | `SettingsScreen` |
| [Palette.kt](../ui/src/main/kotlin/keel/ui/Palette.kt) | `PaletteDialog` |
| [Notices.kt](../ui/src/main/kotlin/keel/ui/Notices.kt) | `ToastHost`, `NoticeCard`, `ActivityDrawer` |

Shared components are in [Kit.kt](../ui/src/main/kotlin/keel/ui/Kit.kt) (buttons, chips, badges,
list rows, empty, loading and error states, banners, panes) and
[Fields.kt](../ui/src/main/kotlin/keel/ui/Fields.kt) (text and search fields, dialogs).
[Reload.kt](../ui/src/main/kotlin/keel/ui/Reload.kt) holds `ReloadOnChange`.

Tests render the screens off-screen; `workspaceUiTest { workspace, repo -> }` in
[UiSupport.kt](../ui/src/test/kotlin/keel/ui/UiSupport.kt) runs a screen test against a workspace
over a fresh repository.

Depends on: `core` (exported as `api`), Compose desktop for the current operating system,
Material 3, and the Compose UI test library for tests.

## app

Package `keel.app`, in [app/](../app). The entry point and the desktop integrations.

- `main` ([Main.kt](../app/src/main/kotlin/keel/app/Main.kt)): builds the shared objects, starts
  the Git check, and draws the picker window and one window per workspace. The main class is
  `keel.app.MainKt`.
- `SystemDesktop` ([SystemDesktop.kt](../app/src/main/kotlin/keel/app/SystemDesktop.kt)): the real
  `DesktopActions`. A failure is reported as a warning notice and never thrown. Revealing a file
  selects it in the file manager on macOS only; elsewhere the containing folder opens. Only `http`
  and `https` addresses are opened in the browser.

The packaging configuration (installer formats, the `jdk.accessibility` module, the JDK the
application runs on) is in [app/build.gradle.kts](../app/build.gradle.kts); see
[[Build#Packaging]].

Depends on: `ui`, kotlinx-coroutines-swing (the UI dispatcher), FileKit dialogs (the native folder
picker).

## buildSrc

Not an application module. [buildSrc/](../buildSrc) holds two convention plugins so that module
build files name only what is specific to them:

- `keel.jvm`
  ([keel.jvm.gradle.kts](../buildSrc/src/main/kotlin/keel.jvm.gradle.kts)): Kotlin JVM, toolchain
  25, all warnings as errors, coroutines, the test dependencies, and the module directory as the
  working directory of tests.
- `keel.compose`
  ([keel.compose.gradle.kts](../buildSrc/src/main/kotlin/keel.compose.gradle.kts)): `keel.jvm` plus
  the Compose compiler and Gradle plugins, and `--enable-native-access=ALL-UNNAMED` for tests.
