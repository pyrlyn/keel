---
title: Keel documentation
tags:
  - keel
  - moc
---

# Keel documentation

Keel is a desktop Git client written in Kotlin with Compose Multiplatform for Desktop. This note
is the map of the vault: every note is linked from here.

## Start here

- [[Overview]]: what Keel is, what works today and what is left out.
- [[Usage]]: starting the application, the sections of a workspace window, every keyboard shortcut.
- [[GUIDE]]: how Keel works, how to run, configure and test it, where it stores its files, and its
  limitations.
- [[PLAN#Remaining work|Remaining work]]: what is left to do, by priority.

## How it is built

- [[Architecture]]: the four modules, how a user action becomes a `git` process, how windows, keys
  and notifications are wired.
- [[Modules]]: one section per Gradle module with its entry points and dependencies.
- [[Build]]: toolchain and versions, the Gradle layout, the commands for building, testing, linting
  and packaging.

## Why it is built this way

- [[RESEARCH]]: what the specification asks for, the options compared for each area, the choices
  and their sources, the dependencies, and the list of deviations from the specification.
- [[PLAN]]: the product plan (goals, non-goals, audiences, milestones, risks) and the decisions
  recorded so far. Background; the screen documents below are the specification.

## Specification

The specification is the set of screen documents in [[design/README|design/]]. It wins over every
other document.

| Screen | Specification |
| --- | --- |
| Welcome and onboarding | [[design/welcome-onboarding\|welcome-onboarding]] |
| Repository picker | [[design/repository-picker\|repository-picker]] |
| Main workspace and changes | [[design/workspace-changes\|workspace-changes]] |
| Commit composer | [[design/commit-composer\|commit-composer]] |
| History and graph | [[design/history-graph\|history-graph]] |
| Diff viewer | [[design/diff-viewer\|diff-viewer]] |
| Branches | [[design/branches\|branches]] |
| Merge, rebase, and conflict resolver | [[design/merge-rebase-conflicts\|merge-rebase-conflicts]] |
| Blame | [[design/blame\|blame]] |
| Stash | [[design/stash\|stash]] |
| Remotes and sync | [[design/remotes-sync\|remotes-sync]] |
| Tags | [[design/tags\|tags]] |
| Settings | [[design/settings\|settings]] |
| Command palette | [[design/command-palette\|command-palette]] |
| Notifications and errors | [[design/notifications-errors\|notifications-errors]] |

## Repository files outside the vault

These stay plain GitHub Markdown and are linked with ordinary links.

- [README.md](../README.md): the project summary.
- [AGENTS.md](../AGENTS.md): the rules of this code base and the commands.
- [toolchain.md](../toolchain.md): every program, Gradle plugin and library, with versions.
- [plan/README.md](../plan/README.md) and [plan/](../plan): the tasks, one folder per task.
- [roadmap.md](../roadmap.md): approved work that is not started.
- [ideas.md](../ideas.md): ideas that are not approved.
- [brand/README.md](../brand/README.md): the logo files and how to use them.
