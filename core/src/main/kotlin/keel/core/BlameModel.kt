package keel.core

import keel.git.BinaryFileException
import keel.git.BlameGroup
import keel.git.BlameLine
import keel.git.BlameResult
import keel.git.CommitDetail
import keel.git.DiffTarget
import keel.git.GitErrorKind
import keel.git.blame
import keel.git.commitDetail
import keel.git.fileAt
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The file and the revision being blamed. */
data class BlameTarget(
    val path: String,
    val revision: String = BlameModel.HEAD,
)

sealed interface BlameState {
    /** No file was picked yet. */
    data object NoFile : BlameState

    data object Loading : BlameState

    data class Loaded(
        val result: BlameResult,
        val groups: List<BlameGroup>,
    ) : BlameState

    /** The file's text without authorship, the fallback when blame itself failed. */
    data class Plain(
        val lines: List<String>,
    ) : BlameState

    /** [canShowPlain] is false when the text cannot be shown either: a binary file, or no such file. */
    data class Failed(
        val error: UserError,
        val canShowPlain: Boolean,
    ) : BlameState
}

/** Search in the blamed file; [matches] are 1-based line numbers. */
data class BlameSearch(
    val query: String = "",
    val matches: List<Int> = emptyList(),
    val current: Int = 0,
) {
    val currentLine: Int? get() = matches.getOrNull(current)
}

sealed interface BlameDialog {
    /** The diff of [path] in the commit [hash]; the diff itself lives in [BlameModel.diff]. */
    data class Diff(
        val hash: String,
        val shortHash: String,
        val path: String,
    ) : BlameDialog
}

/**
 * The Blame screen: who last changed each line of a file at a revision, the commit behind the selected
 * line, and the way back through older revisions of that line.
 */
class BlameModel(
    val workspace: Workspace,
) {
    private val repository get() = workspace.repository
    private val stateFlow = MutableStateFlow<BlameState>(BlameState.NoFile)
    private val targetFlow = MutableStateFlow<BlameTarget?>(null)
    private val lineFlow = MutableStateFlow<Int?>(null)
    private val commitFlow = MutableStateFlow<Loadable<CommitDetail>?>(null)
    private val movesFlow = MutableStateFlow(false)
    private val trailFlow = MutableStateFlow<List<BlameTarget>>(emptyList())
    private val searchFlow = MutableStateFlow(BlameSearch())
    private val dialogFlow = MutableStateFlow<BlameDialog?>(null)
    private var loadJob: Job? = null
    private var commitJob: Job? = null

    /** The diff shown by [showDiff]. */
    val diff = DiffModel(workspace)

    val state: StateFlow<BlameState> = stateFlow.asStateFlow()
    val target: StateFlow<BlameTarget?> = targetFlow.asStateFlow()

    /** The 1-based number of the selected line. */
    val selectedLine: StateFlow<Int?> = lineFlow.asStateFlow()

    /** The commit that last changed the selected line; null while no line is selected. */
    val commit: StateFlow<Loadable<CommitDetail>?> = commitFlow.asStateFlow()

    /** Whether lines moved or copied from other files are traced to the commit that first wrote them. */
    val detectMoves: StateFlow<Boolean> = movesFlow.asStateFlow()

    /** The revisions left behind by [older] and [open], oldest first; [back] returns to the last one. */
    val trail: StateFlow<List<BlameTarget>> = trailFlow.asStateFlow()
    val search: StateFlow<BlameSearch> = searchFlow.asStateFlow()
    val dialog: StateFlow<BlameDialog?> = dialogFlow.asStateFlow()

    /** The blame of the selected line, when a blame is loaded. */
    val selected: BlameLine? get() = lineFlow.value?.let { number -> lines().firstOrNull { it.number == number } }

    /** Blames [path] at [revision], forgetting where the screen was before. */
    fun show(
        path: String,
        revision: String,
    ): Job {
        trailFlow.value = emptyList()
        lineFlow.value = null
        targetFlow.value = BlameTarget(path, revision)
        return load()
    }

    /** Blames what the header's fields name. An empty revision means HEAD; [back] returns from it. */
    fun open(
        path: String,
        revision: String,
    ): Job {
        val next = BlameTarget(path.trim(), revision.trim().ifEmpty { HEAD })
        val current = targetFlow.value
        if (current != null && current != next) trailFlow.update { it + current }
        targetFlow.value = next.takeIf { it.path.isNotEmpty() }
        return load()
    }

    fun load(): Job {
        loadJob?.cancel()
        return workspace.scope.launch { reload() }.also { loadJob = it }
    }

    /** Selects the line numbered [number], which also selects its commit. */
    fun selectLine(number: Int?): Job {
        lineFlow.value = number?.takeIf { textLines().isNotEmpty() }?.coerceIn(1, textLines().size)
        return loadCommit()
    }

    /** Moves the selection [delta] lines; with nothing selected it starts at the first line. */
    fun moveLine(delta: Int): Job? {
        if (textLines().isEmpty()) return null
        return selectLine(lineFlow.value?.plus(delta) ?: 1)
    }

    fun nextGroup(): Job? = moveGroup(1)

    fun previousGroup(): Job? = moveGroup(-1)

    /**
     * Blames the file as it was just before the selected line's commit: the way to see what a line
     * looked like before its last change, and who wrote that.
     */
    fun older(): Job? {
        val line = selected ?: return null
        val previous = line.previousHash
        if (previous == null) {
            workspace.notifier.info(NO_OLDER_REVISION, "Line ${line.number} was added in ${line.shortHash}.")
            return null
        }
        targetFlow.value?.let { current -> trailFlow.update { it + current } }
        targetFlow.value = BlameTarget(line.previousPath ?: line.path, previous)
        return load()
    }

    /** Returns to the revision blamed before the last [older] or [open]. */
    fun back(): Job? {
        val last = trailFlow.value.lastOrNull() ?: return null
        trailFlow.update { it.dropLast(1) }
        targetFlow.value = last
        return load()
    }

    fun toggleDetectMoves(): Job {
        movesFlow.update { !it }
        return load()
    }

    /** Shows the file's text without blame, the way out when blame failed. */
    fun showPlain(): Job =
        workspace.scope.launch {
            val target = targetFlow.value ?: return@launch
            stateFlow.value = BlameState.Loading
            val plain =
                read({ repository.fileAt(target.revision, target.path) }) { text ->
                    BlameState.Plain(text.removeSuffix("\n").split('\n'))
                }
            // The text was the fallback; when it fails too there is nothing further to offer.
            stateFlow.value = if (plain is BlameState.Failed) plain.copy(canShowPlain = false) else plain
            refreshSearch()
        }

    fun setSearch(query: String) {
        searchFlow.value = BlameSearch(query, find(query))
        searchFlow.value.currentLine?.let { selectLine(it) }
    }

    fun nextMatch() = moveMatch(1)

    fun previousMatch() = moveMatch(-1)

    /** Opens what the selected line's commit changed in this file. */
    fun showDiff(): Job? {
        val line = selected ?: return null
        dialogFlow.value = BlameDialog.Diff(line.hash, line.shortHash, line.path)
        return diff.show(DiffTarget.Commit(line.hash, line.path))
    }

    /** Opens History on the selected line's commit, with the log limited to this file. */
    fun openInHistory() {
        val line = selected ?: return
        workspace.navigate(Destination.History(commit = line.hash, path = line.path))
    }

    fun dismiss() {
        dialogFlow.value = null
    }

    private suspend fun reload() {
        val target = targetFlow.value
        if (target == null) {
            stateFlow.value = BlameState.NoFile
            return
        }
        if (stateFlow.value !is BlameState.Loaded) stateFlow.value = BlameState.Loading
        val moves = movesFlow.value
        stateFlow.value =
            read({ repository.blame(target.path, target.revision, moves) }) { BlameState.Loaded(it, it.groups) }
        // An older revision can be shorter, so the selection is pulled back into the file.
        lineFlow.update { number -> number?.takeIf { textLines().isNotEmpty() }?.coerceIn(1, textLines().size) }
        refreshSearch()
        refreshCommit()
    }

    /** [loadable] plus the one failure Git does not report as an error: the file is binary. */
    private suspend fun <T> read(
        block: suspend () -> T,
        ready: (T) -> BlameState,
    ): BlameState =
        try {
            when (val result = loadable(block)) {
                is Loadable.Ready -> ready(result.value)
                is Loadable.Failed -> BlameState.Failed(result.error, canShowPlain = hasText(result.error))
                Loadable.Loading -> BlameState.Loading
            }
        } catch (e: BinaryFileException) {
            val error = UserError(GitErrorKind.Unknown, BINARY_TITLE, BINARY_ADVICE, e.message.orEmpty())
            BlameState.Failed(error, canShowPlain = false)
        }

    /** A file that is not in the revision has no text to fall back to. */
    private fun hasText(error: UserError): Boolean = error.kind != GitErrorKind.PathMissing

    private fun loadCommit(): Job {
        commitJob?.cancel()
        return workspace.scope.launch { refreshCommit() }.also { commitJob = it }
    }

    private suspend fun refreshCommit() {
        val line = selected
        if (line == null || line.uncommitted) {
            commitFlow.value = null
            return
        }
        // Moving inside a group stays on the same commit, which is already on screen.
        val shown = commitFlow.value?.valueOrNull
        if (shown?.commit?.hash == line.hash) return
        commitFlow.value = Loadable.Loading
        commitFlow.value = loadable { repository.commitDetail(line.hash) }
    }

    private fun lines(): List<BlameLine> = (stateFlow.value as? BlameState.Loaded)?.result?.lines.orEmpty()

    private fun textLines(): List<String> =
        when (val state = stateFlow.value) {
            is BlameState.Loaded -> state.result.lines.map { it.text }
            is BlameState.Plain -> state.lines
            else -> emptyList()
        }

    private fun moveGroup(delta: Int): Job? {
        val groups = (stateFlow.value as? BlameState.Loaded)?.groups.orEmpty()
        if (groups.isEmpty()) return null
        val at = groups.indexOfFirst { group -> group.lines.any { it.number == lineFlow.value } }
        val next = if (at < 0) 0 else (at + delta).coerceIn(0, groups.lastIndex)
        return selectLine(groups[next].first.number)
    }

    private fun find(query: String): List<Int> {
        if (query.isBlank()) return emptyList()
        return textLines().withIndex().filter { it.value.contains(query, ignoreCase = true) }.map { it.index + 1 }
    }

    private fun refreshSearch() = searchFlow.update { it.copy(matches = find(it.query), current = 0) }

    private fun moveMatch(delta: Int) {
        val search = searchFlow.value
        if (search.matches.isEmpty()) return
        val next = search.copy(current = Math.floorMod(search.current + delta, search.matches.size))
        searchFlow.value = next
        next.currentLine?.let { selectLine(it) }
    }

    companion object {
        const val HEAD = TagsModel.HEAD
        const val NO_OLDER_REVISION = "There is no older revision of this line"
        const val BINARY_TITLE = "This is a binary file"
        const val BINARY_ADVICE = "Blame works on text files only. Pick another file."
    }
}
