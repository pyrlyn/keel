package keel.git

import kotlin.text.RegexOption.MULTILINE

/**
 * Why a Git command failed, as far as its English output tells.
 *
 * The UI maps each kind to a next safe action, so an unknown failure is still shown, only without advice.
 */
enum class GitErrorKind(
    private val markers: List<String> = emptyList(),
) {
    GitMissing,
    NotARepository(listOf("not a git repository")),
    IndexLocked(listOf("index.lock", "Unable to create", "another git process seems to be running")),
    SigningFailed(listOf("gpg failed to sign", "failed to sign the data", "error: gpg", "Couldn't load public key")),
    EmptyMessage(listOf("Aborting commit due to empty commit message")),
    NothingToCommit(
        listOf(
            "nothing to commit",
            "nothing added to commit",
            "no changes added to commit",
            // Git words this as "now empty, possibly due to conflict resolution", which is not a conflict.
            "cherry-pick is now empty",
        ),
    ),
    Authentication(
        listOf(
            "Authentication failed",
            "could not read Username",
            "could not read Password",
            "terminal prompts disabled",
            "Permission denied (publickey",
            "Host key verification failed",
            "Invalid username or",
        ),
    ),
    Network(
        listOf(
            "Could not resolve host",
            "Connection refused",
            "Connection timed out",
            "Network is unreachable",
            "unable to access",
            "Could not read from remote repository",
            "does not appear to be a git repository",
        ),
    ),
    HookRejected(listOf("hook declined", "pre-receive hook", "remote rejected")),
    StaleLease(listOf("stale info")),
    NonFastForward(listOf("non-fast-forward", "fetch first", "Updates were rejected")),
    Diverged(listOf("Need to specify how to reconcile divergent branches", "Not possible to fast-forward")),
    Conflict(
        listOf(
            "CONFLICT",
            "Automatic merge failed",
            "could not apply",
            "Merge conflict",
            "after resolving the conflicts",
            "needs merge",
            "you have unmerged",
            "unmerged files",
        ),
    ),
    DirtyTree(
        listOf(
            "would be overwritten",
            "Please commit your changes or stash them",
            "cannot rebase: You have unstaged changes",
            "Please commit or stash them",
        ),
    ),
    UnmergedBranch(listOf("is not fully merged")),
    BranchCheckedOut(listOf("Cannot delete branch", "cannot delete branch", "checked out at", "used by worktree")),
    InvalidName(listOf("is not a valid branch name", "is not a valid tag name", "is not a valid ref name")),
    AlreadyExists(listOf("already exists")),
    NoUpstream(listOf("has no upstream branch", "no tracking information", "no upstream configured")),
    PathMissing(listOf("no such path", "does not exist in", "exists on disk, but not in", "did not match any file")),
    PatchFailed(listOf("patch does not apply", "patch failed", "corrupt patch")),
    ShallowLimit(listOf("shallow")),
    Corrupt(listOf("bad object", "is corrupt", "loose object", "fatal: unable to read")),
    PermissionDenied(listOf("Permission denied")),
    Unknown,
    ;

    private fun matches(text: String): Boolean = markers.any { text.contains(it, ignoreCase = true) }

    companion object {
        /** Where the `git status` text starts that a failed stash or commit prints after its own message. */
        private val statusStart =
            Regex(
                "^(On branch |HEAD detached |Not currently on any branch|(interactive )?rebase in progress)",
                MULTILINE,
            )

        /**
         * The first kind, in declaration order, with a marker in [output]; order settles overlaps.
         *
         * A trailing `git status` summary is not searched like the message before it: its file names and its
         * "no changes added to commit" line say nothing about why a stash or a merge stopped. On its own it
         * can only mean there was nothing to commit.
         */
        fun classify(output: String): GitErrorKind {
            val status = statusStart.find(output)?.range?.first ?: return firstMatch(output) ?: Unknown
            return firstMatch(output.substring(0, status))
                ?: NothingToCommit.takeIf { it.matches(output.substring(status)) }
                ?: Unknown
        }

        private fun firstMatch(text: String): GitErrorKind? = entries.firstOrNull { it.matches(text) }
    }
}

/** A failed command, already redacted, so it is safe to show, copy and keep in the activity history. */
data class GitFailure(
    val kind: GitErrorKind,
    val command: String,
    val exitCode: Int,
    val stderr: String,
)

class GitException(
    val failure: GitFailure,
    cause: Throwable? = null,
) : Exception(failure.stderr.ifBlank { "${failure.command} failed with exit code ${failure.exitCode}" }, cause) {
    val kind: GitErrorKind get() = failure.kind
}

/**
 * Removes credentials from text that will be shown, copied or logged.
 *
 * Git echoes remote URLs and helper output into stderr, so every message leaves this module redacted.
 */
object Redactor {
    const val MASK = "***"

    private val urlCredentials = Regex("""([a-zA-Z][a-zA-Z0-9+.-]*://)[^/@\s]+@""")
    private val knownTokens =
        Regex("""\b(gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|glpat-[A-Za-z0-9_-]{20,})""")
    private val bearer = Regex("""(?i)\b(bearer|basic)\s+[A-Za-z0-9._~+/=-]{8,}""")
    private val keyValue = Regex("""(?i)\b(password|passwd|token|secret|authorization)\s*[=:]\s*\S+""")
    private val privateKey =
        Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*?(-----END [A-Z ]*PRIVATE KEY-----|\z)""")

    fun redact(text: String): String =
        text
            .replace(privateKey, MASK)
            .replace(urlCredentials) { it.groupValues[1] + MASK + "@" }
            .replace(knownTokens, MASK)
            .replace(bearer) { it.groupValues[1] + " " + MASK }
            .replace(keyValue) { it.groupValues[1] + "=" + MASK }
}
