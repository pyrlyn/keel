package keel.git

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.readText

/** An operation that can stop half-way and wait for the user. */
enum class OperationKind(
    val label: String,
    val verb: String,
    val canSkip: Boolean,
    /** What "ours" and "theirs" mean here, because the bare words are easy to mix up. */
    val oursMeaning: String,
    val theirsMeaning: String,
) {
    Merge("Merge", "merge", false, "your current branch", "the branch being merged in"),
    Rebase(
        "Rebase",
        "rebase",
        true,
        "the new base, with the commits replayed so far",
        "your commit that is being replayed",
    ),
    CherryPick("Cherry-pick", "cherry-pick", true, "your current branch", "the commit being picked"),
    Revert("Revert", "revert", true, "your current branch", "the state before the reverted commit"),
}

data class OperationState(
    val kind: OperationKind,
    /** The branch being rebased, or the commit being merged, picked or reverted, when Git recorded it. */
    val subject: String?,
    /** Position in a multi-step rebase; null for single-step operations. */
    val step: Int? = null,
    val totalSteps: Int? = null,
    /** The commit message Git prepared for when the operation concludes. */
    val message: String = "",
) {
    val progress: String? get() = if (step != null && totalSteps != null) "step $step of $totalSteps" else null
}

/** The operation the repository is in the middle of, read from Git's own state files; null when idle. */
suspend fun Repository.operationState(): OperationState? {
    val dir = gitDir()
    val interactive = dir.resolve(REBASE_MERGE_DIR)
    val applying = dir.resolve(REBASE_APPLY_DIR)
    return when {
        interactive.isDirectory() -> {
            rebaseState(interactive, "msgnum", "end")
        }

        applying.isDirectory() -> {
            rebaseState(applying, "next", "last")
        }

        else -> {
            SINGLE_STEP.firstNotNullOfOrNull { (ref, kind) ->
                // Asked through Git, not the file system: a ref backend other than files keeps these elsewhere.
                resolve(
                    ref,
                )?.let { OperationState(kind, subject = it, message = preparedMessage(dir.resolve(MERGE_MSG))) }
            }
        }
    }
}

private fun rebaseState(
    dir: Path,
    stepFile: String,
    totalFile: String,
): OperationState =
    OperationState(
        kind = OperationKind.Rebase,
        subject = readTrimmed(dir.resolve("head-name"))?.removePrefix("refs/heads/"),
        step = readTrimmed(dir.resolve(stepFile))?.toIntOrNull(),
        totalSteps = readTrimmed(dir.resolve(totalFile))?.toIntOrNull(),
        message = preparedMessage(dir.resolve("message")),
    )

/** A prepared message such as `MERGE_MSG`, without the comment lines Git adds for the editor. */
private fun preparedMessage(file: Path): String =
    readTrimmed(file)
        ?.lineSequence()
        ?.filterNot { it.startsWith('#') }
        ?.joinToString("\n")
        ?.trim()
        .orEmpty()

private fun readTrimmed(file: Path): String? =
    if (Files.isRegularFile(file)) runCatching { file.readText().trim() }.getOrNull() else null

private const val MERGE_MSG = "MERGE_MSG"
private const val REBASE_MERGE_DIR = "rebase-merge"
private const val REBASE_APPLY_DIR = "rebase-apply"
private val SINGLE_STEP =
    listOf(
        "MERGE_HEAD" to OperationKind.Merge,
        "CHERRY_PICK_HEAD" to OperationKind.CherryPick,
        "REVERT_HEAD" to OperationKind.Revert,
    )

/** What starting a merge of some ref would do, computed without touching the working tree or index. */
data class MergePreview(
    val incoming: List<Commit>,
    /** The ref is already contained in the current branch: there is nothing to merge. */
    val upToDate: Boolean,
    /** The current branch can simply move forward; no merge commit is needed. */
    val fastForward: Boolean,
    /** Paths expected to conflict. Empty means a clean merge is expected. */
    val conflicts: List<String>,
)

/** What rebasing the current branch onto some ref would do. Conflicts cannot be predicted for a rebase. */
data class RebasePreview(
    /** Your commits that would be replayed on the new base, newest first. */
    val replayed: List<Commit>,
    val upToDate: Boolean,
)

suspend fun Repository.mergePreview(ref: String): MergePreview {
    val upToDate = isAncestor(ref, HEAD)
    val fastForward = !upToDate && isAncestor(HEAD, ref)
    val incoming = if (upToDate) emptyList() else commitsBetween(HEAD, ref)
    val conflicts = if (upToDate || fastForward) emptyList() else predictedConflicts(ref)
    return MergePreview(incoming, upToDate, fastForward, conflicts)
}

suspend fun Repository.rebasePreview(newBase: String): RebasePreview {
    val replayed = commitsBetween(newBase, HEAD)
    return RebasePreview(replayed, upToDate = isAncestor(newBase, HEAD))
}

private suspend fun Repository.isAncestor(
    ancestor: String,
    descendant: String,
): Boolean = run(listOf("merge-base", "--is-ancestor", ancestor, descendant), Repository.READ_ONLY).ok

/** Runs the merge in memory; exit code 1 means conflicts, and the conflicted paths follow the tree id. */
private suspend fun Repository.predictedConflicts(ref: String): List<String> {
    val result =
        run(
            listOf("merge-tree", "--write-tree", "--name-only", "--no-messages", "-z", HEAD, ref),
            Repository.READ_ONLY,
        )
    if (result.exitCode != Git.EXIT_DIFFERENCES) return emptyList()
    return result.stdout
        .split('\u0000')
        .drop(1)
        .filter { it.isNotEmpty() }
}

/** Starts a merge of [ref] into the current branch. A conflict throws with [GitErrorKind.Conflict]. */
suspend fun Repository.merge(
    ref: String,
    noFastForward: Boolean = false,
) {
    val mode = if (noFastForward) listOf("--no-ff") else emptyList()
    exec(listOf("merge", "--no-edit") + mode + listOf(Repository.END_OF_OPTIONS, ref), RunOptions(env = NO_EDITOR))
}

/** Replays the current branch's commits on top of [newBase]. */
suspend fun Repository.rebase(newBase: String) {
    exec(listOf("rebase", Repository.END_OF_OPTIONS, newBase), RunOptions(env = NO_EDITOR))
}

/**
 * Concludes the current step once every conflict is resolved.
 *
 * [message] replaces the prepared commit message of a merge; the other operations keep theirs.
 */
suspend fun Repository.continueOperation(
    state: OperationState,
    message: String? = null,
) {
    when (state.kind) {
        OperationKind.Merge -> {
            if (message.isNullOrBlank()) {
                exec(listOf("commit", "--no-edit"), RunOptions(env = NO_EDITOR))
            } else {
                exec(listOf("commit", "--file=-", "--cleanup=strip"), RunOptions(stdin = message))
            }
        }

        else -> {
            exec(listOf(state.kind.verb, "--continue"), RunOptions(env = NO_EDITOR))
        }
    }
}

/** Drops the commit the operation stopped on and goes on with the next one. */
suspend fun Repository.skipOperation(state: OperationState) {
    require(state.kind.canSkip) { "${state.kind.label} has no step to skip" }
    exec(listOf(state.kind.verb, "--skip"), RunOptions(env = NO_EDITOR))
}

/** Puts the repository back where it was before the operation started. Resolutions made so far are lost. */
suspend fun Repository.abortOperation(state: OperationState) {
    exec(state.kind.verb, "--abort")
}
