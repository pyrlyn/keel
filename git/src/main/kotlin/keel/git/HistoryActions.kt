package keel.git

suspend fun Repository.reset(
    hash: String,
    mode: ResetMode,
) {
    exec("reset", mode.flag, Repository.END_OF_OPTIONS, hash)
}

/** Checks out [hash] itself, which detaches HEAD. */
suspend fun Repository.checkoutDetached(hash: String) {
    exec("switch", "--detach", Repository.END_OF_OPTIONS, hash)
}

/** Creates a commit that undoes [commit]. A merge is reverted against its first parent. */
suspend fun Repository.revert(commit: Commit) {
    val mainline = if (commit.isMerge) listOf("--mainline", FIRST_PARENT) else emptyList()
    exec(listOf("revert", "--no-edit") + mainline + listOf(Repository.END_OF_OPTIONS, commit.hash))
}

/** Applies [commit] on top of the current branch. A merge is picked against its first parent. */
suspend fun Repository.cherryPick(commit: Commit) {
    val mainline = if (commit.isMerge) listOf("--mainline", FIRST_PARENT) else emptyList()
    exec(listOf("cherry-pick") + mainline + listOf(Repository.END_OF_OPTIONS, commit.hash))
}

/** The three reset modes, each with the explanation the confirmation dialog shows. */
enum class ResetMode(
    val flag: String,
    val title: String,
    val explanation: String,
    val destructive: Boolean,
) {
    Soft(
        "--soft",
        "Soft",
        "Moves the branch to this commit. Your files and the staged changes stay as they are; " +
            "the undone commits become staged changes.",
        false,
    ),
    Mixed(
        "--mixed",
        "Mixed",
        "Moves the branch to this commit and clears the staging area. Your files stay as they are; " +
            "the undone commits become unstaged changes.",
        false,
    ),
    Hard(
        "--hard",
        "Hard",
        "Moves the branch to this commit and makes your files match it. " +
            "Uncommitted changes to tracked files are lost and cannot be recovered.",
        true,
    ),
}

private const val FIRST_PARENT = "1"
