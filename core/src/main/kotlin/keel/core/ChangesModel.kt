package keel.core

import keel.git.ChangeArea
import keel.git.DiffTarget
import keel.git.FileChange
import keel.git.RepoStatus
import keel.git.discard
import keel.git.stage
import keel.git.stageAll
import keel.git.unstage
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.nio.file.Path

/** The filter chips above the file list. Untracked files are unstaged work too, so they share a chip. */
enum class ChangeFilter(
    val label: String,
) {
    All("All"),
    Staged("Staged"),
    Unstaged("Unstaged"),
    Conflicted("Conflicted"),
    ;

    fun accepts(area: ChangeArea): Boolean =
        when (this) {
            All -> true
            Staged -> area == ChangeArea.Staged
            Unstaged -> area == ChangeArea.Unstaged || area == ChangeArea.Untracked
            Conflicted -> area == ChangeArea.Conflicted
        }
}

sealed interface ChangesDialog {
    /** Asked before throwing away working-tree changes of whole files, which Git cannot bring back. */
    data class DiscardFiles(
        val changes: List<FileChange>,
    ) : ChangesDialog

    /** Asked before throwing away the hunk or lines selected in the diff. */
    data object DiscardSelection : ChangesDialog
}

/**
 * The Changes view: the file list from the workspace status, its filter and selection, the diff of the
 * selected file, and staging, unstaging and discarding of files.
 *
 * [onPull] is what the "no local changes" state offers next to History; without it that shortcut leads
 * to the Remotes view, where Pull lives.
 */
class ChangesModel(
    val workspace: Workspace,
    val onPull: (() -> Unit)? = null,
) {
    val diff = DiffModel(workspace)
    val commit = CommitModel(workspace)

    private val repository get() = workspace.repository
    private val filterFlow = MutableStateFlow(ChangeFilter.All)
    private val queryFlow = MutableStateFlow("")
    private val selectedFlow = MutableStateFlow<FileChange?>(null)
    private val dialogFlow = MutableStateFlow<ChangesDialog?>(null)

    /** Where the selection sat in the list, so a file that leaves the list hands over to its neighbour. */
    private var selectedIndex = 0

    val status: StateFlow<Loadable<RepoStatus>> get() = workspace.status
    val filter: StateFlow<ChangeFilter> = filterFlow.asStateFlow()
    val query: StateFlow<String> = queryFlow.asStateFlow()
    val selected: StateFlow<FileChange?> = selectedFlow.asStateFlow()
    val dialog: StateFlow<ChangesDialog?> = dialogFlow.asStateFlow()

    /** Brings the selection, the diff and the composer in line with the workspace status. */
    fun load(): Job =
        workspace.scope.launch {
            if (workspace.status.value is Loadable.Loading) workspace.refresh()
            sync(reload = true)
            commit.load().join()
        }

    /**
     * The rows the list shows for [status] under the current filter and path search, grouped the way the
     * list groups them: conflicts first, because they block everything else.
     */
    fun visible(status: RepoStatus? = workspace.status.value.valueOrNull): List<FileChange> {
        val needle = queryFlow.value.trim()
        return status
            ?.changes
            .orEmpty()
            .filter { filterFlow.value.accepts(it.area) && it.path.contains(needle, ignoreCase = true) }
            .sortedBy { it.area }
    }

    /** Narrows the list; a selection the filter hides moves to a row that is still listed. */
    fun setFilter(filter: ChangeFilter) {
        filterFlow.value = filter
        sync(reload = false)
    }

    fun setQuery(text: String) {
        queryFlow.value = text
        sync(reload = false)
    }

    /** Selects a row and shows its diff; null clears both. */
    fun select(change: FileChange?): Job {
        selectedFlow.value = change
        if (change != null) selectedIndex = visible().indexOf(change).coerceAtLeast(0)
        return diff.show(change?.let(::target))
    }

    /** Moves the selection down the visible list; false at the end, so the key can go elsewhere. */
    fun next(): Boolean = move(1)

    fun previous(): Boolean = move(-1)

    /** Stages the unstaged and untracked files among [changes]; null when there are none. */
    fun stage(changes: List<FileChange>): Job? {
        val paths = changes.filter(::canStage).map { it.path }.distinct()
        if (paths.isEmpty()) return null
        return workspace.perform("Stage ${describe(paths)}") { repository.stage(paths) }
    }

    fun unstage(changes: List<FileChange>): Job? {
        val staged = changes.filter { it.area == ChangeArea.Staged }
        if (staged.isEmpty()) return null
        return workspace.perform("Unstage ${describe(staged.map { it.path })}") { repository.unstage(staged) }
    }

    /** Stages the selected file; null when the selection is not something that can be staged. */
    fun stageSelected(): Job? = selectedFlow.value?.let { stage(listOf(it)) }

    fun unstageSelected(): Job? = selectedFlow.value?.let { unstage(listOf(it)) }

    fun stageAll(): Job =
        workspace.perform("Stage all changes") {
            val status = workspace.status.value.valueOrNull
            if (status?.hasConflicts ==
                true
            ) {
                repository.stage(status.changes.filter(::canStage).map { it.path })
            } else {
                repository.stageAll()
            }
        }

    fun unstageAll(): Job? =
        unstage(
            workspace.status.value.valueOrNull
                ?.inArea(ChangeArea.Staged)
                .orEmpty(),
        )

    /** Opens the confirmation for discarding the working-tree changes among [changes]. */
    fun askDiscard(changes: List<FileChange>) {
        val discardable = changes.filter { canDiscard(it) }
        if (discardable.isNotEmpty()) dialogFlow.value = ChangesDialog.DiscardFiles(discardable)
    }

    fun askDiscardSelected() = askDiscard(listOfNotNull(selectedFlow.value))

    /** Opens the confirmation for discarding the hunk or lines selected in the diff. */
    fun askDiscardSelection() {
        dialogFlow.value = ChangesDialog.DiscardSelection
    }

    /** Runs the discard the open dialog asked about. */
    fun confirmDiscard(): Job? {
        val asked = dialogFlow.value
        dialogFlow.value = null
        return when (asked) {
            is ChangesDialog.DiscardFiles -> {
                val changes = asked.changes
                // Discarding twice would throw away whatever was typed in between, so no Retry.
                workspace.perform(Task("Discard ${describe(changes.map { it.path })}", retry = false)) {
                    repository.discard(changes)
                }
            }

            ChangesDialog.DiscardSelection -> {
                diff.discardSelection()
            }

            null -> {
                null
            }
        }
    }

    fun dismissDialog() {
        dialogFlow.value = null
    }

    /**
     * Unstaged and untracked files can be staged. A conflicted file cannot: staging it would tell Git the
     * conflict is resolved, which is the resolver's decision to make.
     */
    fun canStage(change: FileChange): Boolean =
        change.area == ChangeArea.Unstaged || change.area == ChangeArea.Untracked

    /** Only what is not staged can be discarded; a staged change is unstaged first. */
    fun canDiscard(change: FileChange): Boolean = canStage(change)

    fun openResolver() = workspace.navigate(Destination.Operation())

    fun openHistory() = workspace.navigate(Destination.History())

    /** Pulls when the application wired a pull in; otherwise shows where pulling is done. */
    fun pull() {
        if (onPull != null) onPull.invoke() else workspace.navigate(Destination.Remotes)
    }

    fun blame(path: String) = workspace.navigate(Destination.Blame(path))

    /** Where [path] is on disk, for opening it outside Keel. */
    fun fileOf(path: String): Path = repository.root.resolve(path)

    /** The editor chosen in Settings; null leaves the choice to the system. */
    val editor: String? get() = workspace.app.settings.current.editor

    private fun move(delta: Int): Boolean {
        val list = visible()
        val current = selectedFlow.value?.let(list::indexOf) ?: -1
        val target = if (current < 0) list.firstOrNull() else list.getOrNull(current + delta)
        if (target == null || target == selectedFlow.value) return false
        select(target)
        return true
    }

    /**
     * Keeps the selection on the same row when it is still listed, follows the file when it moved between
     * staged and unstaged, and otherwise hands over to the row that took its place. [reload] also
     * re-reads the diff of a row that stayed, because its content may have changed.
     */
    private fun sync(reload: Boolean) {
        val status = workspace.status.value.valueOrNull ?: return
        val list = visible(status)
        val current = selectedFlow.value
        val kept =
            if (current == null) {
                list.firstOrNull()
            } else {
                list.firstOrNull { it.path == current.path && it.area == current.area }
                    ?: list.firstOrNull { it.path == current.path }
                    ?: list.getOrNull(selectedIndex.coerceAtMost(list.lastIndex))
            }
        if (reload || kept != current) select(kept)
    }

    private fun target(change: FileChange): DiffTarget =
        when (change.area) {
            ChangeArea.Staged -> DiffTarget.Index(change.path)
            ChangeArea.Untracked -> DiffTarget.Untracked(change.path)
            ChangeArea.Unstaged, ChangeArea.Conflicted -> DiffTarget.Worktree(change.path)
        }

    private fun describe(paths: List<String>): String = paths.singleOrNull() ?: "${paths.size} files"
}

/** The palette entries of the Changes view and its composer. */
fun changesCommands(model: ChangesModel): List<Command> {
    val workspace = model.workspace

    fun status() = workspace.status.value.valueOrNull

    fun selected() = model.selected.value

    return listOf(
        Command(
            id = "changes.stageAll",
            title = "Stage all changes",
            availability = {
                Availability.unless(status()?.changes?.none(model::canStage) ?: true, NOTHING_TO_STAGE)
            },
        ) { model.stageAll() },
        Command(
            id = "changes.unstageAll",
            title = "Unstage all changes",
            availability = { Availability.unless(status()?.hasStaged != true, NOTHING_TO_UNSTAGE) },
        ) { model.unstageAll() },
        Command(
            id = "changes.stage",
            title = "Stage selected file",
            action = KeyAction.Stage,
            context = { selected()?.path },
            availability = {
                Availability.unless(selected()?.let(model::canStage) != true, NO_FILE_TO_STAGE)
            },
        ) { model.stageSelected() },
        Command(
            id = "changes.unstage",
            title = "Unstage selected file",
            action = KeyAction.Unstage,
            context = { selected()?.path },
            availability = { Availability.unless(selected()?.area != ChangeArea.Staged, NO_FILE_TO_UNSTAGE) },
        ) { model.unstageSelected() },
        Command(
            id = "changes.discard",
            title = "Discard changes in selected file",
            context = { selected()?.path },
            availability = { Availability.unless(selected()?.let(model::canDiscard) != true, NO_FILE_TO_DISCARD) },
        ) { model.askDiscardSelected() },
        Command(
            id = "commit.commit",
            title = "Commit staged changes",
            action = KeyAction.Commit,
            availability = { model.commit.availability() },
        ) {
            // A refused or failed commit explains itself in the composer, which lives on Changes.
            workspace.navigate(Destination.Changes)
            model.commit.commit()
        },
        Command(
            id = "commit.amend",
            title = "Amend last commit",
            action = KeyAction.Amend,
            availability = { model.commit.amendAvailability() },
        ) {
            workspace.navigate(Destination.Changes)
            model.commit.amend()
        },
    )
}

private const val NOTHING_TO_STAGE = "There is nothing to stage."
private const val NOTHING_TO_UNSTAGE = "Nothing is staged."
private const val NO_FILE_TO_STAGE = "Select an unstaged file in Changes first."
private const val NO_FILE_TO_UNSTAGE = "Select a staged file in Changes first."
private const val NO_FILE_TO_DISCARD = "Select a file with unstaged changes in Changes first."
