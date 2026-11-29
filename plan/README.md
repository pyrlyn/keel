# Keel

<https://github.com/pyrlyn/keel>

A fast, focused desktop Git client.

## Decisions

- The specification is the set of screen documents in `design/`. `docs/PLAN.md` is background.
- Kotlin and Compose Multiplatform for Desktop; the Git backend is the system `git`. The reasoning and the
  sources are in `docs/RESEARCH.md`.
- Deviations from the specification are listed in `docs/RESEARCH.md`, section 6. Add to that list when a
  new one is unavoidable; do not deviate silently.
