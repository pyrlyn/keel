---
title: Keel guide
tags:
  - keel
  - guide
---

# Keel guide

How Keel is built, how to run and configure it, how to test it, and what it does not do. The screens themselves are specified in [[design/README|`design/`]]; the reasons for the choices below are in [[RESEARCH|RESEARCH.md]].

## Requirements

| What | Version | Notes |
| --- | --- | --- |
| JDK | 25 | `mise install` reads `mise.toml` (Temurin 25). |
| Git | 2.38 or newer | Keel runs the system `git`. An older or missing Git is reported on the welcome screen and in Settings. |
| `packages/shared-settings` | workspace copy | The build includes the shared ktlint and detekt settings. It is found by walking up from the checkout; set `SHARED_SETTINGS_DIR` when it lives elsewhere. |

macOS builds target Apple Silicon only. Linux and Windows builds target x86_64.

## Run

```bash
./gradlew :app:run
```

Build an installer for the current system (`.dmg`, `.msi` or `.deb`), written to `app/build/compose/binaries/`:

```bash
./gradlew :app:packageDistributionForCurrentOS
```

The installers are not signed or notarized. The version of the application and of the installers is the `version` property in `gradle.properties`.

## How it works

Four Gradle modules, each depending only on the ones above it:

| Module | Package | Role |
| --- | --- | --- |
| `git` | `keel.git` | Runs the `git` binary and parses its output: status, diff, log, graph layout, blame, branches, stash, remotes, tags, merge and rebase, conflicts, config. The only module that starts `git`. |
| `core` | `keel.core` | One model per screen, the open repositories, settings and other stored data, notifications, the keymap, the command list. No UI. |
| `ui` | `keel.ui` | Compose Multiplatform screens, the theme, the shared components, key routing. |
| `app` | `keel.app` | The entry point: windows, the native folder dialog, the file manager, the editor and the browser. |

**Git.** Every operation is a `git` process started without a shell, with the arguments as a list, a C locale and prompts disabled (`GIT_TERMINAL_PROMPT=0`). Output is parsed from the machine-readable formats (`status --porcelain=v2 -z`, `log` with a custom `--format`, `blame --porcelain`). What Git prints is passed through a redactor before it reaches a notification, so a URL with embedded credentials is never shown. Cancelling an operation kills the process tree.

**Models and screens.** A screen is a model in `core` plus a composable in `ui`. The model holds its state in `StateFlow`s and runs Git through `Workspace.perform` or `Workspace.attempt`, which serialise operations per repository, report success and failure the same way everywhere, and refresh the status afterwards. Dialog state lives in the model, and every dialog of a window is mounted once at window level, so a dialog can be opened from another screen or from the palette.

**Windows.** One window per open repository, plus the welcome and repository picker window, which is shown whenever no repository is open. Opening a repository that is already open brings its window forward.

**Refresh.** Keel does not watch the file system. Status is read again when a window gets the focus, after every operation Keel runs, and on `⌘R` / `Ctrl+R`.

**Keyboard.** Every shortcut is an entry of one table (`Keymap.kt`). Screens register a handler for their context; the most recently shown screen is asked first. Bare-key shortcuts are held back while a text field has the focus, and all shortcuts while a dialog is open. Settings → Keybindings lists them all. On Windows and Linux `Ctrl` stands where macOS has `⌘`.

**Commands.** `⌘K` / `Ctrl+K` opens the command palette: every command of the window, the recent repositories and the branches, ranked by a fuzzy match. A command that cannot run now stays listed and says why. `⌘B` / `Ctrl+B` is the same panel narrowed to branches.

**Notifications.** Results appear as toasts in the window that has the focus. Successes go away by themselves; warnings and errors stay until dismissed. Everything is kept in the activity list (`⇧⌘A` / `Ctrl+Shift+A`) for the session. Errors carry what to do next and, behind "Show details", the Git command and its output.

## Settings and stored data

Keel keeps two kinds of settings apart:

- **Git settings** (identity, signing, default branch name, pull behaviour, credential helper, merge tool) are read from and written to Git config with `git config`, at the scope the field names: global, or this repository. Keel stores no copy.
- **Keel's own preferences** (theme, font size, diff defaults, Git binary path, editor, default clone folder, tips) are stored in `settings.json`.

Files Keel writes, all JSON:

| File | Content |
| --- | --- |
| `settings.json` | Preferences. |
| `recents.json` | Known repositories, pinned ones, last opened. |
| `drafts.json` | Unfinished commit messages, per repository. |
| `session.json` | Whether the first run is done, recently run commands. |

Where they live:

| System | Folder |
| --- | --- |
| macOS | `~/Library/Application Support/io.github.pyrlyn.keel/` |
| Windows | `%APPDATA%\Keel\` |
| Linux | `$XDG_CONFIG_HOME/keel/` for `settings.json`, `$XDG_STATE_HOME/keel/` for the rest |

Set the `KEEL_HOME` environment variable to keep all four files in one folder of your choice, for a throwaway profile or a test run:

```bash
KEEL_HOME=/tmp/keel-profile ./gradlew :app:run
```

Keel stores no passwords, tokens or keys.

### Switching things on and off

| What | Where | Effect |
| --- | --- | --- |
| Theme | Settings → Appearance | System, Light or Dark. System follows the operating system. |
| Font size | Settings → Appearance | 10 to 24. |
| Diff defaults | Settings → Appearance | Unified or split, ignore whitespace, word diff, wrap, context lines. Each diff can still be toggled on its own. |
| Tips | Settings → General, or "Don't show again" on the tip | Shows or hides the tip on the picker. |
| Git binary | Settings → General | Empty means the `git` on `PATH`. The path is checked when saved. |
| Editor | Settings → General | The program files are opened with; empty means the system default. A value that is an existing file is run as that program; anything else is split on spaces into a program and arguments, for example `code --wait`. No shell is involved. |
| Commit signing | Settings → Signing | Writes `commit.gpgsign`, `gpg.format` and `user.signingkey`. Git does the signing. |
| Pull behaviour | Settings → General | Writes `pull.rebase`. With nothing configured, pulling a diverged branch asks whether to merge or rebase. |

### Credentials

Keel does not ask for passwords itself. HTTPS remotes use the Git credential helper configured on the machine (Settings → Remotes and credentials shows and sets `credential.helper`); SSH remotes use the running SSH agent. When authentication fails, the error says which of the two to set up. Because prompts are disabled, a remote that needs an interactive password fails rather than hangs.

## Test

```bash
./gradlew check
```

runs the unit and UI tests of every module, ktlint and detekt. Useful narrower runs:

```bash
./gradlew :git:test
```

```bash
./gradlew :core:test --tests 'keel.core.ChangesModelTest'
```

```bash
./gradlew ktlintFormat
```

- `git` and `core` tests run the real `git` against temporary repositories with an isolated configuration (`TempRepo`), so they never read or change your own Git settings. Remotes are bare repositories on disk; no test uses the network.
- `ui` tests render the screens off-screen with the Compose UI test framework and assert on what is drawn and on accessibility semantics.
- Nothing in the test suite opens a native dialog, the browser or the clipboard.

To try the application by hand without touching your profile, run it with `KEEL_HOME` pointing at an empty folder and open a scratch repository.

## Limitations

- **No file watcher.** Changes made outside Keel appear when the window gets the focus or on refresh, not while it stays in front.
- **No credential prompt.** See Credentials above. SSO and device flows of Git hosts are not implemented.
- **No hosting integration.** No pull requests, accounts or avatars. "Open on host" builds a web address from an `http`, `https` or SSH remote URL of the common `host/owner/repository` shape and opens it in the browser.
- **No interactive rebase, submodule workflows, worktrees, Git LFS management or patch files.** Submodules show as changed entries in status.
- **Conflict resolver.** Text conflicts are resolved one conflict at a time or for the whole file, by taking one side, both, or by editing the result. A binary file can only be resolved by taking one side whole. The commit message can be edited for a merge only; a rebase, cherry-pick or revert keeps the message of the commit being applied. The external merge tool is offered only when `merge.tool` is configured.
- **Staging with "Ignore whitespace".** Hunks and lines cannot be staged while whitespace is ignored, because the patch would not match the file; the diff says so and offers to turn the option off.
- **Large and binary files.** A very large diff is not rendered until asked for; binary files show their size and type only. There is no syntax highlighting.
- **Blame.** "Follow moved and copied lines" switches Git's move and copy detection (`-M -C`) on and off; whole-file renames are always followed, because `git blame` has no switch for them. There is no minimap.
- **Repository picker.** Lists the repositories Keel has opened; it does not scan folders for others. Branch and uncommitted changes are shown for the selected repository only.
- **History graph.** At most eight lanes are drawn; rows beyond that keep their text and ref badges.
- **Branches.** A branch is "stale" when its last commit is older than 90 days. No pull request information is shown.
- **Keybindings** can be viewed, not edited. There is one preset.
- **Accessibility.** Every control has a name and role, colour is never the only signal, and everything is reachable by keyboard. Screen-reader announcements of live changes depend on Compose Multiplatform's desktop accessibility support and are limited on Windows and Linux.
- **No animation**, so there is no reduced-motion setting.
- **English only.**
- **Installers are unsigned**, and there is no automatic update.
