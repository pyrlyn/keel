---
title: Keel research
tags:
  - keel
  - research
---

# Keel research

This document records what the design specifications in [[design/README|`../design/`]] ask for, the
questions they leave open, and how each part is implemented: the options that were compared, the one
chosen, the reason, and the sources.

**How to read the sources.** Every fact carries its primary source: the vendor's documentation, the
project's own repository, or the registry. All sources were checked on **2026-11-29**. Git facts refer to
the Git 2.56.1 documentation unless a source file is named. Compose facts read from the `jb-main` branch
of `compose-multiplatform-core` may be ahead of the pinned release and are marked *source-inferred*. A
fact that only a secondary source supports is marked **unverified**.

## 1. Functionality in the specification

The specification is `design/README.md` plus fifteen screen documents. There is no `SPEC.md`; the product
plan [[PLAN|`PLAN.md`]] gives background but the screen documents are the specification.

Shared conventions (`design/README.md`): one primary workspace window per repository with more windows
allowed; persistent chrome (navigation, title with repository and branch, sync indicator); destructive
actions confirmed; empty, loading and error states on every screen that loads data; shortcuts are
proposals.

| Screen | Scenarios | States and edge cases |
| --- | --- | --- |
| Welcome and onboarding | Open, clone, create; recents with name, path, last opened; first-run checks (Git present, identity, default clone location); dismissible tips; link to Settings | No recents; Git missing or broken; identity unset (non-blocking); a recent whose folder is gone; closing with nothing open stays on the picker |
| Repository picker | Search; Pinned, Recent, Other sections; open, pin, forget, reveal, relocate, clone, create, add existing; switcher mode | Path missing, not a repository, permission denied, clone failed (list stays usable); already-open repository is focused unless a new window is asked for; forgetting never deletes from disk |
| Workspace and changes | Chrome (repository, branch, ahead/behind, operation badge); navigation; file list grouped by status; filters and path search; stage, unstage, discard for a file, a hunk or a line range; open in editor; refresh | Clean tree; status failed with retry and navigation kept; discard confirmed when unrecoverable; operation banner stays until the operation ends; refresh must not reset focus |
| Commit composer | Subject, body, staged summary, commit, amend, co-author trailer, advanced options (sign, date, allow empty, skip hooks) | Nothing staged (explicit "stage all and commit"); in progress; hook, signing, empty-message or lock failure keeps the text; amend of a pushed commit needs an extra confirmation; draft survives view switches and restarts |
| History and graph | Graph and list; search, ref, path, author and date filters as chips; detail and diff; checkout, create branch, cherry-pick, revert, reset (soft, mixed, hard), copy hash, open on host; compare two commits | No commits yet; incremental loading; read failure with retry and a plain-list fallback; detached-HEAD warning with a branch offer; hard reset confirmed |
| Diff viewer | File header (path, modes, rename, binary); unified and split; wrap, ignore whitespace, word diff, expand context; hunk and line staging; search | Nothing selected; no textual diff, with the reason; very large diff behind a warning; binary placeholder; failure with "open externally" |
| Branches | Current, Local, Remote groups; search; filters (local only, stale, merged); detail; checkout, create, rename, delete, set and unset upstream, merge into current, rebase onto, publish; dirty-tree checkout dialog (stash, bring, abort) | Brand-new repository; names first, divergence after; checkout or delete rejected; unmerged or remote delete confirmed; rename validates the name and offers to update the upstream; remote branch checks out as a tracking branch |
| Merge, rebase, conflicts | Setup with preview (commits, fast-forward, likely conflicts) and options; resolver with file list, ours, theirs, base and result; take ours, theirs, base; mark resolved and unresolved; continue, skip, abort; message editor; external mergetool | Nothing to merge; conflicts after continue; abort confirmed; resolving with markers left needs explicit confirmation; the mid-operation state is never hidden; `Escape` focuses Abort and does not abort |
| Blame | Path and commit selector; gutter (hash, author, date) per group; commit detail; open in History, show diff, walk to the older revision; follow-renames toggle; search | No file; large file; file absent in that commit, binary file, failure, with "show without blame" and "pick another revision" |
| Stash | List; create with message, untracked, ignored (confirmed); detail and diff; apply, pop, drop, branch from stash | No stashes; clean tree disables Create with a reason; apply or pop conflict goes to the resolver; pop drops only on success; drop confirmed and names the stash |
| Remotes and sync | Remote list with add, edit, remove; upstream summary and last fetched; fetch, pull, push; options (prune, rebase, tags, set upstream, force-with-lease); output log; open on host | No remotes; best-effort cancel that says the remote may still complete; auth, network, non-fast-forward, hook and divergence errors each with a next safe action; push without upstream asks; force is never the primary button |
| Tags | Filterable list (name, type, target, labelled date); detail; create (lightweight or annotated, message, sign); delete local then remote; push one or all; checkout; copy name; open in History | No tags; invalid name, signing failure, push rejected, remote delete failed; the create form keeps its message |
| Settings | General, Appearance, Git identity, Signing, Remotes and credentials, Integrations, Keybindings, About; global and repository scope; external tools | Config write failed, invalid email, missing Git binary; field-level errors; explicit "inherit global"; no dangerous standing defaults |
| Command palette | Search field; ranked results (icon, title, shortcut, subtitle); recents on an empty query; disabled commands with a reason; follow-up dialogs | No matches (query stays editable); a failed command closes the palette and goes to notifications; an unavailable command keeps it open with an explanation |
| Notifications and errors | Toasts with severity, title, message, actions; progress toast with cancel, updated in place; activity history; technical detail hidden by default; link into Settings | Success and info auto-dismiss, errors stay; stacking with "+N more"; copied details are redacted; `Escape` never confirms a destructive dialog |

### Marked optional or later by the specification

These are named in the screen documents as "later", "optional", "if feasible" or "not required for v1".
They are not implemented unless listed as implemented in section 6.

| Item | Where | Status |
| --- | --- | --- |
| Clone host picker | welcome | Not implemented ("later") |
| Documentation footer link | welcome | Not implemented ("later"; there is no documentation site) |
| Directory scan in the picker | picker | Not implemented ("optionally") |
| Drag-and-drop of paths | changes | Not implemented ("not required for v1") |
| Image diff | diff | Not implemented ("later if feasible") |
| Syntax highlighting | blame | Not implemented (conditional on the diff viewer having it; see 4.4) |
| Blame minimap | blame | Not implemented ("not required for v1") |
| Pull request associated with a branch | branches | Not implemented (needs host integration) |
| Integrations (connected host accounts) | settings | Not implemented ("later"); the section says so |
| Palette preview, prefix filters, commit search | palette | Not implemented ("not required for v1", "if any", "optionally") |
| Interactive rebase | PLAN | Not implemented ("in a later milestone") |
| Branch from stash | stash | Implemented ("if offered in v1"; one Git command) |
| Open on host | history, remotes | Implemented as "open the web page derived from the remote URL" |
| External mergetool | conflicts | Implemented as an escape hatch |

## 2. Ambiguities and contradictions

| # | Issue | Resolution |
| --- | --- | --- |
| 1 | The task refers to `SPEC.md`; the folder has none. | The screen documents are the specification. |
| 2 | `PLAN.md` says the repository holds no application code during planning; the task is to implement. | The task wins; `PLAN.md` and `README.md` are updated to say the status changed. |
| 3 | Platform, UI toolkit, language and Git backend are open decisions in `PLAN.md`. | Kotlin and Compose Multiplatform were chosen by the creator; the backend is decided in 4.2. |
| 4 | Default pull behaviour (merge or rebase) is open. | Keel follows Git's own configuration (`pull.rebase`) and offers a per-action override; Settings edits the value. No Keel-only default is invented. |
| 5 | `⌘P` is proposed both for pinning a repository and for the palette, and the palette spec forbids a silent fight. | The palette is `⌘K`; `⌘P` pins, and only inside the picker. |
| 6 | `⌘N` means create repository (welcome), create branch (branches) and create tag (tags). | The focused view decides: each binding belongs to a key context. |
| 7 | `⌘3` for Branches is "TBD"; no numbers are given for Stash, Remotes, Tags. | `⌘1`–`⌘3` as proposed; the other sections are reached from the sidebar and the palette. No extra bindings are invented. |
| 8 | Single-letter shortcuts (`S`, `U`, `J`, `K`, `C`, `B`, `R`, `W`, `D`, `O`, `T`, `/`, `[`, `]`) would fire while typing a commit message or a search. | The key dispatcher ignores unmodified letter shortcuts while a text field has focus and while a dialog is open. |
| 9 | `S` and `U` are bound to "the selection" (changes) and to "the selected hunk or lines" (diff). | Focus decides: in the file list they act on the file, in the diff pane on the hunk or lines. |
| 10 | Blame asks for a "follow renames" toggle, but Git's blame always follows whole-file renames and has no switch for it. | The toggle controls detection of moved and copied lines (`-M -C`), the part Git lets a client control. Recorded as a deviation (section 6). |
| 11 | The "stale" branch filter is not defined. | A branch whose last commit is older than 90 days is stale; the number is one named constant (`STALE_AFTER_DAYS`). |
| 12 | A stash apply or pop that conflicts "enters the standard resolver", but Git has no in-progress operation for it, so there is nothing to continue or abort. | The resolver opens whenever there are unmerged files. Without an operation, abort undoes the apply (`git reset --merge`): the applied changes are dropped and the stash is kept. |
| 13 | "Amend is offered when HEAD is a local, unpublished commit the user just made": "just made" is not measurable. | Amend is offered whenever HEAD exists and no operation is in progress; a commit that is already on a remote-tracking branch requires the extra confirmation the same sentence asks for. |
| 14 | Diff: clicking a line number "may open blame or an external editor" (open decision). | The line number opens blame at that line's file; the file header offers the editor. |
| 15 | Changes: double-click "may open the file in the system editor or a configured external editor". | Double-click opens the configured editor, or the system default when none is set. |
| 16 | Settings has "Signing: key or SSH signing preference" and "probing … signing keys", but no way to list keys is specified. | Settings edits `commit.gpgsign`, `gpg.format` and `user.signingkey` as text; keys are not enumerated. |
| 17 | "Credential or SSH agent prompt hook (OS-native where possible)". | See 4.11: Keel relies on the credential helper and SSH agent already configured for Git and never prompts for a secret itself. Recorded as a partial implementation. |
| 18 | The keybinding "viewer and editor (even if v1 only supports presets)". | One preset, "Keel default", shown in a read-only viewer. |
| 19 | Notifications ask for reduced motion; Compose for Desktop exposes no reduce-motion setting. | Toasts are not animated at all, so there is no motion to reduce. |

## 3. Method

For each area the options were compared on: correctness against real Git behaviour, whether the option is
maintained, what it adds to the dependency graph, and whether it works on macOS (arm64), Windows and
Linux. The specification wins over research; the deviations are listed in section 6.

## 4. Research by area

### 4.1 Language and UI toolkit

Decided by the creator: Kotlin on the JVM with Compose Multiplatform for Desktop.

- Compose Multiplatform 1.12.2 is the latest stable release (2026-10-15) and Kotlin 2.4.21 is the latest
  stable compiler. Sources: <https://github.com/JetBrains/compose-multiplatform/releases>,
  <https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/maven-metadata.xml>.
- Widgets: Material 3 from Compose, themed with Keel's own colour, spacing and type tokens
  (`ui/Theme.kt`). The alternative, a hand-written widget set on `foundation`, would re-implement focus
  rings, text fields and dialogs for no user-visible gain. `isSystemInDarkTheme()` follows the system
  theme live since 1.12.0: <https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.12.0>.
- Windows: one `Window` per open repository inside `application {}`, keyed by workspace, plus the picker
  window. Source:
  <https://kotlinlang.org/docs/multiplatform/compose-desktop-top-level-windows-management.html>.
- Structure: four Gradle modules. `:git` talks to Git and knows nothing about the UI; `:core` holds the
  screen models (state and actions, no Compose); `:ui` holds the Compose screens; `:app` holds `main`, the
  windows and the desktop integrations. Models are testable without a window, and screens are testable
  without a display.

### 4.2 Git backend

| Option | For | Against |
| --- | --- | --- |
| System `git` (chosen) | Exactly Git's behaviour, including hooks, credential helpers, signing, `git apply --cached`, `merge-tree`, every config key; what the user's terminal does | A process per operation; output must be parsed; Git must be installed |
| JGit 7.8.1 | Pure Java, no process | Does not run all hooks, has no credential-helper support, no `git apply --cached` equivalent for line staging and no `merge-tree` preview |
| git24j (libgit2 binding) | Fast | Unmaintained |
| gitoxide | Fast, modern | No push, merge, rebase or stash yet; not a JVM library |

Sources: JGit <https://github.com/eclipse-jgit/jgit/blob/master/README.md> and its hooks issue
<https://github.com/eclipse-jgit/jgit/issues/71>; git24j <https://github.com/git24j/git24j>; gitoxide
<https://github.com/GitoxideLabs/gitoxide/blob/main/crate-status.md>. The established desktop clients
shell out as well: GitHub Desktop through dugite
(<https://github.com/desktop/dugite/blob/main/docs/overview.md>), Visual Studio Code
(<https://github.com/microsoft/vscode/blob/main/extensions/git/src/git.ts>) and lazygit
(<https://github.com/jesseduffield/lazygit/blob/master/pkg/app/app.go>).

**Choice:** system `git`, minimum version 2.38 (the first with `merge-tree --write-tree`, see 4.8). The
welcome screen and Settings check the version and explain what to do when Git is missing or too old.

How Git is run (`git/Git.kt`):

- Arguments are passed as an argument vector, never through a shell. Values that could start with `-`
  follow `--end-of-options` (available since Git 2.24, <https://git-scm.com/docs/gitcli>) or `--`.
- `LC_ALL=C` keeps messages in English so that failures can be classified; Git's own tests do the same:
  <https://raw.githubusercontent.com/git/git/master/po/README.md>.
- `GIT_TERMINAL_PROMPT=0` stops Git from waiting for input on a terminal that does not exist;
  `GIT_OPTIONAL_LOCKS=0` keeps background status reads from taking the index lock. Sources:
  <https://git-scm.com/docs/git>, <https://git-scm.com/docs/git-status#_background_refresh>.
- Cancelling an operation kills the process tree. A test caught that cancelling only the coroutine left
  the process running.
- Everything Git prints passes through a redactor before it reaches a notification, the activity history
  or the clipboard: credentials in URLs, authorization headers, tokens and private-key blocks are masked.

### 4.3 Status and staging

- Status is read with `git status --porcelain=v2 --branch -z`, the format Git documents as stable for
  scripts; it carries the branch, upstream, ahead/behind, renames, conflicts and submodule state in one
  call: <https://git-scm.com/docs/git-status>.
- Whole-file staging uses `git add`, `git restore --staged` and `git restore`; untracked files are
  discarded with `git clean`, which is why discard asks first.
- **Hunk and line staging.** Options: (a) drive `git add -p` interactively; (b) build a patch and pipe it
  to `git apply --cached`. `git add -p` and git-gui themselves take route (b): they recompute the hunk
  header and pipe the patch to `git apply --cached`
  (<https://raw.githubusercontent.com/git/git/master/add-patch.c>,
  <https://raw.githubusercontent.com/git/git/master/git-gui/lib/diff.tcl>). **Choice:** (b). The rule for
  a subset of lines is the one Git documents for editing patches: an unselected `-` line becomes context,
  an unselected `+` line is dropped (<https://git-scm.com/docs/git-add#_editing_patches>). Unstage applies
  the patch to the index in reverse; discard applies it to the working tree in reverse
  (<https://git-scm.com/docs/git-apply>). `git apply` needs the `diff --git` header and, for new and
  deleted files, the mode lines (<https://raw.githubusercontent.com/git/git/master/apply.c>).
- A diff taken with whitespace ignored omits lines, so a patch built from it would not apply. Hunk and
  line actions are therefore disabled while "Ignore whitespace" is on, with the reason shown.
- **Refresh.** Options: a file watcher, or refreshing at defined moments. The JDK `WatchService` polls on
  macOS (<https://github.com/openjdk/jdk/blob/master/src/java.base/macosx/classes/sun/nio/fs/BsdFileSystem.java>);
  `directory-watcher` 0.19.1 gives native macOS events but needs JNA and has had no commits since
  2025-06-23 (<https://github.com/gmethvin/directory-watcher>); kfswatch is not recursive. **Choice:** no
  watcher. Status refreshes when the window becomes active, after every operation Keel runs, and on
  `⌘R`. The specification asks for a refresh command and for refreshes that do not move focus; it does
  not ask for live watching.

### 4.4 Diff

- Diffs come from `git diff` (`--no-color --no-ext-diff -M`, with `-U<n>`, `-w`, `--cached`, or two
  revisions) and are parsed into files, hunks and lines; Git marks a binary file in the output itself
  (<https://git-scm.com/docs/git-diff>, <https://raw.githubusercontent.com/git/git/master/diff.c>).
  An untracked file is diffed against the null device.
- Large diffs: `--numstat` runs first; above a named limit of changed lines the diff is not loaded until
  the user asks.
- **Word-level highlights.** Options: java-diff-utils 4.18 (2026-10-18, Apache-2.0, no runtime
  dependencies, <https://github.com/java-diff-utils/java-diff-utils/releases>);
  kotlin-multiplatform-diff 1.4.0 (multiplatform, which a JVM application does not need);
  diff-match-patch (archived); parsing `git diff --word-diff=porcelain` (a second Git call per file and a
  second parser). **Choice:** java-diff-utils on token lists of each removed/added line pair.
- **Syntax highlighting.** `dev.snipme:highlights` 1.2.0 is regex-based with a short language list;
  tree-sitter bindings and tm4e bring native libraries or an editor-sized dependency. The plan asks for
  highlighting only "if it can be done without pulling in a full editor", and the diff specification does
  not list it as a component. **Choice:** none in this version.
- Split view pairs removed and added lines of a hunk side by side; unified stays the default because the
  specification names it the accessible one.

### 4.5 Commit

- `git commit` with `-m` for the subject and the body, `--amend`, `--allow-empty`, `--no-verify`,
  `-S`/`--no-gpg-sign`, `--date`, and a `Co-authored-by` trailer appended to the message
  (<https://git-scm.com/docs/git-commit>). SSH signing needs Git 2.34 or newer.
- A commit made during a merge uses `git commit` as well, which concludes the merge.
- Hooks run because Git runs them; their output is the technical detail of the failure notice.
- Drafts are saved per repository in Keel's state directory on every edit and removed after a successful
  commit, so switching views or quitting loses nothing.
- Whether HEAD is already published is answered by `git for-each-ref --contains <hash> refs/remotes`.

### 4.6 History and graph

- `git log` with a custom `--format` of NUL-separated fields, `--topo-order`, `--decorate=full`, and the
  filters `--author`, `--grep`, `--since`, `--until`, `-- <path>`, read in pages
  (<https://git-scm.com/docs/git-log>). A hash typed into the search is resolved directly.
- The graph is laid out in Keel from the parent lists (one lane per open branch line, the first parent
  keeps its lane). The alternative, parsing `git log --graph` ASCII art, ties the drawing to a text format
  meant for terminals. If the layout fails, the list is shown without lanes, as the specification asks.
- Actions map to `git switch --detach`, `git branch`, `git cherry-pick`, `git revert`, `git reset
  --soft|--mixed|--hard` (<https://git-scm.com/docs/git-reset>); a cherry-pick or revert that stops goes
  to the resolver.
- "Open on host" turns the remote URL (SSH or HTTPS form) into the web URL of the commit and opens the
  browser; nothing is sent anywhere by Keel itself.

### 4.7 Branches

- `git for-each-ref` with a format string gives name, upstream, ahead/behind, last commit and date in one
  call (<https://git-scm.com/docs/git-for-each-ref>).
- Names are validated with `git check-ref-format --branch`; because that command also expands `@{-n}`
  shorthand (<https://git-scm.com/docs/git-check-ref-format>), names containing `@{` are rejected first.
- Switching with local changes offers the three choices of the specification: stash and switch, bring the
  changes (`git switch`, which Git refuses when it would overwrite them), or cancel.
- "Merged" is `git for-each-ref --merged HEAD`; "stale" is defined in section 2, item 11.

### 4.8 Merge, rebase and conflicts

- **Preview.** `git merge-tree --write-tree` (Git 2.38.0) performs the merge in memory, writes nothing to
  the working tree or the index, and exits 1 when there are conflicts, listing the files
  (<https://git-scm.com/docs/git-merge-tree>,
  <https://raw.githubusercontent.com/git/git/master/Documentation/RelNotes/2.38.0.adoc>). The commits to
  be brought in come from `git log`, the fast-forward check from `git merge-base --is-ancestor`. For a
  rebase the same in-memory merge of the two tips estimates the conflicts; this is an estimate, and the
  screen says so.
- **Detecting an operation.** The pseudo-refs `MERGE_HEAD`, `CHERRY_PICK_HEAD`, `REVERT_HEAD` and
  `REBASE_HEAD` (<https://git-scm.com/docs/gitrevisions>) are resolved with `git rev-parse`; rebase
  progress is read from `rebase-merge/` and `rebase-apply/` in the Git directory, which is where Git's own
  status reads it (<https://raw.githubusercontent.com/git/git/master/wt-status.c>). That these directories
  keep their layout with the reftable backend is **unverified**.
- **Continue.** `git merge --continue` opens an editor
  (<https://raw.githubusercontent.com/git/git/master/builtin/merge.c>), so a merge is concluded with
  `git commit --no-edit` or with the message from Keel's message editor; rebase, cherry-pick and revert
  use their own `--continue` with the editor disabled.
- **Sides.** Index stages 1, 2 and 3 are base, ours and theirs (`git ls-files -u`,
  <https://git-scm.com/docs/git-ls-files>). During a rebase "ours" is the branch being rebased onto and
  "theirs" the commit being replayed (<https://git-scm.com/docs/git-checkout>,
  <https://git-scm.com/docs/git-rebase>); the resolver labels both sides with what they mean for the
  operation at hand instead of the bare words.
- **Resolving.** A whole-file side is written with `git checkout-index --stage=<n>`; per-hunk choices
  edit the conflict blocks of the file (parsed, including diff3 base sections) and write the result;
  "mark resolved" is `git add`, "mark unresolved" is `git update-index --unresolve`. The external tool is
  `git mergetool`.

### 4.9 Blame

- `git blame --porcelain` gives hash, author, time and line content per group
  (<https://git-scm.com/docs/git-blame>). `git blame` does not accept `--end-of-options`, so the revision
  is first resolved to a hash with `git rev-parse --verify`.
- Git documents that blame follows whole-file renames and that "currently there is no option to turn the
  rename-following off"; `-M` and `-C` additionally detect moved and copied lines. Hence the deviation in
  section 2, item 10.
- "Older revision for this line" re-runs blame at the parent of the line's commit, on the path the
  `previous` field of the porcelain output names (present in the source,
  <https://raw.githubusercontent.com/git/git/master/builtin/blame.c>).

### 4.10 Stash

`git stash push` (`-m`, `--include-untracked`, `--all`), `list` with a format string, `show -p`, `apply`,
`pop`, `drop`, `branch` (<https://git-scm.com/docs/git-stash>). Git appends status output to a failed
apply; the failure is classified from the part before it, so a conflict is reported as a conflict.

### 4.11 Remotes and sync

- `git remote` (add, set-url, remove), `git fetch` (`--prune`), `git pull` (`--rebase`, `--no-rebase`),
  `git push` (`--set-upstream`, `--tags`, `--force-with-lease`), with `--progress` feeding the progress
  notice (<https://git-scm.com/docs/git-fetch>, <https://git-scm.com/docs/git-pull>,
  <https://git-scm.com/docs/git-push>).
- **Force.** Plain `--force` is never offered. A bare `--force-with-lease` is documented as unsafe when
  something fetches in the background, so Keel passes the explicit form
  `--force-with-lease=<branch>:<expected commit>` and asks for confirmation in explicit words.
- **Diverged branches.** Since Git 2.33.1 a pull of diverged branches without a configured strategy stops
  with a fatal error (<https://raw.githubusercontent.com/git/git/v2.33.1/builtin/pull.c>). Keel reports
  it with the next safe actions: pull with merge, pull with rebase, or look at the divergence in History.
- **Authentication.** Options: (a) an in-application prompt through `GIT_ASKPASS` and `SSH_ASKPASS`
  (`SSH_ASKPASS_REQUIRE` exists since OpenSSH 8.4, <https://www.openssh.com/txt/release-8.4>), which means
  Keel handles the secret; (b) rely on the credential helper and SSH agent that Git is already configured
  with. **Choice:** (b). The operating system's helpers (the macOS keychain helper, Git Credential
  Manager, an SSH agent) are the OS-native prompt the specification prefers, and Keel never sees a secret.
  With `GIT_TERMINAL_PROMPT=0` a missing credential fails at once with an authentication error that says
  how to configure a helper and offers Retry, so no restart is needed. A Keel-owned prompt is not
  implemented (section 6).
- **Cancel.** Cancelling kills the Git process; the notice says the remote may still have completed it.
- "Last fetched" is the modification time of `FETCH_HEAD`.

### 4.12 Tags

`git for-each-ref refs/tags` distinguishes lightweight from annotated tags and gives tagger, date and
target; `git tag` (`-a -m`, `-s`, `-d`), `git push <remote> <tag>`, `git push --tags`,
`git push <remote> --delete <tag>`, `git ls-remote --tags` to know whether a tag exists on the remote.

### 4.13 Settings and stored data

- **Git settings** are read and written with `git config --get`, `git config <key> <value>` and
  `git config --unset-all`. Git 2.46 deprecates these option forms in favour of subcommands
  (<https://git-scm.com/docs/git-config#_deprecated_modes>), but the subcommands do not exist in the
  minimum version 2.38, and the option forms still work. Each field shows its scope, a repository value
  is written with `--local` only, and "inherit global" unsets the local value.
- **Keel's own settings.** Options: kotlinx-serialization JSON files; multiplatform-settings (a key-value
  wrapper over `java.util.prefs`, awkward for lists and nested data); DataStore (built for Android).
  **Choice:** kotlinx-serialization-json 1.12.0, written atomically; an unreadable file is kept aside,
  reported and replaced by defaults, never fatal. (1.13.0 is the newest release,
  <https://github.com/Kotlin/kotlinx.serialization/releases>; 1.12.0 is the version pinned here.)
- **Where.** macOS `~/Library/Application Support/io.github.pyrlyn.keel`
  (<https://developer.apple.com/library/archive/documentation/FileManagement/Conceptual/FileSystemProgrammingGuide/MacOSXDirectories/MacOSXDirectories.html>),
  Windows `%APPDATA%\Keel` (<https://learn.microsoft.com/en-us/windows/win32/shell/knownfolderid>), Linux
  `$XDG_CONFIG_HOME/keel` and `$XDG_STATE_HOME/keel`
  (<https://specifications.freedesktop.org/basedir/latest/>). The libraries that compute these are
  archived (`dev.dirs:directories`, <https://github.com/dirs-dev/directories-jvm>) or need JNA
  (`net.harawata:appdirs`, <https://github.com/harawata/appdirs>), so the three cases are resolved in
  `core/AppPaths.kt`. `KEEL_HOME` overrides the location.

### 4.14 Command palette

- Commands are plain values (title, category, shortcut, availability with a reason, action) that every
  screen contributes; the palette, the global shortcuts and the tests use the same list.
- **Matching.** Options: fuzzywuzzy ports (GPL, Levenshtein distance, wrong tool for subsequence
  matching), `sublime-fuzzy` 2.3.4, Apache Commons Text `FuzzyScore`
  (<https://github.com/apache/commons-text/blob/master/src/main/java/org/apache/commons/text/similarity/FuzzyScore.java>,
  a whole text library for one small class), no maintained fzf port for the JVM. **Choice:** a subsequence
  scorer in `core/Commands.kt` that rewards word starts and consecutive characters and returns the matched
  positions for emphasis.
- The palette passes no text to logs; a command's follow-up dialog collects its own input.

### 4.15 Notifications and errors

- One `Notifier` per application: notices with severity, title, message, actions, optional progress and
  cancel, optional technical detail; a bounded history backs the activity drawer.
- Git failures are classified from the exit code and the message (authentication, network,
  non-fast-forward, conflict, hook, lock, not a repository, …) and mapped to a title, advice and the next
  safe actions.
- Success and information notices dismiss themselves; warnings and errors stay.

### 4.16 Keyboard

- A key press is turned into a platform-neutral `Shortcut` at the window level (`onPreviewKeyEvent`,
  <https://kotlinlang.org/docs/multiplatform/compose-desktop-keyboard.html>) and looked up in the keymap
  for the active contexts. `⌘` on macOS is `Ctrl` elsewhere.
- A `MenuBar` with `KeyShortcut`s was the alternative; it cannot express single-letter and
  context-dependent bindings, and would register every shortcut twice. Keel has no menu bar; every
  command is in the palette.

### 4.17 Accessibility

- Compose for Desktop is accessible on macOS; on Windows it works through the Java Access Bridge, which
  must be enabled (`jabswitch /enable`) and packaged (`modules("jdk.accessibility")`); Linux is not
  supported. Source: <https://kotlinlang.org/docs/multiplatform/compose-desktop-accessibility.html>.
- Every state that colour conveys is also text: file status, line kind ("added", "removed" and the `+`
  and `-` prefixes), severity, ahead/behind, branch being current, tag type.
- Screens set `liveRegion`, `heading` and pane titles. The desktop accessibility bridge does not forward
  live regions, headings, state descriptions or collection info yet (*source-inferred* from
  <https://github.com/JetBrains/compose-multiplatform-core/tree/jb-main/compose/ui/ui/src/desktopMain/kotlin/androidx/compose/ui/platform/a11y>),
  so "announced" requirements are met only as far as the toolkit allows (section 6).

### 4.18 Desktop integration

- **Folder picker.** AWT's `FileDialog` picks folders only on macOS, through the
  `apple.awt.fileDialogForDirectories` property
  (<https://github.com/openjdk/jdk/blob/master/src/java.desktop/macosx/classes/sun/lwawt/macosx/CFileDialog.java>);
  `JFileChooser` is drawn by Swing and is not the native dialog. FileKit 0.17.1 (MIT) opens the native
  dialog on macOS and Windows and the XDG portal on Linux; it brings JNA 5.19.1 and dbus-java 5.2.2
  (<https://github.com/vinceglb/FileKit/releases>, <https://filekit.mintlify.app/dialogs/directory-picker>,
  <https://repo1.maven.org/maven2/io/github/vinceglb/filekit-dialogs-jvm/0.17.1/filekit-dialogs-jvm-0.17.1.pom>).
  **Choice:** FileKit, because the specification asks for a native folder picker on every platform.
- **Open and reveal.** `java.awt.Desktop.open` and `browse`
  (<https://docs.oracle.com/en/java/javase/25/docs/api/java.desktop/java/awt/Desktop.html>). Revealing a
  file uses `Desktop.browseFileDirectory` where supported (macOS only) and `open -R` on macOS; `xdg-open`
  has no reveal (<https://portland.freedesktop.org/doc/xdg-open.html>), so Linux opens the containing
  folder. Windows `explorer /select,` is **unverified** and therefore not used; Windows opens the folder.

### 4.19 Testing

- `:git` and `:core` tests run real Git in temporary repositories with an isolated configuration
  (`GIT_CONFIG_GLOBAL`, `GIT_CONFIG_NOSYSTEM`, <https://git-scm.com/docs/git-config>), so no test reads or
  writes the developer's own Git settings.
- UI tests use `runComposeUiTest` from the `v2` package (the `v1` entry point is deprecated), which
  renders off-screen and needs no display
  (<https://kotlinlang.org/docs/multiplatform/compose-test.html>,
  <https://github.com/JetBrains/compose-multiplatform-core/blob/jb-main/compose/ui/ui-test/src/skikoMain/kotlin/androidx/compose/ui/test/ComposeUiTest.skiko.kt>).
- `runTest` has a 60-second default timeout
  (<https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-test/kotlinx.coroutines.test/run-test.html>);
  tests that start Git processes raise it through one named constant.

### 4.20 Packaging

Compose's Gradle plugin packages with `jpackage` (JDK 17 or newer; no cross-compilation, each OS builds
its own installer): `./gradlew :app:run`, `:app:packageDistributionForCurrentOS`. Source:
<https://kotlinlang.org/docs/multiplatform/compose-native-distribution.html>. Signing and notarisation are
not set up.

## 5. Dependencies

| Dependency | Version | Used for | Why this one |
| --- | --- | --- | --- |
| Kotlin | 2.4.21 | Language | Creator's decision; latest stable |
| Compose Multiplatform (desktop, Material 3, UI test) | 1.12.2 | UI | Creator's decision; latest stable |
| kotlinx-coroutines (core, swing, test) | 1.11.0 | Running Git off the UI thread, state flows | The standard for Compose state; `swing` provides the UI dispatcher |
| kotlinx-serialization-json | 1.12.0 | Keel's settings and state files | 4.13 |
| java-diff-utils | 4.18 | Word-level diff highlights | 4.4 |
| FileKit dialogs | 0.17.1 | Native folder picker | 4.18 |
| ktlint Gradle plugin, detekt | see `toolchain.md` | Formatting and static checks, including the magic-number rule | Enforce the project rules in `check` |

Nothing else is added. Things written in-house because every ready option was worse: fuzzy matching
(4.14), application directories (4.13), graph layout (4.6).

## 6. Deviations and partial implementations

| # | Specification | What Keel does | Why |
| --- | --- | --- | --- |
| 1 | Blame: "Toggle: follow renames when Git can" | The toggle switches detection of moved and copied lines; whole-file renames are always followed | Git has no option to turn rename-following off (4.9). This is an error in the specification, not a choice |
| 2 | Remotes: "Credential or SSH agent prompt hook (OS-native where possible)" | No Keel-owned prompt; the configured credential helper and SSH agent do the prompting; an authentication failure explains this and offers Retry | 4.11: Keel never handles a secret |
| 3 | Notifications: "Motion can be reduced when the system reduce-motion preference is set" | No animation at all | No reduce-motion API on Compose for Desktop (*source-inferred*) |
| 4 | "Announced" accessibility requirements (alerts, live regions, selection changes) | Semantics are set; the toolkit does not forward all of them to the OS yet | 4.17 |
| 5 | Settings: "Keybinding viewer and editor (even if v1 only supports presets)" | A read-only viewer of the single preset | The specification allows presets only |
| 6 | Settings: Integrations (hosts) | The section exists and says host accounts are not available | Marked "later" |
| 7 | Blame: syntax highlighting "if the diff viewer already has it" | None | The diff viewer has none (4.4) |
| 8 | Live status refresh | Refresh on window activation, after every operation, and on demand | 4.3 |
| 9 | Welcome and repository picker as two screens | One window: the picker, with the welcome heading and the first-run checks above the list until the checks are dismissed | Both screens hold the same three actions and the same list of recent repositories |
| 10 | Picker: "Sections: Pinned, Recent, Other" | Pinned and Recent | "Other" holds the directory scan, which is optional and not implemented |
| 11 | Picker: row with "optional branch or dirty indicator" | Branch and uncommitted changes are shown for the selected repository, in the detail pane | A row indicator needs one Git process per listed repository on every display |
| 12 | Picker: "Type-ahead or `⌘F` focuses search" | `⌘F` | The specification offers either |
| 13 | Changes: "status icon" | The status in words ("Modified", "Untracked") | The same document requires a text equivalent; an icon would only repeat it |
| 14 | Changes: "show partial results if possible" while status loads | A progress state, no partial list | Status is one Git call (4.3); there is nothing partial to show |
| 15 | Changes: row actions | Stage, Unstage and Discard buttons on the selected row only; the shortcuts act on the selection | Buttons on every row crowd the path out of a narrow list |
| 16 | Stash: "`Return` apply … (with a preference or modifier for pop)" | `Return` applies; Pop is a separate button and palette command | A separate command cannot be hit by accident, which is what the sentence asks for |
| 17 | History: "Multi-select for compare (two commits)" | `⌘`-click (`Ctrl`-click) a second commit, or "Compare with selected commit" in the context menu | The specification names no gesture |
| 18 | History: commit graph lanes | At most eight lanes are drawn; rows beyond that keep their text and ref badges | A wider graph leaves no room for the subject; the lanes are "supplementary" in the specification |
| 19 | Settings: "Search inside settings if the list grows" | None | Eight sections fit on one screen; the condition is not met |
| 20 | Settings: loading state "probing … signing keys" | Signing settings are edited as text; keys are not listed or checked | Section 2, item 16 |
| 21 | Merge and rebase: commit message editor | For a merge only; a rebase, cherry-pick or revert keeps the message of the commit being applied | Those operations already have a message; Git asks for none |
| 22 | Branches: rename "with upstream update" | The new name is pushed and tracked; the old remote branch is left, and the dialog says so | Deleting a remote branch is a separate, confirmed action |
| 23 | Branches: deleting a merged branch | Confirmed like any other delete | "Delete never deletes immediately" in the same document |

## 7. Risks

- **Parsing Git output.** Mitigated by using the formats Git documents for scripts (`--porcelain=v2`,
  `-z`, format strings) and by tests against real repositories. Failure classification reads English
  messages, which `LC_ALL=C` fixes; an unrecognised message is still shown in full as an unknown error.
- **Git versions.** Only 2.38 or newer is accepted; older versions are refused with an explanation rather
  than half-working.
- **Large repositories.** Status is one process call per refresh; history and blame load in pages or with
  a size guard. There is no incremental status and no watcher.
- **Accessibility on Windows and Linux** depends on the toolkit (4.17).
- **Unsigned packages.** Installers are not signed or notarised.
