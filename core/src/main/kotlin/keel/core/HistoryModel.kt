package keel.core

import keel.git.ChangedFile
import keel.git.Commit
import keel.git.CommitDetail
import keel.git.DiffTarget
import keel.git.GraphLayout
import keel.git.GraphRow
import keel.git.HostUrl
import keel.git.LOG_PAGE_SIZE
import keel.git.LogQuery
import keel.git.RefKind
import keel.git.ResetMode
import keel.git.branches
import keel.git.changedFiles
import keel.git.checkout
import keel.git.checkoutDetached
import keel.git.cherryPick
import keel.git.commitDetail
import keel.git.log
import keel.git.remotes
import keel.git.reset
import keel.git.revert
import keel.git.tags
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeParseException

/** One row of the history list: the commit and, while a graph can be drawn, its lanes. */
data class HistoryRow(
    val commit: Commit,
    val graph: GraphRow?,
)

sealed interface HistoryState {
    data object Loading : HistoryState

    /** The repository has no commits yet. */
    data object Empty : HistoryState

    /**
     * [rows] may be empty when the filters match nothing. [graphFailed] says the lanes could not be
     * computed and the rows are shown as a plain list instead.
     */
    data class Loaded(
        val rows: List<HistoryRow>,
        val hasMore: Boolean,
        val loadingMore: Boolean = false,
        val graphFailed: Boolean = false,
    ) : HistoryState

    data class Failed(
        val error: UserError,
    ) : HistoryState
}

/** The right-hand pane: one commit, or two commits being compared. */
sealed interface HistoryDetail {
    data object None : HistoryDetail

    data object Loading : HistoryDetail

    data class Single(
        val detail: CommitDetail,
    ) : HistoryDetail

    data class Compare(
        val older: Commit,
        val newer: Commit,
        val files: List<ChangedFile>,
    ) : HistoryDetail

    data class Failed(
        val error: UserError,
    ) : HistoryDetail
}

enum class HistoryFilter(
    val label: String,
) {
    Ref("Ref"),
    Search("Search"),
    Path("Path"),
    Since("Since"),
    Until("Until"),
}

/** An active filter, shown as a chip that clears it. */
data class FilterChip(
    val filter: HistoryFilter,
    val value: String,
) {
    val label: String get() = "${filter.label}: $value"
}

sealed interface HistoryDialog {
    /** The filter form. [refs] are suggestions for the ref field. */
    data class Filters(
        val refs: List<String>,
        val draft: LogQuery,
        val refError: String? = null,
        val sinceError: String? = null,
        val untilError: String? = null,
    ) : HistoryDialog

    /** Warns that checking out [commit] detaches HEAD; [branches] are local branches that point at it. */
    data class Checkout(
        val commit: Commit,
        val branches: List<String>,
    ) : HistoryDialog

    /** Asks for the name of a branch to create at [commit]. [error] is about the name in [attempted]. */
    data class Branch(
        val commit: Commit,
        val attempted: String = "",
        val error: String? = null,
    ) : HistoryDialog

    data class Revert(
        val commit: Commit,
    ) : HistoryDialog

    data class CherryPick(
        val commit: Commit,
    ) : HistoryDialog

    data class Reset(
        val commit: Commit,
        val mode: ResetMode = ResetMode.Mixed,
    ) : HistoryDialog

    /** The extra confirmation a hard reset needs, because it discards uncommitted work. */
    data class HardReset(
        val commit: Commit,
    ) : HistoryDialog
}

/**
 * What can be started from a commit in History: checkout, branch, tag, revert, cherry-pick and reset.
 * Each one first opens its confirmation in the History dialog slot.
 */
class CommitActions internal constructor(
    private val workspace: Workspace,
    private val tags: TagsModel?,
    private val dialogFlow: MutableStateFlow<HistoryDialog?>,
) {
    private val repository get() = workspace.repository

    /** False when the window has no Tags model to hand the create-tag form to. */
    val canTag: Boolean get() = tags != null

    fun askCheckout(commit: Commit) {
        val branches = commit.refs.filter { it.kind == RefKind.LocalBranch }.map { it.name }
        dialogFlow.value = HistoryDialog.Checkout(commit, branches)
    }

    fun checkoutDetached(commit: Commit): Job {
        dismiss()
        val done = "Checked out ${commit.shortHash} (detached HEAD)"
        return workspace.perform("Check out ${commit.shortHash}", done) { repository.checkoutDetached(commit.hash) }
    }

    fun checkoutBranch(name: String): Job {
        dismiss()
        return workspace.perform("Switch to $name", "Switched to $name") { repository.checkout(name) }
    }

    fun askBranch(commit: Commit) {
        dialogFlow.value = HistoryDialog.Branch(commit)
    }

    fun createBranch(name: String): Job =
        workspace.scope.launch {
            val asked = dialogFlow.value as? HistoryDialog.Branch ?: return@launch
            when (val result = workspace.branchAt(name, asked.commit.hash, asked.commit.shortHash)) {
                is BranchAttempt.Invalid -> dialogFlow.value = asked.copy(attempted = name, error = result.message)
                BranchAttempt.Failed -> Unit
                BranchAttempt.Created -> dismiss()
            }
        }

    /** Opens the create-tag form of the Tags screen with [commit] as the target. */
    fun tagCommit(commit: Commit) {
        tags?.askCreate(commit.hash)
    }

    fun askRevert(commit: Commit) {
        dialogFlow.value = HistoryDialog.Revert(commit)
    }

    fun revert(commit: Commit): Job {
        dismiss()
        // After a conflict the revert is in progress; running it again would only fail differently.
        val task = Task("Revert ${commit.shortHash}", success = "Reverted ${commit.shortHash}", retry = false)
        return workspace.perform(task) { repository.revert(commit) }
    }

    fun askCherryPick(commit: Commit) {
        dialogFlow.value = HistoryDialog.CherryPick(commit)
    }

    fun cherryPick(commit: Commit): Job {
        dismiss()
        val task = Task("Cherry-pick ${commit.shortHash}", success = "Cherry-picked ${commit.shortHash}", retry = false)
        return workspace.perform(task) { repository.cherryPick(commit) }
    }

    fun askReset(commit: Commit) {
        dialogFlow.value = HistoryDialog.Reset(commit)
    }

    fun chooseResetMode(mode: ResetMode) {
        val asked = dialogFlow.value as? HistoryDialog.Reset ?: return
        dialogFlow.value = asked.copy(mode = mode)
    }

    /** Runs the chosen reset, except a hard one, which first asks once more. */
    fun confirmReset(): Job? {
        val asked = dialogFlow.value as? HistoryDialog.Reset ?: return null
        if (asked.mode.destructive) {
            dialogFlow.value = HistoryDialog.HardReset(asked.commit)
            return null
        }
        return reset(asked.commit, asked.mode)
    }

    fun reset(
        commit: Commit,
        mode: ResetMode,
    ): Job {
        dismiss()
        val done = "Reset to ${commit.shortHash} (${mode.title.lowercase()})"
        return workspace.perform(Task("Reset to ${commit.shortHash}", success = done, retry = false)) {
            repository.reset(commit.hash, mode)
        }
    }

    private fun dismiss() {
        dialogFlow.value = null
    }
}

/** A commit another screen asked History to select, waiting for the next load to resolve it. */
private data class ShowRequest(
    val commit: String,
    val path: String?,
)

/**
 * The History screen: a paged, filterable commit list with graph lanes, the detail of the selected
 * commit (or the comparison of two), and the actions that start from a commit.
 *
 * [tags] is the window's Tags model; with it, "tag this commit" opens the one create-tag form.
 */
class HistoryModel(
    val workspace: Workspace,
    tags: TagsModel? = null,
) {
    private val repository get() = workspace.repository
    private val stateFlow = MutableStateFlow<HistoryState>(HistoryState.Loading)
    private val detailFlow = MutableStateFlow<HistoryDetail>(HistoryDetail.None)
    private val queryFlow = MutableStateFlow(LogQuery())
    private val selectionFlow = MutableStateFlow<List<String>>(emptyList())
    private val fileFlow = MutableStateFlow<String?>(null)
    private val simpleFlow = MutableStateFlow(false)
    private val remoteFlow = MutableStateFlow<String?>(null)
    private val dialogFlow = MutableStateFlow<HistoryDialog?>(null)
    private val requestFlow = MutableStateFlow<ShowRequest?>(null)
    private var loadJob: Job? = null
    private var detailJob: Job? = null

    /** The diff of the selected commit, or between the two compared commits. */
    val diff = DiffModel(workspace)

    val state: StateFlow<HistoryState> = stateFlow.asStateFlow()
    val detail: StateFlow<HistoryDetail> = detailFlow.asStateFlow()
    val query: StateFlow<LogQuery> = queryFlow.asStateFlow()

    /** Hashes of the selected commits: none, one, or two when comparing. */
    val selection: StateFlow<List<String>> = selectionFlow.asStateFlow()

    /** The changed file the diff is narrowed to; null shows the whole commit. */
    val file: StateFlow<String?> = fileFlow.asStateFlow()

    /** True once the user chose the plain list over the graph. */
    val simpleList: StateFlow<Boolean> = simpleFlow.asStateFlow()

    /** The URL of the remote used for "open on host", when the repository has one. */
    val remoteUrl: StateFlow<String?> = remoteFlow.asStateFlow()
    val dialog: StateFlow<HistoryDialog?> = dialogFlow.asStateFlow()

    /** The operations on a commit; their confirmations appear in [dialog]. */
    val actions = CommitActions(workspace, tags, dialogFlow)

    /** The single selected commit, when its row or detail is loaded. */
    val selectedCommit: Commit?
        get() {
            val hash = selectionFlow.value.singleOrNull() ?: return null
            return commitOf(hash)
                ?: (detailFlow.value as? HistoryDetail.Single)?.detail?.commit?.takeIf { it.hash == hash }
        }

    /**
     * Reads history again, as far down as was already loaded. The rows on screen stay until the new ones
     * arrive, so a refresh neither blanks the list nor loses the user's place.
     */
    fun load(): Job = restart { reload() }

    /** Selects [commit] and limits the log to [path]; either may be null to leave that part alone. */
    fun show(
        commit: String?,
        path: String?,
    ): Job {
        if (path != null) queryFlow.update { it.copy(path = path) }
        if (commit != null) requestFlow.value = ShowRequest(commit, path)
        return load()
    }

    /** Appends the next page; does nothing when everything is loaded or a page is already on its way. */
    fun loadMore(): Job =
        workspace.scope.launch {
            val current = stateFlow.value as? HistoryState.Loaded ?: return@launch
            if (!current.hasMore || current.loadingMore) return@launch
            val waiting = current.copy(loadingMore = true)
            stateFlow.value = waiting
            val query = queryFlow.value
            val known = current.rows.map { it.commit }
            val next = loadable { page(known, query, LOG_PAGE_SIZE) }
            // A reload that finished meanwhile already replaced the list this page belongs to.
            if (stateFlow.value != waiting) return@launch
            stateFlow.value =
                when (next) {
                    is Loadable.Ready -> next.value
                    is Loadable.Failed -> HistoryState.Failed(next.error)
                    Loadable.Loading -> current
                }
        }

    /** Selects one commit, or nothing for null, and loads its detail and diff. */
    fun select(hash: String?): Job {
        selectionFlow.value = listOfNotNull(hash)
        fileFlow.value = null
        return loadDetail()
    }

    /** Adds [hash] as the second commit of a comparison, or takes it out again. */
    fun toggleCompare(hash: String): Job {
        val picked = selectionFlow.value
        selectionFlow.value = if (hash in picked) picked - hash else picked.take(1) + hash
        fileFlow.value = null
        return loadDetail()
    }

    /** Moves the selection [delta] rows; with nothing selected it starts at the first row. */
    fun move(delta: Int): Job? {
        val rows = (stateFlow.value as? HistoryState.Loaded)?.rows.orEmpty()
        if (rows.isEmpty()) return null
        val at = rows.indexOfFirst { it.commit.hash == selectionFlow.value.firstOrNull() }
        val next = if (at < 0) 0 else (at + delta).coerceIn(0, rows.lastIndex)
        return select(rows[next].commit.hash)
    }

    /** Narrows the diff to one changed file; the same file again shows the whole commit. */
    fun selectFile(path: String?): Job {
        fileFlow.value = path.takeIf { it != fileFlow.value }
        return showDiff()
    }

    fun setSearch(text: String): Job {
        queryFlow.update { it.copy(search = text) }
        return load()
    }

    /** Opens the filter form with the branches and tags as suggestions for the ref. */
    fun openFilters(): Job =
        workspace.scope.launch {
            val refs =
                workspace.readOrReport { repository.branches().map { it.name } + repository.tags().map { it.name } }
            dialogFlow.value = HistoryDialog.Filters(refs.orEmpty(), queryFlow.value)
        }

    fun editFilters(draft: LogQuery) {
        val form = dialogFlow.value as? HistoryDialog.Filters ?: return
        dialogFlow.value = HistoryDialog.Filters(form.refs, draft)
    }

    /** Applies the filter form, or leaves it open with what is wrong marked on the fields. */
    fun applyFilters(): Job =
        workspace.scope.launch {
            val form = dialogFlow.value as? HistoryDialog.Filters ?: return@launch
            val typed = form.draft
            val ref = typed.ref?.trim()?.ifEmpty { null }
            val draft = typed.copy(ref = ref, path = typed.path.trim())
            val refKnown = ref == null || workspace.readOrReport { repository.commitExists(ref) } == true
            val checked =
                form.copy(
                    draft = draft,
                    refError = "\"$ref\" is not a branch, tag or commit here.".takeUnless { refKnown },
                    sinceError = dateError(draft.since),
                    untilError = dateError(draft.until),
                )
            if (checked.refError != null || checked.sinceError != null || checked.untilError != null) {
                dialogFlow.value = checked
            } else {
                // The search box is edited outside the form, so its current text wins.
                queryFlow.update { draft.copy(search = it.search) }
                dismiss()
                load().join()
            }
        }

    fun clear(filter: HistoryFilter): Job {
        queryFlow.update {
            when (filter) {
                HistoryFilter.Ref -> it.copy(ref = null)
                HistoryFilter.Search -> it.copy(search = "")
                HistoryFilter.Path -> it.copy(path = "")
                HistoryFilter.Since -> it.copy(since = "")
                HistoryFilter.Until -> it.copy(until = "")
            }
        }
        return load()
    }

    fun clearFilters(): Job {
        queryFlow.value = LogQuery()
        return load()
    }

    /** Switches between the graph and the plain list, the fallback when the graph cannot be drawn. */
    fun setSimpleList(simple: Boolean): Job {
        simpleFlow.value = simple
        return load()
    }

    fun dismiss() {
        dialogFlow.value = null
    }

    /** The commit's page on the remote's host, or null when there is no remote with a web address. */
    fun hostUrl(commit: Commit): String? = remoteFlow.value?.let { HostUrl.commit(it, commit.hash) }

    private fun restart(block: suspend () -> Unit): Job {
        loadJob?.cancel()
        return workspace.scope.launch { block() }.also { loadJob = it }
    }

    private suspend fun reload() {
        applyRequest()
        val shown = stateFlow.value as? HistoryState.Loaded
        if (shown == null) stateFlow.value = HistoryState.Loading
        val query = queryFlow.value
        val wanted = maxOf(shown?.rows?.size ?: 0, LOG_PAGE_SIZE)
        stateFlow.value =
            when (val read = loadable { readPage(query, wanted) }) {
                is Loadable.Ready -> read.value
                is Loadable.Failed -> HistoryState.Failed(read.error)
                Loadable.Loading -> HistoryState.Loading
            }
        // A remote is only needed for "open on host", so failing to list them is not worth an error.
        remoteFlow.value = loadable { hostRemote() }.valueOrNull
        refreshDetail()
    }

    /**
     * Selects the commit [show] asked for. It runs inside every load, not inside [show]'s own job: the
     * screen reloads in the same frame it is navigated to, and that load cancels the one show started.
     */
    private suspend fun applyRequest() {
        val asked = requestFlow.value ?: return
        // Other screens may pass a short hash or a ref; rows are matched by full hash.
        val full = workspace.readOrReport { repository.resolve(asked.commit) ?: asked.commit } ?: asked.commit
        // A newer request may have arrived while Git answered; that one wins.
        if (!requestFlow.compareAndSet(asked, null)) return
        selectionFlow.value = listOf(full)
        fileFlow.value = asked.path
    }

    private suspend fun readPage(
        query: LogQuery,
        wanted: Int,
    ): HistoryState {
        val page = page(emptyList(), query, wanted)
        // No commit matching the filters is a result; no commit at all is the empty repository.
        if (page.rows.isEmpty() && repository.resolve(HEAD) == null) return HistoryState.Empty
        return page
    }

    /** Reads up to [count] commits after [known]. One more is asked for, only to learn whether any are left. */
    private suspend fun page(
        known: List<Commit>,
        query: LogQuery,
        count: Int,
    ): HistoryState.Loaded {
        val read = repository.log(query, known.size, count + 1)
        return loaded(known + read.take(count), hasMore = read.size > count, query)
    }

    private suspend fun hostRemote(): String? {
        val remotes = repository.remotes()
        return (remotes.firstOrNull { it.name == TagsModel.DEFAULT_REMOTE } ?: remotes.firstOrNull())?.fetchUrl
    }

    private fun loaded(
        commits: List<Commit>,
        hasMore: Boolean,
        query: LogQuery,
    ): HistoryState.Loaded {
        val wantsGraph = !simpleFlow.value && query.keepsGraph
        // A bug in the lane layout must cost the drawing only, never the list of commits itself.
        val graph = if (wantsGraph) runCatching { GraphLayout.compute(commits) }.getOrNull() else null
        val rows = commits.mapIndexed { index, commit -> HistoryRow(commit, graph?.getOrNull(index)) }
        return HistoryState.Loaded(rows, hasMore, graphFailed = wantsGraph && graph == null)
    }

    private fun loadDetail(): Job {
        detailJob?.cancel()
        return workspace.scope.launch { refreshDetail() }.also { detailJob = it }
    }

    private suspend fun refreshDetail() {
        val picked = selectionFlow.value
        if (picked.isEmpty()) {
            detailFlow.value = HistoryDetail.None
            diff.show(null)
            return
        }
        if (!showsSelection(picked)) detailFlow.value = HistoryDetail.Loading
        detailFlow.value =
            when (val read = loadable { if (picked.size == 1) single(picked.first()) else compare(picked) }) {
                is Loadable.Ready -> read.value
                is Loadable.Failed -> HistoryDetail.Failed(read.error)
                Loadable.Loading -> HistoryDetail.Loading
            }
        // Joined so that whoever waits for the detail also gets the diff that belongs to it.
        showDiff().join()
    }

    /** True when the detail pane already shows [picked], so reloading it must not flash a spinner. */
    private fun showsSelection(picked: List<String>): Boolean =
        when (val shown = detailFlow.value) {
            is HistoryDetail.Single -> picked == listOf(shown.detail.commit.hash)
            is HistoryDetail.Compare -> picked.toSet() == setOf(shown.older.hash, shown.newer.hash)
            else -> false
        }

    private suspend fun single(hash: String): HistoryDetail = HistoryDetail.Single(repository.commitDetail(hash))

    private suspend fun compare(picked: List<String>): HistoryDetail {
        val commits = picked.map { commitOf(it) ?: repository.commitDetail(it).commit }
        // The list is newest first, so the commit further down is the older side of the comparison.
        val rows = (stateFlow.value as? HistoryState.Loaded)?.rows.orEmpty().map { it.commit.hash }
        val (newer, older) = commits.sortedBy { rows.indexOf(it.hash) }
        return HistoryDetail.Compare(older, newer, repository.changedFiles(older.hash, newer.hash))
    }

    private fun showDiff(): Job {
        val target =
            when (val shown = detailFlow.value) {
                is HistoryDetail.Single -> DiffTarget.Commit(shown.detail.commit.hash, fileFlow.value)
                is HistoryDetail.Compare -> DiffTarget.Range(shown.older.hash, shown.newer.hash, fileFlow.value)
                else -> null
            }
        return diff.show(target)
    }

    private fun commitOf(hash: String): Commit? =
        (stateFlow.value as? HistoryState.Loaded)?.rows?.firstOrNull { it.commit.hash == hash }?.commit

    companion object {
        const val HEAD = TagsModel.HEAD
        const val DATE_FORMAT_HINT = "Use the form YYYY-MM-DD."

        /** The problem with a date typed into a filter, or null when it is empty or a valid day. */
        fun dateError(text: String): String? {
            if (text.isBlank()) return null
            return try {
                LocalDate.parse(text.trim())
                null
            } catch (_: DateTimeParseException) {
                DATE_FORMAT_HINT
            }
        }

        /** The filters of [query] that are switched on, in toolbar order. */
        fun chips(query: LogQuery): List<FilterChip> =
            listOfNotNull(
                query.ref?.let { FilterChip(HistoryFilter.Ref, it) },
                query.search.takeIf { it.isNotBlank() }?.let { FilterChip(HistoryFilter.Search, it) },
                query.path.takeIf { it.isNotBlank() }?.let { FilterChip(HistoryFilter.Path, it) },
                query.since.takeIf { it.isNotBlank() }?.let { FilterChip(HistoryFilter.Since, it) },
                query.until.takeIf { it.isNotBlank() }?.let { FilterChip(HistoryFilter.Until, it) },
            )
    }
}

/** The History entries of the command palette; they act on the commit selected in History. */
fun historyCommands(model: HistoryModel): List<Command> {
    val needsCommit = { Availability.unless(model.selectedCommit == null, "Select a commit in History first.") }
    val subject = { model.selectedCommit?.let { "${it.shortHash} ${it.subject}" } }
    val actions = model.actions

    fun entry(
        id: String,
        title: String,
        action: KeyAction? = null,
        run: (Commit) -> Unit,
    ) = Command("history.$id", title, action = action, context = subject, availability = needsCommit) {
        model.selectedCommit?.let(run)
    }
    return listOf(
        entry("checkout", "Check out selected commit…", KeyAction.CheckoutCommit, actions::askCheckout),
        entry("branch", "Create branch from selected commit…", KeyAction.BranchFromCommit, actions::askBranch),
        entry("revert", "Revert selected commit…", KeyAction.RevertCommit, actions::askRevert),
        entry("cherryPick", "Cherry-pick selected commit…", run = actions::askCherryPick),
        entry("reset", "Reset current branch to selected commit…", run = actions::askReset),
        Command("history.filters", "Filter history…") { model.openFilters() },
        Command(
            "history.clearFilters",
            "Clear history filters",
            availability = {
                Availability.unless(
                    HistoryModel.chips(model.query.value).isEmpty(),
                    "No filter is set.",
                )
            },
        ) { model.clearFilters() },
    )
}
