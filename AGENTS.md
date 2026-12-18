# Keel: agent instructions

If an `AGENTS.md` or `CLAUDE.md` exists higher in the tree, follow it too; on conflict, ask the creator.

Keel is a desktop Git client written in Kotlin with Compose Multiplatform for Desktop. Everything in this
repository is written in English.

## Where things are

| Path | What |
| --- | --- |
| `design/` | The specification: one document per screen. It wins over everything else |
| `docs/RESEARCH.md` | Why each part is built the way it is, with sources, and the deviations from the specification |
| `docs/GUIDE.md` | How the application works, how to run and test it, its limits |
| `git/` | `keel.git`: runs the system `git` and parses its output. No UI, no application state |
| `core/` | `keel.core`: one model per screen (state and actions), settings, notifications, keymap. No Compose |
| `ui/` | `keel.ui`: the Compose screens, theme and shared components |
| `app/` | `keel.app`: `main`, windows, native dialogs and other desktop integrations |
| `plan/` | Tasks, one folder per task |

## Commands

| Task | Command |
| --- | --- |
| Run the application | `./gradlew :app:run` |
| Format | `./gradlew ktlintFormat` |
| Everything CI would check (ktlint, detekt, tests) | `./gradlew check` |
| One module's tests | `./gradlew :core:test` |
| One test class | `./gradlew :core:test --tests 'keel.core.WorkspaceTest'` |
| Installer for this OS | `./gradlew :app:packageDistributionForCurrentOS` |

Run `ktlintFormat` and `check` as two separate invocations: in one invocation the check reads the files
before the formatter has rewritten them.

The build needs JDK 25 (`mise install`), Git 2.38 or newer on `PATH`, and the shared build settings in a
`packages/shared-settings` directory above this one (or `SHARED_SETTINGS_DIR` pointing at it).

## Rules of this code base

- **The specification decides.** Do not add behaviour the screen documents do not ask for. When a screen
  document changes, change the code and the tests in the same change, and the other way round.
- **Git goes through `keel.git`.** No other module runs `git`. Arguments are a list, never a shell
  string; user-supplied values follow `--end-of-options` or `--`.
- **Nothing Git prints reaches the user unredacted.** `Git` redacts failures and `Notifier` redacts
  notices; do not build a path around them.
- **A screen is a model plus a composable.** `class XModel(val workspace: Workspace)` in `core` exposes
  `StateFlow`s and actions that return a `Job`; `@Composable fun XScreen(model)` in `ui` draws it. Dialogs
  are model state, drawn by `XDialogs(model)`. Commands for the palette are built by `xCommands(model)`.
- **Changes to the repository go through `Workspace.perform` or `Workspace.attempt`**, which serialise
  operations, report the outcome and refresh the status.
- **No magic numbers.** Name the constant; detekt fails the build otherwise.
- **Every shortcut is a `KeyAction`** in `core/Keymap.kt`, handled through `KeyHandler`; nothing reads raw
  key events for a command.
- **Colour is never the only signal.** Status, severity, line kind and selection are also text.
- **Tests use real Git.** Model tests use `workspaceTest { workspace, repo -> }`, screen tests use
  `workspaceUiTest { workspace, repo -> }`; both run in a temporary repository with an isolated Git
  configuration. A bug gets a test in the same change as its fix.
- Comments say why, not what.

## Documentation

Docs and specs are kept in Obsidian format. The repository root is the vault (`.obsidian/`);
notes live in `docs/` and start from `docs/Home.md`.

- Every note starts with YAML frontmatter: `title` and `tags` (the repository name plus the note
  type: `moc`, `overview`, `architecture`, `module`, `guide`, `reference`, `spec`, `research` or
  `adr`).
- Link notes with wiki-links (`[[Note]]`, `[[Note#Heading]]`, `[[Note|text]]`) and embed with
  `![[file]]`. Use Markdown links only for URLs and for source files and folders.
- Every new note is linked from `docs/Home.md` or from a note it links to. No orphan notes and no
  broken wiki-links.
- `README.md`, `AGENTS.md`, `CONTRIBUTING.md`, the changelog and the plan files stay plain GitHub
  Markdown.
- A change that alters behavior a note describes updates that note in the same pull request.

## Tasks

Tasks live in `plan/<id>/task.md`; a folder with `done.md` is closed. Ideas go to `ideas.md`, approved
work that is not started to `roadmap.md`.
