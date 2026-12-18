---
title: Using Keel
tags:
  - keel
  - guide
---

# Using Keel

How to start Keel and find your way around it. Configuration, credentials, the stored files and
the limitations are described in [[GUIDE]]; this note adds the layout of the application and the
complete list of keyboard shortcuts.

## Start

There is no published installer. Run Keel from a checkout, or build an installer for your own
operating system; both need the toolchain described in [[Build]].

```bash
./gradlew :app:run
```

```bash
./gradlew :app:packageDistributionForCurrentOS
```

To try Keel without touching your profile, point `KEEL_HOME` at an empty folder
([[GUIDE#Settings and stored data]]):

```bash
KEEL_HOME=/tmp/keel-profile ./gradlew :app:run
```

Keel needs Git 2.38 or newer. When the `git` on `PATH` is missing or older, the picker window and
Settings say so; Settings → General can point Keel at another Git binary.

## The picker window

Keel opens on the welcome and repository picker window. From there you can open a folder, clone a
repository, create a new one, and reopen or pin a repository Keel has opened before. The picker
is shown whenever no repository is open, and it comes back as a switcher from a workspace window.
Closing it while no repository is open quits Keel.

The specification is in [[design/welcome-onboarding|welcome-onboarding]] and
[[design/repository-picker|repository-picker]]; the implementation combines the two screens in one
window ([[RESEARCH#6. Deviations and partial implementations]], item 9).

## A workspace window

Each open repository has its own window. Opening a repository that is already open brings its
window forward. The navigation has seven sections:

| Section | What it is for | Specification |
| --- | --- | --- |
| Changes | Status, staging of files, hunks and lines, the commit composer | [[design/workspace-changes\|workspace-changes]], [[design/commit-composer\|commit-composer]], [[design/diff-viewer\|diff-viewer]] |
| History | Commit graph and list, filters, commit detail and actions | [[design/history-graph\|history-graph]] |
| Branches | Local and remote branches, checkout, create, rename, delete, upstream, merge, rebase | [[design/branches\|branches]] |
| Stash | Create, inspect, apply, pop, drop | [[design/stash\|stash]] |
| Remotes | Remotes, fetch, pull, push | [[design/remotes-sync\|remotes-sync]] |
| Tags | List, create, delete, push | [[design/tags\|tags]] |
| Settings | Keel's preferences and the Git settings Keel edits | [[design/settings\|settings]] |

Two more views are reached from other screens, not from the navigation: the merge and rebase setup
with the conflict resolver ([[design/merge-rebase-conflicts|merge-rebase-conflicts]]) and blame
([[design/blame|blame]]).

Settings has the pages General, Appearance, Git identity, Signing, Remotes and credentials,
Integrations, Keybindings and About. What each setting does is in
[[GUIDE#Switching things on and off]].

## Commands and notifications

- The command palette lists every command of the window, the recent repositories and the branches,
  ranked by a fuzzy match. A command that cannot run now stays listed and says why
  ([[design/command-palette|command-palette]]).
- The branch switcher is the same panel narrowed to branches.
- Results appear as notifications in the window that has the focus. Successes go away by
  themselves; warnings and errors stay until dismissed. The activity list keeps the notices of the
  session ([[design/notifications-errors|notifications-errors]]).

## Refreshing

Keel does not watch the file system. Status is read again when a window gets the focus, after
every operation Keel runs, and when you ask for a refresh.

## Keyboard shortcuts

The table below is the content of
[Keymap.kt](../core/src/main/kotlin/keel/core/Keymap.kt), which is the single source of every
shortcut; Settings → Keybindings shows the same list. There is one preset, "Keel default", and the
bindings cannot be edited.

- The same key can mean different things on different screens: a shortcut belongs to a context,
  and the screen on show decides.
- Shortcuts without `⌘`, `Ctrl` or `Alt` (a letter, `Enter`, `Delete`) do nothing while a text
  field has the focus; `Escape` and combinations with `⌘`, `Ctrl` or `Alt` still do.
- No shortcut works while a dialog is open.

### Everywhere

| Action | macOS | Windows and Linux |
| --- | --- | --- |
| Open repository | `⌘O` | `Ctrl+O` |
| Clone repository | `⇧⌘O` | `Ctrl+Shift+O` |
| Open Settings | `⌘,` | `Ctrl+,` |
| Open command palette | `⌘K` | `Ctrl+K` |
| Show activity history | `⇧⌘A` | `Ctrl+Shift+A` |
| Show Changes | `⌘1` | `Ctrl+1` |
| Show History | `⌘2` | `Ctrl+2` |
| Show Branches | `⌘3` | `Ctrl+3` |
| Refresh status | `⌘R` | `Ctrl+R` |
| Switch branch | `⌘B` | `Ctrl+B` |
| Fetch | `⇧⌘F` | `Ctrl+Shift+F` |
| Pull | `⇧⌘L` | `Ctrl+Shift+L` |
| Push | `⇧⌘P` | `Ctrl+Shift+P` |
| Create stash | `⇧⌘S` | `Ctrl+Shift+S` |
| Search in the current view | `⌘F` | `Ctrl+F` |
| Dismiss the top notification or close a panel | `Escape` | `Escape` |

### Repository picker

| Action | macOS | Windows and Linux |
| --- | --- | --- |
| Create repository | `⌘N` | `Ctrl+N` |
| Pin or unpin repository | `⌘P` | `Ctrl+P` |
| Open the selected repository | `Enter` | `Enter` |
| Next repository | `Down` | `Down` |
| Previous repository | `Up` | `Up` |

### Changes

| Action | macOS | Windows and Linux |
| --- | --- | --- |
| Stage selection | `S` | `S` |
| Unstage selection | `U` | `U` |
| Next file | `J` | `J` |
| Previous file | `K` | `K` |

### Diff viewer

| Action | macOS | Windows and Linux |
| --- | --- | --- |
| Next hunk | `]` | `]` |
| Previous hunk | `[` | `[` |
| Toggle ignore whitespace | `W` | `W` |
| Toggle unified or split view | `D` | `D` |

### Commit composer

| Action | macOS | Windows and Linux |
| --- | --- | --- |
| Commit | `⌘Enter` | `Ctrl+Enter` |
| Amend last commit | `⇧⌘Enter` | `Ctrl+Shift+Enter` |
| Collapse the composer | `Escape` | `Escape` |

### History

| Action | macOS | Windows and Linux |
| --- | --- | --- |
| Next commit | `J` | `J` |
| Previous commit | `K` | `K` |
| Next commit | `Down` | `Down` |
| Previous commit | `Up` | `Up` |
| Search commits | `/` | `/` |
| Check out commit | `C` | `C` |
| Create branch from commit | `B` | `B` |
| Revert commit | `R` | `R` |
| Copy commit hash | `⌘C` | `Ctrl+C` |

### Branches

| Action | macOS | Windows and Linux |
| --- | --- | --- |
| Create branch | `C` | `C` |
| Create branch | `⌘N` | `Ctrl+N` |
| Check out branch | `Enter` | `Enter` |
| Search branches | `/` | `/` |
| Delete branch | `Delete` | `Delete` |

### Conflict resolver

| Action | macOS | Windows and Linux |
| --- | --- | --- |
| Continue | `⌘Enter` | `Ctrl+Enter` |
| Take ours for the selected conflict | `O` | `O` |
| Take theirs for the selected conflict | `T` | `T` |
| Move focus to Abort | `Escape` | `Escape` |
| Next conflicted file | `Down` | `Down` |
| Previous conflicted file | `Up` | `Up` |
| Next conflict in the file | `Right` | `Right` |
| Previous conflict in the file | `Left` | `Left` |

### Blame

| Action | macOS | Windows and Linux |
| --- | --- | --- |
| Next blame group | `⌥Down` | `Alt+Down` |
| Previous blame group | `⌥Up` | `Alt+Up` |
| Next line | `Down` | `Down` |
| Previous line | `Up` | `Up` |
| Open commit in History | `Enter` | `Enter` |
| Older revision for this line | `[` | `[` |

### Stash

| Action | macOS | Windows and Linux |
| --- | --- | --- |
| Apply stash | `Enter` | `Enter` |
| Drop stash | `Delete` | `Delete` |
| Next stash | `J` | `J` |
| Previous stash | `K` | `K` |

### Tags

| Action | macOS | Windows and Linux |
| --- | --- | --- |
| Search tags | `/` | `/` |
| Create tag | `C` | `C` |
| Create tag | `⌘N` | `Ctrl+N` |
| Open target commit in History | `Enter` | `Enter` |
| Delete tag | `Delete` | `Delete` |

### Command palette

| Action | macOS | Windows and Linux |
| --- | --- | --- |
| Run the highlighted command | `Enter` | `Enter` |
| Close the palette | `Escape` | `Escape` |
