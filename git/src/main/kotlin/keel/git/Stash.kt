package keel.git

import java.time.OffsetDateTime

data class Stash(
    /** Position in the stash list: 0 is the newest. */
    val index: Int,
    val hash: String,
    val message: String,
    /** The branch the stash was made on, when Git recorded one. */
    val branch: String?,
    val date: OffsetDateTime,
) {
    val ref: String get() = "stash@{$index}"
}

data class StashRequest(
    val message: String = "",
    val includeUntracked: Boolean = false,
    /** Also stashes ignored files (build output, caches). Rare enough that the UI confirms it. */
    val includeIgnored: Boolean = false,
)

suspend fun Repository.stashes(): List<Stash> =
    StashParser.parse(query("stash", "list", "--format=${StashParser.FORMAT}"))

/** Saves the current changes and cleans the working tree. */
suspend fun Repository.stashPush(request: StashRequest = StashRequest()) {
    val args =
        buildList {
            add("stash")
            add("push")
            if (request.includeIgnored) {
                add("--all")
            } else if (request.includeUntracked) {
                add("--include-untracked")
            }
            if (request.message.isNotBlank()) addAll(listOf("--message", request.message.trim()))
        }
    exec(args)
}

/** Applies a stash and keeps it in the list. */
suspend fun Repository.stashApply(stash: Stash) {
    exec("stash", "apply", stash.ref)
}

/** Applies a stash and drops it; Git keeps the stash when the apply stops on a conflict. */
suspend fun Repository.stashPop(stash: Stash) {
    exec("stash", "pop", stash.ref)
}

suspend fun Repository.stashDrop(stash: Stash) {
    exec("stash", "drop", stash.ref)
}

/** Creates [branch] at the commit the stash was made on, applies the stash there and drops it. */
suspend fun Repository.stashBranch(
    stash: Stash,
    branch: String,
) {
    exec("stash", "branch", branch, stash.ref)
}

/** The files a stash holds, untracked ones included. */
suspend fun Repository.stashFiles(stash: Stash): List<ChangedFile> =
    NameStatusParser.parse(
        query("stash", "show", "--include-untracked", "--name-status", "-z", "--find-renames", stash.ref),
    )

/**
 * Undoes a stash apply or pop that stopped on conflicts: the index and the files the stash touched go
 * back to HEAD, other uncommitted files are kept, and the stash itself is still in the list.
 */
suspend fun Repository.abortStashApply() {
    exec("reset", "--merge")
}

internal object StashParser {
    private const val FIELD_COUNT = 4
    const val FORMAT = "%gd%x00%H%x00%cI%x00%gs"
    private val selector = Regex("""stash@\{(\d+)}""")

    // `git stash` writes "WIP on <branch>: <hash> <subject>" or "On <branch>: <message>".
    private val automatic = Regex("""^WIP on ([^:]+): (.*)$""")
    private val named = Regex("""^On ([^:]+): (.*)$""")
    private const val NO_BRANCH = "(no branch)"

    fun parse(output: String): List<Stash> =
        output
            .lineSequence()
            .mapNotNull { line ->
                val fields = line.split('\u0000', limit = FIELD_COUNT)
                if (fields.size < FIELD_COUNT) return@mapNotNull null
                val index =
                    selector
                        .find(fields[0])
                        ?.groupValues
                        ?.get(1)
                        ?.toInt() ?: return@mapNotNull null
                val match = automatic.find(fields[3]) ?: named.find(fields[3])
                Stash(
                    index = index,
                    hash = fields[1],
                    message = match?.groupValues?.get(2) ?: fields[3],
                    branch = match?.groupValues?.get(1)?.takeIf { it != NO_BRANCH },
                    date = OffsetDateTime.parse(fields[2]),
                )
            }.toList()
}
