package keel.git

import java.time.OffsetDateTime

data class Branch(
    /** `main` for a local branch, `origin/main` for a remote-tracking one. */
    val name: String,
    val fullRef: String,
    val remote: Boolean,
    val current: Boolean,
    val commit: String,
    val upstream: String?,
    /** True when the configured upstream no longer exists on the remote. */
    val upstreamGone: Boolean,
    val ahead: Int?,
    val behind: Int?,
    val lastCommitDate: OffsetDateTime?,
    val lastCommitSubject: String,
) {
    /** For `origin/feature/x`: `origin`. Null for local branches. */
    val remoteName: String? get() = if (remote) name.substringBefore('/') else null

    /** For `origin/feature/x`: `feature/x`. */
    val shortName: String get() = if (remote) name.substringAfter('/') else name

    /** "2 ahead, 1 behind", "up to date", or null without an upstream. */
    val divergence: String?
        get() {
            val a = ahead ?: return null
            val b = behind ?: return null
            if (a == 0 && b == 0) return "up to date"
            return listOfNotNull("$a ahead".takeIf { a > 0 }, "$b behind".takeIf { b > 0 }).joinToString(", ")
        }
}

/** Local and remote-tracking branches. `origin/HEAD` style symbolic refs are left out. */
suspend fun Repository.branches(): List<Branch> =
    BranchParser.parse(query("for-each-ref", "--format=${BranchParser.FORMAT}", "refs/heads", "refs/remotes"))

/** Names of local branches whose tip is already contained in the current branch. */
suspend fun Repository.mergedBranches(): Set<String> =
    query("for-each-ref", "--merged", HEAD, "--format=%(refname:short)", "refs/heads")
        .lineSequence()
        .filter { it.isNotBlank() }
        .toSet()

/** Git's own verdict on a branch name, or null when it is legal. */
suspend fun Repository.branchNameError(name: String): String? {
    if (name.isBlank()) return "Enter a branch name."
    // `check-ref-format --branch` expands `@{-1}` style shorthands instead of rejecting them.
    if (name.contains(REFLOG_SHORTHAND)) return "\"$name\" is not a valid branch name."
    val result = run(listOf("check-ref-format", "--branch", name), Repository.READ_ONLY)
    return if (result.ok) null else "\"$name\" is not a valid branch name."
}

suspend fun Repository.createBranch(
    name: String,
    startPoint: String? = null,
    checkout: Boolean = true,
) {
    val start = listOfNotNull(startPoint)
    if (checkout) {
        exec(listOf("switch", "--create", name) + start)
    } else {
        exec(listOf("branch", Repository.END_OF_OPTIONS, name) + start)
    }
}

/** Creates a local branch that tracks [remoteBranch] (e.g. `origin/feature`) and switches to it. */
suspend fun Repository.checkoutTracking(
    remoteBranch: String,
    localName: String,
) {
    exec("switch", "--create", localName, "--track", remoteBranch)
}

/** Switches branch. Uncommitted changes come along when they do not collide; otherwise Git refuses. */
suspend fun Repository.checkout(branch: String) {
    exec("switch", Repository.END_OF_OPTIONS, branch)
}

suspend fun Repository.renameBranch(
    oldName: String,
    newName: String,
) {
    exec("branch", "--move", Repository.END_OF_OPTIONS, oldName, newName)
}

/** Deletes a local branch. [force] is needed for a branch that is not merged, after the user confirmed. */
suspend fun Repository.deleteBranch(
    name: String,
    force: Boolean = false,
) {
    exec("branch", if (force) "-D" else "-d", Repository.END_OF_OPTIONS, name)
}

suspend fun Repository.deleteRemoteBranch(
    remote: String,
    branch: String,
) {
    exec("push", remote, "--delete", Repository.END_OF_OPTIONS, "refs/heads/$branch")
}

suspend fun Repository.setUpstream(
    branch: String,
    upstream: String,
) {
    exec("branch", "--set-upstream-to=$upstream", Repository.END_OF_OPTIONS, branch)
}

suspend fun Repository.unsetUpstream(branch: String) {
    exec("branch", "--unset-upstream", Repository.END_OF_OPTIONS, branch)
}

private const val REFLOG_SHORTHAND = "@{"

internal object BranchParser {
    private const val FIELD = "%00"
    private const val FIELD_COUNT = 9
    private const val REMOTE_PREFIX = "refs/remotes/"
    private const val GONE = "gone"
    private val ahead = Regex("""ahead (\d+)""")
    private val behind = Regex("""behind (\d+)""")

    val FORMAT =
        listOf(
            "%(refname)",
            "%(refname:short)",
            "%(objectname)",
            "%(HEAD)",
            "%(upstream:short)",
            "%(upstream:track)",
            "%(committerdate:iso-strict)",
            "%(symref)",
            "%(contents:subject)",
        ).joinToString(FIELD)

    fun parse(output: String): List<Branch> =
        output
            .lineSequence()
            .mapNotNull { line ->
                val fields = line.split('\u0000', limit = FIELD_COUNT)
                if (fields.size < FIELD_COUNT) return@mapNotNull null
                val symbolicTarget = fields[7]
                // A symbolic ref such as refs/remotes/origin/HEAD is a pointer, not a branch.
                if (symbolicTarget.isNotEmpty()) return@mapNotNull null
                val upstream = fields[4].takeIf { it.isNotEmpty() }
                val track = fields[5]
                val gone = track.contains(GONE)
                val tracked = upstream != null && !gone
                Branch(
                    name = fields[1],
                    fullRef = fields[0],
                    remote = fields[0].startsWith(REMOTE_PREFIX),
                    current = fields[3] == "*",
                    commit = fields[2],
                    upstream = upstream,
                    upstreamGone = gone,
                    ahead =
                        if (tracked) {
                            ahead
                                .find(track)
                                ?.groupValues
                                ?.get(1)
                                ?.toInt() ?: 0
                        } else {
                            null
                        },
                    behind =
                        if (tracked) {
                            behind
                                .find(track)
                                ?.groupValues
                                ?.get(1)
                                ?.toInt() ?: 0
                        } else {
                            null
                        },
                    lastCommitDate = fields[6].takeIf { it.isNotEmpty() }?.let(OffsetDateTime::parse),
                    lastCommitSubject = fields[8],
                )
            }.toList()
}
