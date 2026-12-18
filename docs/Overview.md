---
title: Keel overview
tags:
  - keel
  - overview
---

# Keel overview

Keel is a desktop Git client. It is a client for everyday Git work (status, staging, commits,
history, branches, merges and rebases, sync with remotes) and deliberately not an IDE, an editor or
a hosting service. The goals, non-goals and intended users are in [[PLAN]].

It is written in Kotlin on the JVM with Compose Multiplatform for Desktop, and it does all Git work
by running the system `git` binary. The reasons for both choices are in
[[RESEARCH#4.1 Language and UI toolkit]] and [[RESEARCH#4.2 Git backend]].

## Current state

The first implementation is in the repository: version `1.0.0` in
[gradle.properties](../gradle.properties), built as task T1
([plan/T1/done.md](../plan/T1/done.md)).

What works today, one screen per document in [[design/README|design/]]:

- The welcome and repository picker window: open, clone or create a repository, recent and pinned
  repositories, first-run checks of the installed Git.
- Changes and staging for files, hunks and line ranges, with the commit composer.
- History with a commit graph, filters, commit detail, and the actions checkout, create branch,
  cherry-pick, revert, reset and compare.
- The diff viewer: unified and split, ignore whitespace, word-level highlights.
- Branches, merge and rebase with a preview and a conflict resolver.
- Blame, stash, remotes and sync (fetch, pull, push), tags.
- Settings, the command palette, notifications with an activity list.

What is not there:

- The items the specification marks as optional or later; they are listed in
  [[RESEARCH#Marked optional or later by the specification]] and collected as ideas in
  [ideas.md](../ideas.md).
- Places where the implementation deviates from the specification; they are listed in
  [[RESEARCH#6. Deviations and partial implementations]].
- The user-visible limits (no file watcher, no credential prompt, no hosting integration, no
  interactive rebase, unsigned installers and others); they are listed in [[GUIDE#Limitations]].

> [!note]
> According to [plan/T1/done.md](../plan/T1/done.md) the application was run by hand on macOS
> (arm64) only. Windows and Linux, a network remote with authentication, an external merge tool, a
> screen reader and the installers were not checked.

Open product decisions (license, pricing and distribution, the first Git host, the accessibility
target level) are listed at the end of [[PLAN#Decisions]]. [roadmap.md](../roadmap.md) holds no
approved work at the moment.

## Platforms

The build targets macOS on Apple Silicon and Linux and Windows on x86_64 ([[GUIDE#Requirements]]).
Installers are `.dmg`, `.msi` and `.deb`, built per operating system and not signed
([[Build#Packaging]]).

## Relation to other Pyrlyn projects

- The build includes the shared ktlint and detekt settings from a `packages/shared-settings`
  directory that lives outside this repository ([[Build#Shared build settings]]).
- [renovate.json](../renovate.json) extends the Renovate configuration of the `pyrlyn/.github`
  repository.
- The screen designs use the Pyrlyn UIkit Figma library, and the logo belongs to the Pyrlyn brand
  family ([[design/README|design/README.md]], [brand/README.md](../brand/README.md)).

## Where to go next

- To use the application: [[Usage]] and [[GUIDE]].
- To change the code: [[Architecture]], [[Modules]] and [[Build]], and the rules in
  [AGENTS.md](../AGENTS.md).
