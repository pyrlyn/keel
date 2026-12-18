---
title: Keel architecture
tags:
  - keel
  - architecture
---

# Keel architecture

Keel is one JVM process: a Compose Multiplatform desktop application that starts a `git` process
for every Git operation. The code is four Gradle modules stacked in one direction. This note
describes how they fit together; [[Modules]] lists what is in each one, and [[RESEARCH]] gives the
reasons and sources for the choices.

## Components

```mermaid
flowchart TD
    app["app (keel.app)<br/>main, windows, desktop integration"]
    ui["ui (keel.ui)<br/>Compose screens, theme, key routing"]
    core["core (keel.core)<br/>screen models, workspace, stores, notifier, keymap"]
    git["git (keel.git)<br/>runs git, parses output, classifies errors"]
    bin(["system git binary"])
    files[("settings.json, recents.json,<br/>drafts.json, session.json")]

    app --> ui
    ui --> core
    core --> git
    git -->|"one process per operation"| bin
    core --> files
```

| Module | Knows about | Does not know about |
| --- | --- | --- |
| `git` | The `git` command line and its output formats | Application state, Compose |
| `core` | `git`, coroutines, JSON files | Compose, windows, the operating system's dialogs |
| `ui` | `core`, Compose, Material 3 | How `git` is run, native dialogs (it sees them through an interface) |
| `app` | `ui`, AWT `Desktop`, FileKit | Nothing below is aware of it |

The dependencies are declared in the module build files: `core` has `api(project(":git"))`, `ui`
has `api(project(":core"))`, `app` has `implementation(project(":ui"))`.

## From a click to a `git` process

A screen is a model in `core` plus a composable in `ui`. The path of one user action:

```mermaid
sequenceDiagram
    participant S as Screen (ui)
    participant M as Screen model (core)
    participant W as Workspace (core)
    participant R as Repository + Git (git)
    participant N as Notifier (core)

    S->>M: action, for example stage a file
    M->>W: perform(title) { ... }
    W->>W: take the per-repository mutex, set busy
    W->>R: Repository extension function
    R->>R: start git, collect stdout and stderr
    R-->>W: result, or GitException with a classified failure
    W->>N: success toast, or error with advice and actions
    W->>W: refresh(): status, operation in progress, generation + 1
    W-->>S: StateFlows change, the screen redraws and reloads
```

1. The composable calls an action on its model. Models expose their state as `StateFlow`s and
   their actions return a `Job`.
2. The model changes the repository only through `Workspace.perform` or `Workspace.attempt`
   ([Workspace.kt](../core/src/main/kotlin/keel/core/Workspace.kt)). `attempt` holds a `Mutex`, so
   operations on one repository run one at a time. It sets `busy` to the operation's title, which
   the chrome shows and buttons use to disable themselves.
3. The block calls extension functions on `Repository` (`status()`, `operationState()` and the rest,
   one file per Git area in [git/src/main/kotlin/keel/git](../git/src/main/kotlin/keel/git)). These
   go through `Git.exec` or `Git.run` ([Git.kt](../git/src/main/kotlin/keel/git/Git.kt)).
4. On success `attempt` posts the success notice, if the task has one. On a `GitException` or
   `IOException` it posts an error notice with a title, advice, the technical detail and actions:
   Retry (unless the task says a second run is not safe), "Open resolver" for a conflict,
   "Open Settings" for a missing Git or a signing failure. On cancellation a task with a progress
   notice ends with a "cancelled" warning.
5. In every case `attempt` then calls `refresh()`, which reads the status and the operation in
   progress again and increments `generation`. Screens reload their own data when `generation`
   changes ([Reload.kt](../ui/src/main/kotlin/keel/ui/Reload.kt)).

Data that a screen loads is a `Loadable`: `Loading`, `Ready` or `Failed`
([Errors.kt](../core/src/main/kotlin/keel/core/Errors.kt)), which is how every screen gets its
loading and error states.

## How `git` is run

`Git` ([Git.kt](../git/src/main/kotlin/keel/git/Git.kt)) is the only place that starts the binary.

- The command is an argument list given to `ProcessBuilder`; there is no shell. User-supplied refs
  and paths follow `--end-of-options` or `--`.
- Every invocation gets `-c core.quotepath=false -c color.ui=false` so that paths arrive unquoted
  and uncoloured, and the environment `GIT_TERMINAL_PROMPT=0`, `LC_ALL=C`, `LANGUAGE=C` and
  `GIT_PAGER=cat`. Read-only queries also set `GIT_OPTIONAL_LOCKS=0`, so a background status read
  does not take the index lock.
- Calls run on `Dispatchers.IO`. Cancelling the coroutine destroys the process and its descendants.
- `run` returns the exit code, stdout and stderr; `exec` throws a `GitException` when the exit code
  is not accepted. Only a binary that cannot be started throws from `run`.
- A failure is classified into a `GitErrorKind` by matching Git's English messages, and its command
  line and output pass through `Redactor` ([Errors.kt](../git/src/main/kotlin/keel/git/Errors.kt)),
  which masks credentials in URLs, known token formats, `Bearer` and `Basic` values,
  `password=`-style pairs and private-key blocks. `Notifier` redacts every notice again.

The binary is `git` on `PATH` unless Settings names another path (`AppContext.git()` in
[AppModel.kt](../core/src/main/kotlin/keel/core/AppModel.kt)). Git older than 2.38 is refused,
because the merge preview uses `git merge-tree --write-tree`
([Repository.kt](../git/src/main/kotlin/keel/git/Repository.kt)).

## Application, workspaces and windows

- `AppContext` holds what the whole application shares: the paths of Keel's files, the coroutine
  scope, the `Notifier`, and the four stores (settings, session, recents, drafts).
- `AppModel` holds the list of open workspaces, whether the picker is visible, and the result of
  the Git version check. Opening a repository that is already open emits a focus request for its
  window instead of opening it twice, unless a new window is asked for.
- A `Workspace` is one open repository: its status, the merge, rebase, cherry-pick or revert in
  progress, the current `Destination`, and the `perform`/`attempt` gate described above.
- `WorkspaceModels` builds the model of every screen for one workspace window, collects their
  commands for the palette, and owns the window's overlay (palette or branch switcher) and the
  activity list.

[Main.kt](../app/src/main/kotlin/keel/app/Main.kt) creates these once and draws one `Window` per
workspace plus the picker window. With no workspace open the picker is always shown; closing it
then exits the application. A workspace window refreshes its workspace whenever it gets the focus,
because there is no file watcher.

Navigation inside a window is `Workspace.navigate(Destination)`. `WorkspaceContent`
([Windows.kt](../ui/src/main/kotlin/keel/ui/Windows.kt)) draws the screen the destination names
inside the shared chrome. Every dialog of the window is mounted once at window level, not inside
its screen, so a dialog can be opened from another screen or from the palette.

## Keyboard and commands

Every shortcut is a `KeyAction` with a `KeyContext` and a `Shortcut` in one table
([Keymap.kt](../core/src/main/kotlin/keel/core/Keymap.kt)); the full list is in
[[Usage#Keyboard shortcuts]].

Each window has a `KeyDispatcher` ([Keys.kt](../ui/src/main/kotlin/keel/ui/Keys.kt)) fed from the
window's `onPreviewKeyEvent`. Screens register a handler for their context with `KeyHandler`; the
most recently registered handler is asked first, and a handler returns `false` to let the key go
on. Bare keys are held back while a text field has the focus, and every shortcut is held back
while a dialog is open.

A `Command` ([Commands.kt](../core/src/main/kotlin/keel/core/Commands.kt)) is a value with an id,
a title, an optional `KeyAction`, an availability with a reason, and the function to run. Screens
contribute theirs through functions such as `changesCommands(model)`. The palette, the global
shortcuts and the tests all read the same list; a global shortcut whose command cannot run now
posts a notice saying why.

## Stored data

Git settings are not copied: Settings reads and writes them with `git config`. Keel's own files
are four JSON files, each a `Store` ([Stores.kt](../core/src/main/kotlin/keel/core/Stores.kt)) that
keeps the value in memory and writes it back on every change, to a temporary file that is then
moved over the target. A file that cannot be read or parsed is reported as a warning and the
defaults are used. The locations per operating system and the `KEEL_HOME` override are resolved in
[AppPaths.kt](../core/src/main/kotlin/keel/core/AppPaths.kt) and listed in
[[GUIDE#Settings and stored data]].

## Desktop integration

Screens reach the operating system only through the `DesktopActions` interface
([Desktop.kt](../ui/src/main/kotlin/keel/ui/Desktop.kt)): pick a folder, reveal a path, open a
file, open a URL. `app` supplies `SystemDesktop`
([SystemDesktop.kt](../app/src/main/kotlin/keel/app/SystemDesktop.kt)), which uses FileKit for the
folder dialog and `java.awt.Desktop` for the rest. Outside the running application the default is
`NoDesktop`, which does nothing, so no test opens a native dialog or a browser.

## Design decisions

| Decision | Reason | Where it is argued |
| --- | --- | --- |
| The system `git`, not a library | Behaves exactly like the user's Git, including hooks, credential helpers and signing | [[RESEARCH#4.2 Git backend]] |
| Models without Compose, screens without Git | Models are testable without a window, screens without a display | [[RESEARCH#4.1 Language and UI toolkit]] |
| No file watcher | The available watchers poll, are unmaintained or are not recursive | [[RESEARCH#4.3 Status and staging]] |
| Hunk and line staging through `git apply --cached` | The route `git add -p` itself takes | [[RESEARCH#4.3 Status and staging]] |
| The graph is laid out in Keel | Parsing `git log --graph` ties the drawing to terminal art | [[RESEARCH#4.6 History and graph]] |
| No Keel-owned credential prompt | Keel never handles a secret | [[RESEARCH#4.11 Remotes and sync]] |
| No menu bar; one key table and the palette | A menu bar cannot express single-letter, context-dependent bindings | [[RESEARCH#4.16 Keyboard]] |
