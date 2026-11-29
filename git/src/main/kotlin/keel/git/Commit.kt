package keel.git

import java.nio.file.Files
import kotlin.io.path.isExecutable

data class CoAuthor(
    val name: String,
    val email: String,
) {
    val trailer: String get() = "Co-authored-by: $name <$email>"
}

/** Everything the composer can ask of `git commit`. The dangerous switches default to off. */
data class CommitRequest(
    val subject: String,
    val body: String = "",
    val amend: Boolean = false,
    val coAuthors: List<CoAuthor> = emptyList(),
    /** Null follows the user's `commit.gpgsign`; true or false overrides it for this commit. */
    val sign: Boolean? = null,
    /** An author date in any format Git accepts; null keeps "now". */
    val date: String? = null,
    val allowEmpty: Boolean = false,
    val skipHooks: Boolean = false,
) {
    /** The message as Git will record it: subject, blank line, body, blank line, trailers. */
    val message: String
        get() =
            listOf(subject.trim(), body.trim(), coAuthors.joinToString("\n") { it.trailer })
                .filter { it.isNotEmpty() }
                .joinToString("\n\n")
}

/** The commit HEAD points at, with what the composer needs to decide whether amending is safe. */
data class HeadCommit(
    val hash: String,
    val subject: String,
    val body: String,
    /** True when a remote-tracking branch already contains this commit: amending rewrites shared history. */
    val published: Boolean,
)

/** Records the staged changes. Throws [GitException] with the hook, signing or lock failure. */
suspend fun Repository.commit(request: CommitRequest): String {
    val args =
        buildList {
            add("commit")
            add("--file=-")
            // The message is exactly what the user typed; "#" lines are text, not comments.
            add("--cleanup=whitespace")
            if (request.amend) add("--amend")
            if (request.allowEmpty) add("--allow-empty")
            if (request.skipHooks) add("--no-verify")
            when (request.sign) {
                true -> add("--gpg-sign")
                false -> add("--no-gpg-sign")
                null -> Unit
            }
            request.date?.takeIf { it.isNotBlank() }?.let { add("--date=$it") }
        }
    try {
        exec(args, RunOptions(stdin = request.message))
    } catch (e: GitException) {
        throw e.asHookFailureIf(request.skipHooks.not() && e.kind == GitErrorKind.Unknown && hasCommitHooks())
    }
    return query("rev-parse", HEAD).trim()
}

private fun GitException.asHookFailureIf(condition: Boolean): GitException =
    if (condition) GitException(failure.copy(kind = GitErrorKind.HookRejected), this) else this

/** True when a hook that can veto a commit is installed; Git has no "this was a hook" exit code. */
private suspend fun Repository.hasCommitHooks(): Boolean {
    val hooksDir = root.resolve(query("rev-parse", "--git-path", "hooks").trim())
    return COMMIT_HOOKS.any { hook ->
        val file = hooksDir.resolve(hook)
        Files.isRegularFile(file) && file.isExecutable()
    }
}

private val COMMIT_HOOKS = listOf("pre-commit", "prepare-commit-msg", "commit-msg")

/** The current HEAD commit, or null before the first commit. */
suspend fun Repository.headCommit(): HeadCommit? {
    val hash = resolve(HEAD) ?: return null
    val message = query("log", "-1", "--format=%s%x00%b", hash).trimEnd('\n').split('\u0000', limit = 2)
    val onRemote = query("for-each-ref", "--contains", hash, "--count=1", "refs/remotes").isNotBlank()
    return HeadCommit(hash, message[0], message.getOrElse(1) { "" }.trim(), onRemote)
}

/** `user.name` and `user.email` as Git resolves them here; null where unset. */
data class Identity(
    val name: String?,
    val email: String?,
) {
    val complete: Boolean get() = !name.isNullOrBlank() && !email.isNullOrBlank()
}
