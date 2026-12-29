<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/logo-dark.svg">
    <img src="assets/logo.svg" alt="keel logo" width="96" height="96">
  </picture>
</p>

<h1><picture><source media="(prefers-color-scheme: dark)" srcset="brand/logo-dark.svg"><img src="brand/logo.svg" width="32" height="32" alt="" align="absmiddle"></picture> Keel</h1>

A fast, focused Git client.

Keel is a desktop source-control application named after a ship's keel: the structural backbone that gives a vessel stability. The product aims to be a reliable foundation for everyday Git work — clear, quick, and uncluttered — without turning into an IDE.

**Status:** First implementation. The application covers the screens in [`design/`](design/README.md): the repository picker, changes and staging, the commit composer, history and graph, diffs, branches, merge and rebase with a conflict resolver, blame, stash, remotes and sync, tags, settings, the command palette and notifications. What is left out, and why, is listed in the [guide](docs/GUIDE.md#limitations).

## Build and run

Keel needs JDK 25 and Git 2.38 or newer.

```bash
./gradlew :app:run
```

```bash
./gradlew check
```

The [guide](docs/GUIDE.md) covers the requirements, configuration, testing and packaging.

## Documentation

- [Documentation home](docs/Home.md) — the map of every note; the documentation is an Obsidian vault rooted at this repository
- [Guide](docs/GUIDE.md) — how Keel works, how to run, configure and test it, and its limitations
- [Research](docs/RESEARCH.md) — the functionality in the specifications, the options weighed for each area, and the choices made
- [Product plan](docs/PLAN.md) — goals, non-goals, audiences, platforms, features, architecture questions, roadmap, risks, and open decisions
- [Design specifications](design/README.md) — screen-by-screen UI specs that must stay synchronized with the Figma design

## Contributing notes

Design documents in `design/` are bound to Figma. When the Figma file changes, the corresponding screen specs must be updated in the same change. The Figma file link is still TBD.

## License

License is an open decision; see [docs/PLAN.md](docs/PLAN.md).
