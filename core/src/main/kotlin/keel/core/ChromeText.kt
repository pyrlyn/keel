package keel.core

import keel.git.BranchState
import keel.git.ChangeArea
import keel.git.OperationState
import keel.git.RepoStatus
import java.time.Instant

/** The words of the window chrome: branch, sync state and the operation in progress. */
object ChromeText {
    const val NO_UPSTREAM = "No upstream"
    const val UP_TO_DATE = "Up to date"
    const val NEVER_FETCHED = "Never fetched"
    const val UNRESOLVED = "Unresolved conflicts"
    private const val SHORT_HASH = 7

    fun branch(state: BranchState): String {
        val name = state.name
        return when {
            name == null -> "Detached at ${state.commit.orEmpty().take(SHORT_HASH)}"
            state.unborn -> "$name (no commits yet)"
            else -> name
        }
    }

    /** Ahead and behind in words, so the sync state never depends on arrows or colour. */
    fun sync(state: BranchState): String {
        val ahead = state.ahead
        val behind = state.behind
        return when {
            state.upstream == null || ahead == null || behind == null -> NO_UPSTREAM
            ahead == 0 && behind == 0 -> UP_TO_DATE
            behind == 0 -> "$ahead ahead"
            ahead == 0 -> "$behind behind"
            else -> "$ahead ahead, $behind behind"
        }
    }

    fun fetched(
        at: Instant?,
        now: Instant = Instant.now(),
    ): String = if (at == null) NEVER_FETCHED else "Fetched ${TimeText.relative(at, now)}"

    fun operationTitle(state: OperationState): String = "${state.kind.label} in progress"

    fun operationMessage(
        state: OperationState,
        status: RepoStatus?,
    ): String =
        listOfNotNull(
            state.subject?.let { "Of $it" },
            state.progress,
            status?.let { conflicts(it) },
        ).joinToString(", ")

    /** "2 files with conflicts", or null when there are none. */
    fun conflicts(status: RepoStatus): String? {
        val count = status.changes.count { it.area == ChangeArea.Conflicted }
        return when (count) {
            0 -> null
            1 -> "1 file with conflicts"
            else -> "$count files with conflicts"
        }
    }
}
