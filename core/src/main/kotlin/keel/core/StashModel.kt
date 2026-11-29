package keel.core

import keel.git.ChangedFile
import keel.git.DiffTarget
import keel.git.GitErrorKind
import keel.git.GitException
import keel.git.Stash
import keel.git.StashRequest
import keel.git.branchNameError
import keel.git.stashApply
import keel.git.stashBranch
import keel.git.stashDrop
import keel.git.stashFiles
import keel.git.stashPop
import keel.git.stashPush
import keel.git.stashes
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface StashDialog {
    /** The create form: message, include untracked, include ignored. */
    data object Create : StashDialog

    /** Stashing ignored files moves build output and caches away too; rare enough to ask twice. */
    data class ConfirmIgnored(
        val request: StashRequest,
    ) : StashDialog

    /** Pop removes the stash once applied, so it is confirmed like a drop. */
    data class Pop(
        val stash: Stash,
    ) : StashDialog

    data class Drop(
        val stash: Stash,
    ) : StashDialog

    /** Asks for the name of the branch to create from the stash. */
    data class Branch(
        val stash: Stash,
    ) : StashDialog
}

/**
 * The Stash view: the list, a preview of the selected stash (its files and diff), and create, apply,
 * pop, drop and branch-from-stash.
 */
class StashModel(
    val workspace: Workspace,
) {
    /** The selected stash's changes; read-only, so it offers no staging. */
    val diff = DiffModel(workspace)

    private val repository get() = workspace.repository
    private val stashesFlow = MutableStateFlow<Loadable<List<Stash>>>(Loadable.Loading)
    private val selectedFlow = MutableStateFlow<Stash?>(null)
    private val filesFlow = MutableStateFlow<Loadable<List<ChangedFile>>>(Loadable.Loading)
    private val dialogFlow = MutableStateFlow<StashDialog?>(null)
    private val conflictFlow = MutableStateFlow<String?>(null)
    private var loading: Job? = null

    val stashes: StateFlow<Loadable<List<Stash>>> = stashesFlow.asStateFlow()
    val selected: StateFlow<Stash?> = selectedFlow.asStateFlow()

    /** The files the selected stash holds. */
    val files: StateFlow<Loadable<List<ChangedFile>>> = filesFlow.asStateFlow()
    val dialog: StateFlow<StashDialog?> = dialogFlow.asStateFlow()

    fun load(): Job {
        loading?.cancel()
        val job =
            workspace.scope.launch {
                // Create needs to know whether there is anything to stash.
                if (workspace.status.value is Loadable.Loading) workspace.refresh()
                val result = loadable { repository.stashes() }
                // A failed reload keeps the list already on screen; the error is reported once, as a notice.
                if (result is Loadable.Failed && stashesFlow.value is Loadable.Ready) {
                    workspace.notifier.error(result.error)
                    return@launch
                }
                stashesFlow.value = result
                reselect(result.valueOrNull.orEmpty())
            }
        loading = job
        return job
    }

    /** Selects a stash and loads its preview; null clears the detail pane. */
    fun select(stash: Stash?): Job {
        selectedFlow.value = stash
        if (stash == null) {
            filesFlow.value = Loadable.Ready(emptyList())
            return diff.show(null)
        }
        filesFlow.value = Loadable.Loading
        return workspace.scope.launch {
            val files = loadable { repository.stashFiles(stash) }
            // The user may have moved on while Git was answering.
            if (selectedFlow.value?.hash == stash.hash) filesFlow.value = files
            diff.show(DiffTarget.Stash(stash.ref)).join()
        }
    }

    fun next(): Boolean = move(1)

    fun previous(): Boolean = move(-1)

    /** Whether there is anything to stash; the reason is shown next to the disabled Create. */
    fun createAvailability(): Availability {
        val status = workspace.status.value.valueOrNull
        return when {
            status == null -> Availability.disabled(NO_STATUS)
            status.hasConflicts -> Availability.disabled(CONFLICTS_BLOCK_STASH)
            status.clean -> Availability.disabled(NOTHING_TO_STASH)
            else -> Availability.Enabled
        }
    }

    /**
     * The conflict banner's text, or null when the working tree has no conflicts to hand to the resolver.
     * It outlives a reload: the conflicts are in the repository, not in this screen.
     */
    fun conflictNote(): String? {
        val conflicted =
            workspace.status.value.valueOrNull
                ?.hasConflicts == true
        return when {
            !conflicted || workspace.operation.value != null -> null
            else -> conflictFlow.value?.let { "Applying $it left conflicts." } ?: CONFLICTS_IN_TREE
        }
    }

    fun openResolver() = workspace.navigate(Destination.Operation())

    /** Opens the create form, or does nothing when there is nothing to stash. */
    fun askCreate() {
        if (createAvailability().enabled) dialogFlow.value = StashDialog.Create
    }

    fun askPop(stash: Stash) {
        dialogFlow.value = StashDialog.Pop(stash)
    }

    fun askDrop(stash: Stash) {
        dialogFlow.value = StashDialog.Drop(stash)
    }

    fun askBranch(stash: Stash) {
        dialogFlow.value = StashDialog.Branch(stash)
    }

    fun dismissDialog() {
        dialogFlow.value = null
    }

    /** Creates the stash, after one more question when it would take ignored files along. */
    fun create(request: StashRequest): Job? {
        if (request.includeIgnored && dialogFlow.value !is StashDialog.ConfirmIgnored) {
            dialogFlow.value = StashDialog.ConfirmIgnored(request)
            return null
        }
        dialogFlow.value = null
        // A second run after a partial failure could stash what the first one left behind, so no Retry.
        return workspace.perform(Task("Create stash", success = "Stashed your changes", retry = false)) {
            repository.stashPush(request)
        }
    }

    /** Applies the stash and keeps it in the list. */
    fun apply(stash: Stash): Job =
        workspace.perform(Task("Apply ${stash.ref}", success = "Applied ${stash.ref}", actions = ::recovery)) {
            applying(stash) { repository.stashApply(stash) }
        }

    /** Runs what the open confirmation asked about: pop, drop, or a stash that includes ignored files. */
    fun confirm(): Job? =
        when (val asked = dialogFlow.value) {
            is StashDialog.ConfirmIgnored -> create(asked.request)
            is StashDialog.Pop -> pop(asked.stash)
            is StashDialog.Drop -> drop(asked.stash)
            is StashDialog.Create, is StashDialog.Branch, null -> null
        }

    /** The problem with [name] as the branch to create from a stash, or null. Git itself judges what is legal. */
    suspend fun branchProblem(name: String): String? =
        try {
            repository.branchNameError(name.trim())
        } catch (e: GitException) {
            e.toUserError().title
        }

    /** Creates [name] where the stash was made, applies the stash there and drops it. */
    fun branch(
        stash: Stash,
        name: String,
    ): Job {
        dialogFlow.value = null
        val task = Task("Create branch from ${stash.ref}", success = "Created $name from ${stash.ref}", retry = false)
        return workspace.perform(task) { applying(stash) { repository.stashBranch(stash, name.trim()) } }
    }

    private fun pop(stash: Stash): Job {
        dialogFlow.value = null
        val task = Task("Pop ${stash.ref}", success = "Popped ${stash.ref}", retry = false, actions = ::recovery)
        return workspace.perform(task) { applying(stash) { repository.stashPop(stash) } }
    }

    private fun drop(stash: Stash): Job {
        dialogFlow.value = null
        // Indexes shift after a drop: a retry could remove a different stash.
        return workspace.perform(Task("Drop ${stash.ref}", success = "Dropped ${stash.ref}", retry = false)) {
            repository.stashDrop(stash)
        }
    }

    /** Remembers which stash caused conflicts, for the banner that hands off to the resolver. */
    private suspend fun applying(
        stash: Stash,
        block: suspend () -> Unit,
    ) {
        try {
            block()
            conflictFlow.value = null
        } catch (e: GitException) {
            if (e.kind == GitErrorKind.Conflict) conflictFlow.value = stash.ref
            throw e
        }
    }

    /** When local changes are in the way, the error offers the two ways out. */
    private fun recovery(error: UserError): List<NoticeAction> =
        if (error.kind == GitErrorKind.DirtyTree) {
            listOf(
                NoticeAction(STASH_FIRST) { askCreate() },
                NoticeAction(COMMIT_FIRST) { workspace.navigate(Destination.Changes) },
            )
        } else {
            emptyList()
        }

    private fun move(delta: Int): Boolean {
        val list = stashesFlow.value.valueOrNull.orEmpty()
        val current = list.indexOfFirst { it.hash == selectedFlow.value?.hash }
        val target = if (current < 0) list.firstOrNull() else list.getOrNull(current + delta)
        if (target == null || target.hash == selectedFlow.value?.hash) return false
        select(target)
        return true
    }

    /** Stash indexes shift when one is added or dropped, so the selection follows the commit hash. */
    private suspend fun reselect(list: List<Stash>) {
        val previous = selectedFlow.value
        val kept =
            list.firstOrNull { it.hash == previous?.hash }
                ?: previous?.let { list.getOrNull(it.index.coerceAtMost(list.lastIndex)) }
                ?: list.firstOrNull()
        select(kept).join()
    }

    companion object {
        const val NO_STATUS = "The repository status is not available yet."
        const val NOTHING_TO_STASH = "There are no local changes to stash."
        const val CONFLICTS_BLOCK_STASH = "Resolve the conflicts first; Git cannot stash a conflicted file."
        const val CONFLICTS_IN_TREE = "The working tree has conflicts."
        const val STASH_FIRST = "Stash changes first"
        const val COMMIT_FIRST = "Go to Changes"
    }
}

/** The palette entries of the Stash view. */
fun stashCommands(model: StashModel): List<Command> {
    fun selected() = model.selected.value

    fun needsSelection() = Availability.unless(selected() == null, NO_STASH_SELECTED)

    return listOf(
        Command(
            id = "stash.create",
            title = "Create stash",
            action = KeyAction.CreateStash,
            availability = { model.createAvailability() },
        ) { model.askCreate() },
        Command(
            id = "stash.apply",
            title = "Apply selected stash",
            action = KeyAction.ApplyStash,
            context = { selected()?.label },
            availability = ::needsSelection,
        ) { selected()?.let(model::apply) },
        Command(
            id = "stash.pop",
            title = "Pop selected stash",
            context = { selected()?.label },
            availability = ::needsSelection,
        ) { selected()?.let(model::askPop) },
        Command(
            id = "stash.drop",
            title = "Drop selected stash",
            action = KeyAction.DropStash,
            context = { selected()?.label },
            availability = ::needsSelection,
        ) { selected()?.let(model::askDrop) },
    )
}

/** The index and the message together: neither alone tells two stashes apart reliably. */
val Stash.label: String get() = "$ref: $message"

private const val NO_STASH_SELECTED = "Select a stash in the Stash view first."
