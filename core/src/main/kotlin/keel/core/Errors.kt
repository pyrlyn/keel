package keel.core

import keel.git.GitErrorKind
import keel.git.GitException
import keel.git.GitFailure
import keel.git.Redactor
import java.io.IOException

/**
 * A failure in the words shown to the user: what happened, the next safe action, and the technical
 * detail kept out of sight until asked for.
 */
data class UserError(
    val kind: GitErrorKind,
    val title: String,
    val advice: String,
    val detail: String = "",
)

/** Data a screen loads: every such screen must be able to show all three cases. */
sealed interface Loadable<out T> {
    data object Loading : Loadable<Nothing>

    data class Ready<T>(
        val value: T,
    ) : Loadable<T>

    data class Failed(
        val error: UserError,
    ) : Loadable<Nothing>

    val valueOrNull: T? get() = (this as? Ready<T>)?.value
}

/** Runs [block] and turns a Git or file failure into [Loadable.Failed] instead of an exception. */
suspend fun <T> loadable(block: suspend () -> T): Loadable<T> =
    try {
        Loadable.Ready(block())
    } catch (e: GitException) {
        Loadable.Failed(e.toUserError())
    } catch (e: IOException) {
        Loadable.Failed(e.toUserError())
    }

fun GitException.toUserError(): UserError = ErrorAdvice.of(failure)

fun IOException.toUserError(): UserError =
    UserError(
        kind = GitErrorKind.Unknown,
        title = "A file could not be read or written",
        advice = "Check that the file exists and that you have access to it, then try again.",
        detail = Redactor.redact(message.orEmpty()),
    )

/** Maps each kind of Git failure to a title and the next safe action. */
object ErrorAdvice {
    fun of(failure: GitFailure): UserError {
        val (title, advice) = text(failure.kind)
        // The runner already redacts what Git printed; a failure built anywhere else must not be the exception.
        val detail = Redactor.redact("$ ${failure.command}\n${failure.stderr}".trim())
        return UserError(failure.kind, title, advice, detail)
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod") // One flat table: a row per kind is the readable form.
    private fun text(kind: GitErrorKind): Pair<String, String> =
        when (kind) {
            GitErrorKind.GitMissing -> {
                "Git was not found" to "Install Git or set the path to the Git binary in Settings."
            }

            GitErrorKind.NotARepository -> {
                "This folder is not a Git repository" to "Open another folder, or create a repository here."
            }

            GitErrorKind.IndexLocked -> {
                "Another Git process is using this repository" to
                    "Wait for it to finish and try again. If none is running, remove the stale index.lock file."
            }

            GitErrorKind.SigningFailed -> {
                "The commit could not be signed" to
                    "Check the signing key in Settings, or commit without signing."
            }

            GitErrorKind.EmptyMessage -> {
                "The commit message is empty" to "Write a subject line and try again."
            }

            GitErrorKind.NothingToCommit -> {
                "Nothing to commit" to "Stage at least one change first."
            }

            GitErrorKind.Authentication -> {
                "Authentication failed" to
                    "Check your credentials or SSH key for this remote, then retry. No restart is needed."
            }

            GitErrorKind.Network -> {
                "The remote could not be reached" to "Check the network connection and the remote URL, then retry."
            }

            GitErrorKind.HookRejected -> {
                "A hook rejected the operation" to "Read the hook output in the details, fix the cause and retry."
            }

            GitErrorKind.StaleLease -> {
                "The remote changed since your last fetch" to
                    "Fetch first and review the new commits before forcing again."
            }

            GitErrorKind.NonFastForward -> {
                "The remote has commits you do not have" to
                    "Fetch and pull first. Force-with-lease would overwrite the remote commits."
            }

            GitErrorKind.Diverged -> {
                "Your branch and its upstream have diverged" to
                    "Choose merge or rebase for this pull, or open History to compare both sides."
            }

            GitErrorKind.Conflict -> {
                "Conflicts need to be resolved" to
                    "The repository is mid-operation. Open the resolver to continue, or abort."
            }

            GitErrorKind.DirtyTree -> {
                "Local changes are in the way" to "Commit or stash your changes, then try again."
            }

            GitErrorKind.UnmergedBranch -> {
                "The branch is not fully merged" to
                    "Deleting it would lose commits. Merge it first, or confirm a forced delete."
            }

            GitErrorKind.BranchCheckedOut -> {
                "The branch is checked out" to "Switch to another branch before deleting or changing this one."
            }

            GitErrorKind.InvalidName -> {
                "That name is not valid" to "Use a name without spaces, \"..\", or characters Git reserves."
            }

            GitErrorKind.AlreadyExists -> {
                "That name is already taken" to "Choose a different name."
            }

            GitErrorKind.NoUpstream -> {
                "The branch has no upstream" to "Set an upstream, or push with \"Set upstream\" enabled."
            }

            GitErrorKind.PathMissing -> {
                "The path was not found" to "It may not exist in this revision. Pick another file or revision."
            }

            GitErrorKind.PatchFailed -> {
                "The selected lines could not be applied" to
                    "The file changed since the diff was shown. Refresh and select the lines again."
            }

            GitErrorKind.ShallowLimit -> {
                "This clone is shallow" to "History beyond the shallow boundary is not available locally."
            }

            GitErrorKind.Corrupt -> {
                "The repository has damaged objects" to "Run \"git fsck\" in a terminal to inspect the damage."
            }

            GitErrorKind.PermissionDenied -> {
                "Permission denied" to "Check that you can read and write this folder."
            }

            GitErrorKind.Unknown -> {
                "Git reported an error" to "See the details for Git's own message."
            }
        }
}
