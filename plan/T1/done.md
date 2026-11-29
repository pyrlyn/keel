# T1. Done

Pull request: https://github.com/pyrlyn/keel/pull/3

## What was done

- The Gradle build: four modules (`git`, `core`, `ui`, `app`), JDK 25, ktlint and detekt in `check`.
- `docs/RESEARCH.md`: the functionality in `design/`, the ambiguities, the options weighed per area with
  sources, the dependencies, the deviations.
- The application: repository picker with the welcome checks, changes and staging, commit composer,
  history and graph, diff viewer, branches, merge and rebase with the conflict resolver, blame, stash,
  remotes and sync, tags, settings, command palette, notifications.
- `docs/GUIDE.md`, and the status in `README.md` and `docs/PLAN.md`.

What is left out and where the implementation deviates from the specification is listed in
`docs/RESEARCH.md`, sections 1 and 6.

## How it was checked

- `./gradlew check`: 636 tests pass (git 174, core 305, ui 151, app 6), ktlint and detekt clean.
- The application was started with a throwaway profile on macOS (arm64) and every section was opened
  against a scratch repository. That run found three defects, each fixed with a test: text outside a
  surface was drawn in black on the dark theme, the Commit button could fall below the edge of the
  composer, and a button with a shortcut was named to assistive technology by the shortcut alone.

Not checked: Windows and Linux, a network remote with authentication, an external merge tool, a screen
reader, the installers.
