package keel.git

import java.nio.file.Files

/** Stages [paths] as they are in the working tree, deletions included. */
suspend fun Repository.stage(paths: List<String>) {
    if (paths.isEmpty()) return
    exec(listOf("add", "--all", Repository.PATH_SEPARATOR) + paths.map(Repository::literal))
}

suspend fun Repository.stageAll() {
    exec("add", "--all")
}

/** Takes [changes] out of the index and leaves the working tree as it is. */
suspend fun Repository.unstage(changes: List<FileChange>) {
    // A staged rename occupies two index entries; restoring only the new path would leave a deletion staged.
    val paths = changes.flatMap { listOfNotNull(it.path, it.originalPath) }.distinct()
    if (paths.isEmpty()) return
    if (resolve(HEAD) == null) {
        // Before the first commit there is no HEAD to restore from.
        exec(
            listOf("rm", "--cached", "-r", "--quiet", Repository.PATH_SEPARATOR) +
                paths.map(Repository::literal),
        )
    } else {
        exec(
            listOf("restore", "--staged", Repository.PATH_SEPARATOR) +
                paths.map(Repository::literal),
        )
    }
}

/**
 * Throws away working-tree changes. Nothing here can be recovered from Git, so callers confirm first.
 *
 * Tracked files go back to their index content; untracked files are deleted.
 */
suspend fun Repository.discard(changes: List<FileChange>) {
    val untracked = changes.filter { it.area == ChangeArea.Untracked }.map { it.path }
    val tracked = changes.filter { it.area == ChangeArea.Unstaged }.map { it.path }
    if (tracked.isNotEmpty()) {
        exec(
            listOf("restore", "--worktree", Repository.PATH_SEPARATOR) +
                tracked.map(Repository::literal),
        )
    }
    if (untracked.isNotEmpty()) {
        exec(
            listOf("clean", "--force", "--quiet", Repository.PATH_SEPARATOR) +
                untracked.map(Repository::literal),
        )
    }
}

/** Applies a patch built by [PatchBuilder] for the same [use]. */
suspend fun Repository.applyPatch(
    patch: String,
    use: PatchUse,
) {
    val args =
        buildList {
            add("apply")
            if (use != PatchUse.Discard) add("--cached")
            if (use.reverse) add("--reverse")
            // The patch carries the file's own whitespace; warnings about it would only be noise here.
            add("--whitespace=nowarn")
            add("-")
        }
    exec(args, RunOptions(stdin = patch))
}

/** Stages, unstages or discards one hunk, or only [selected] lines of it. */
suspend fun Repository.applyHunk(
    file: FileDiff,
    hunk: Hunk,
    selected: Set<Int>?,
    use: PatchUse,
) {
    PatchBuilder.build(file, hunk, selected, use)?.let { applyPatch(it, use) }
}

/** The text of a working-tree file, or null when it is missing or not readable as text. */
fun Repository.readWorktreeFile(path: String): String? =
    runCatching { Files.readString(root.resolve(path)) }.getOrNull()

internal const val HEAD = "HEAD"
