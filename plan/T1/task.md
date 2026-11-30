---
status: in progress
priority: P0
complexity: 5
readiness: 100%
agent: Claude Code / claude-fable-5-2
---

# T1. Implement the application from the design specifications

The repository held only the product plan and fifteen screen specifications. This task studies them,
researches how to build each part, and implements all of it: the screens, their states and edge cases,
with tests and documentation.

Done means: every screen in `design/` works as specified or its gap is listed with a reason;
`docs/RESEARCH.md` records options, choices and sources; `./gradlew check` passes; the work is on a branch
with an open pull request that is not merged.

Check: `./gradlew check` passes and `./gradlew :app:run` opens a repository and shows every screen.

## Execution plan

1. Read `design/` and list the functionality and the ambiguities (`docs/RESEARCH.md`, sections 1 and 2).
2. Research each area and choose (`docs/RESEARCH.md`, sections 4 to 6).
3. Build skeleton: Gradle modules `git`, `core`, `ui`, `app`; ktlint and detekt with the magic-number rule.
4. `git`: runner, redaction, error classification, and one file per Git area, tested on real repositories.
5. `core`: workspace, notifications, keymap, commands, settings stores, one model per screen, with tests.
6. `ui`: theme, shared components, key dispatcher, one screen per specification, with screen tests.
7. `app`: windows, key routing, native folder picker, open and reveal.
8. Documentation: `README.md`, `docs/GUIDE.md`, `docs/PLAN.md` decisions, `toolchain.md`.
9. `./gradlew check`, a manual run, then the pull request.
