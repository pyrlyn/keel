package keel.core

import keel.git.GitErrorKind
import keel.git.GitException
import keel.git.OperationKind
import keel.git.OperationState
import keel.git.RepoStatus
import keel.git.Repository
import keel.git.operationState
import keel.git.status
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** The entries of the workspace navigation. */
enum class Section(
    val label: String,
    val action: KeyAction? = null,
) {
    Changes("Changes", KeyAction.ShowChanges),
    History("History", KeyAction.ShowHistory),
    Branches("Branches", KeyAction.ShowBranches),
    Stash("Stash"),
    Remotes("Remotes"),
    Tags("Tags"),
    Settings("Settings", KeyAction.OpenSettings),
}

/**
 * What the workspace body shows. Screens ask for another one through [Workspace.navigate], which is how
 * "open this commit in History" or "blame this file" cross from one screen to another.
 */
sealed interface Destination {
    /** The navigation entry to mark as current; null for views reached only from other screens. */
    val section: Section?

    data object Changes : Destination {
        override val section = Section.Changes
    }

    data class History(
        val commit: String? = null,
        val path: String? = null,
    ) : Destination {
        override val section = Section.History
    }

    data object Branches : Destination {
        override val section = Section.Branches
    }

    data object Stash : Destination {
        override val section = Section.Stash
    }

    data object Remotes : Destination {
        override val section = Section.Remotes
    }

    data object Tags : Destination {
        override val section = Section.Tags
    }

    data object Settings : Destination {
        override val section = Section.Settings
    }

    /** Merge or rebase: the setup form, or the resolver while an operation is in progress. */
    data class Operation(
        val kind: OperationKind = OperationKind.Merge,
        val ref: String? = null,
    ) : Destination {
        override val section: Section? = null
    }

    data class Blame(
        val path: String,
        val revision: String = "HEAD",
    ) : Destination {
        override val section: Section? = null
    }

    companion object {
        fun of(section: Section): Destination =
            when (section) {
                Section.Changes -> Changes
                Section.History -> History()
                Section.Branches -> Branches
                Section.Stash -> Stash
                Section.Remotes -> Remotes
                Section.Tags -> Tags
                Section.Settings -> Settings
            }
    }
}

/**
 * How one user-visible operation is reported.
 *
 * [success] is the toast shown when it worked (none when null: most edits are their own feedback).
 * [progress] shows a progress toast with Cancel while it runs. [retry] must be false when running the
 * same operation twice would not be safe. [actions] adds buttons to the error toast.
 */
data class Task(
    val title: String,
    val success: String? = null,
    val progress: Boolean = false,
    val retry: Boolean = true,
    val actions: (UserError) -> List<NoticeAction> = { emptyList() },
)

/**
 * One open repository: its live status, the operation in progress, where the user is, and the one way
 * every screen runs Git operations so failures are always reported the same way.
 */
class Workspace(
    val repository: Repository,
    val app: AppContext,
    parent: CoroutineScope = app.scope,
) {
    /** Distinguishes two windows on the same repository. */
    val id: Long = IDS.incrementAndGet()
    val scope: CoroutineScope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    val notifier: Notifier get() = app.notifier

    private val statusState = MutableStateFlow<Loadable<RepoStatus>>(Loadable.Loading)
    private val operationFlow = MutableStateFlow<OperationState?>(null)
    private val destinationState = MutableStateFlow<Destination>(Destination.Changes)
    private val generationState = MutableStateFlow(0)
    private val busyState = MutableStateFlow<String?>(null)
    private val mutex = Mutex()

    val status: StateFlow<Loadable<RepoStatus>> = statusState.asStateFlow()

    /** The merge, rebase, cherry-pick or revert the repository is in the middle of, if any. */
    val operation: StateFlow<OperationState?> = operationFlow.asStateFlow()
    val destination: StateFlow<Destination> = destinationState.asStateFlow()

    /** Grows after every refresh; screens reload their own data when it changes. */
    val generation: StateFlow<Int> = generationState.asStateFlow()

    /** The title of the operation running now, for the sync indicator and for disabling buttons. */
    val busy: StateFlow<String?> = busyState.asStateFlow()

    fun navigate(destination: Destination) {
        destinationState.value = destination
    }

    /**
     * Re-reads status and the in-progress operation.
     *
     * The previous status stays visible while the new one loads, so a refresh never blanks the file list
     * or moves the user's focus.
     */
    suspend fun refresh() {
        statusState.value = loadable { repository.status() }
        operationFlow.value =
            try {
                repository.operationState()
            } catch (_: GitException) {
                // The status error above is already on screen; a second report would say the same thing.
                null
            }
        generationState.update { it + 1 }
    }

    fun refreshAsync(): Job = scope.launch { refresh() }

    /** Starts [block] as a reported operation and returns at once. */
    fun perform(
        title: String,
        success: String? = null,
        block: suspend (report: (String) -> Unit) -> Unit,
    ): Job = perform(Task(title, success), block)

    fun perform(
        task: Task,
        block: suspend (report: (String) -> Unit) -> Unit,
    ): Job = scope.launch { attempt(task, block) }

    /**
     * Runs [block], reports the outcome, refreshes, and tells whether it worked.
     *
     * Operations on one repository run one at a time, so do not call this from inside another [attempt].
     * [block] gets a callback for progress lines (Git's own, during transfers).
     */
    suspend fun attempt(
        task: Task,
        block: suspend (report: (String) -> Unit) -> Unit,
    ): Boolean =
        mutex.withLock {
            val job = currentCoroutineContext()[Job]
            val progressId = if (task.progress) notifier.begin(task.title) { job?.cancel() } else null
            busyState.value = task.title
            try {
                block { line -> progressId?.let { notifier.progress(it, line) } }
                succeeded(task, progressId)
                true
            } catch (e: GitException) {
                failed(task, progressId, e.toUserError(), block)
                false
            } catch (e: IOException) {
                failed(task, progressId, e.toUserError(), block)
                false
            } catch (e: CancellationException) {
                cancelled(task, progressId)
                throw e
            } finally {
                busyState.value = null
                // A cancelled or failed operation changed the repository too, so the refresh must still run.
                withContext(NonCancellable) { refresh() }
            }
        }

    fun close() {
        scope.cancel()
    }

    private fun succeeded(
        task: Task,
        progressId: Long?,
    ) {
        val title = task.success ?: "${task.title} finished"
        when {
            progressId != null -> notifier.finish(progressId, Notice(progressId, Severity.Success, title))
            task.success != null -> notifier.success(title)
        }
    }

    private fun failed(
        task: Task,
        progressId: Long?,
        error: UserError,
        block: suspend (report: (String) -> Unit) -> Unit,
    ) {
        val actions =
            buildList {
                if (task.retry) add(NoticeAction(RETRY) { perform(task, block) })
                addAll(standardActions(error))
                addAll(task.actions(error))
            }
        val title = "${task.title} failed: ${error.title}"
        if (progressId == null) {
            notifier.post(Severity.Error, title, error.advice, error.detail, actions)
        } else {
            val outcome = Notice(progressId, Severity.Error, title, error.advice, error.detail, actions)
            notifier.finish(progressId, outcome)
        }
    }

    private fun standardActions(error: UserError): List<NoticeAction> =
        when (error.kind) {
            GitErrorKind.Conflict -> {
                listOf(NoticeAction(OPEN_RESOLVER) { navigate(Destination.Operation()) })
            }

            GitErrorKind.GitMissing, GitErrorKind.SigningFailed -> {
                listOf(NoticeAction(OPEN_SETTINGS) { navigate(Destination.Settings) })
            }

            else -> {
                emptyList()
            }
        }

    private fun cancelled(
        task: Task,
        progressId: Long?,
    ) {
        if (progressId == null) return
        val outcome = Notice(progressId, Severity.Warning, "${task.title} cancelled", CANCEL_NOTE)
        notifier.finish(progressId, outcome)
    }

    companion object {
        const val RETRY = "Retry"
        const val OPEN_RESOLVER = "Open resolver"
        const val OPEN_SETTINGS = "Open Settings"

        /** Cancelling stops the local Git process; whatever already reached the remote cannot be recalled. */
        const val CANCEL_NOTE =
            "The local Git process was stopped. If data already reached the remote, the operation may still " +
                "complete there; fetch to see the remote state."
        private val IDS = AtomicLong()
    }
}
