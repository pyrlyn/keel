package keel.core

import keel.git.DiffOptions
import keel.git.DiffResult
import keel.git.DiffTarget
import keel.git.FileDiff
import keel.git.Hunk
import keel.git.PatchUse
import keel.git.UnsupportedPatchException
import keel.git.applyHunk
import keel.git.diff
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the diff pane shows. */
sealed interface DiffState {
    /** Nothing was picked yet. */
    data object NoSelection : DiffState

    data object Loading : DiffState

    /** The comparison ran and found no textual difference; [reason] says which case applies. */
    data class Empty(
        val reason: String,
    ) : DiffState

    /** The diff is very large; it is loaded only after the user asks for it. */
    data class TooLarge(
        val changedLines: Int,
    ) : DiffState

    data class Loaded(
        val files: List<FileDiff>,
    ) : DiffState

    data class Failed(
        val error: UserError,
    ) : DiffState
}

/** The toolbar toggles of one diff pane. */
data class DiffView(
    val split: Boolean = false,
    val ignoreWhitespace: Boolean = false,
    val wordDiff: Boolean = true,
    val wrap: Boolean = false,
    val contextLines: Int = DiffOptions.DEFAULT_CONTEXT_LINES,
)

/** A hunk by position: the file in the loaded diff, then the hunk in that file. */
data class HunkRef(
    val file: Int,
    val hunk: Int,
)

/** The selected hunk and, optionally, some of its lines (indexes into [Hunk.lines]). */
data class DiffSelection(
    val hunk: HunkRef? = null,
    val lines: Set<Int> = emptySet(),
)

/** A search hit: a line of a hunk. */
data class LineRef(
    val hunk: HunkRef,
    val line: Int,
)

data class DiffSearch(
    val query: String = "",
    val matches: List<LineRef> = emptyList(),
    val current: Int = 0,
) {
    val currentMatch: LineRef? get() = matches.getOrNull(current)
}

/** Which staging actions a diff offers; only diffs of the working tree or the index offer any. */
enum class Staging {
    None,

    /** Unstaged changes: stage or discard. */
    Worktree,

    /** Staged changes: unstage. */
    Index,
}

/**
 * One diff pane: what is compared, how it is shown, which hunk and lines are selected, and the staging
 * actions on that selection. Changes, History, Stash and compare all use it.
 */
class DiffModel(
    private val workspace: Workspace,
) {
    private val stateFlow = MutableStateFlow<DiffState>(DiffState.NoSelection)
    private val viewFlow =
        MutableStateFlow(
            workspace.app.settings.current.diff
                .toView(),
        )
    private val selectionFlow = MutableStateFlow(DiffSelection())
    private val searchFlow = MutableStateFlow(DiffSearch())
    private val targetFlow = MutableStateFlow<DiffTarget?>(null)
    private var allowLarge = false
    private var loading: Job? = null

    val state: StateFlow<DiffState> = stateFlow.asStateFlow()
    val view: StateFlow<DiffView> = viewFlow.asStateFlow()
    val selection: StateFlow<DiffSelection> = selectionFlow.asStateFlow()
    val search: StateFlow<DiffSearch> = searchFlow.asStateFlow()
    val target: StateFlow<DiffTarget?> = targetFlow.asStateFlow()

    val staging: Staging
        get() =
            when (targetFlow.value) {
                is DiffTarget.Worktree -> Staging.Worktree
                is DiffTarget.Index -> Staging.Index
                else -> Staging.None
            }

    /**
     * Whether hunk and line actions can run, and why not.
     *
     * A diff computed with whitespace ignored leaves lines out, so a patch built from it would not
     * match the file; the actions are refused instead of risking a wrong patch.
     */
    val stagingAvailability: Availability
        get() =
            when {
                staging == Staging.None -> Availability.disabled("This diff is read-only.")
                viewFlow.value.ignoreWhitespace -> Availability.disabled(WHITESPACE_BLOCKS_STAGING)
                else -> Availability.Enabled
            }

    /** Shows [target], or the "nothing selected" state for null. */
    fun show(target: DiffTarget?): Job {
        if (target != targetFlow.value) {
            allowLarge = false
            selectionFlow.value = DiffSelection()
        }
        targetFlow.value = target
        return reload()
    }

    /** Recomputes the current diff, keeping the selection when the hunk still exists. */
    fun reload(): Job {
        loading?.cancel()
        val job = workspace.scope.launch { load() }
        loading = job
        return job
    }

    fun toggleSplit() = viewFlow.update { it.copy(split = !it.split) }

    fun toggleWordDiff() = viewFlow.update { it.copy(wordDiff = !it.wordDiff) }

    fun toggleWrap() = viewFlow.update { it.copy(wrap = !it.wrap) }

    fun toggleWhitespace(): Job {
        viewFlow.update { it.copy(ignoreWhitespace = !it.ignoreWhitespace) }
        return reload()
    }

    fun expandContext(): Job {
        viewFlow.update { it.copy(contextLines = it.contextLines + CONTEXT_STEP) }
        return reload()
    }

    /** Loads a diff the size guard held back. */
    fun openLarge(): Job {
        allowLarge = true
        return reload()
    }

    fun selectHunk(ref: HunkRef) {
        if (hunkAt(ref) != null) selectionFlow.value = DiffSelection(ref)
    }

    /** Selects the changed lines among [lines] of the hunk [ref]; context lines cannot be staged. */
    fun selectLines(
        ref: HunkRef,
        lines: IntRange,
    ) {
        val hunk = hunkAt(ref) ?: return
        selectionFlow.value = DiffSelection(ref, hunk.changedIndexes.filterTo(mutableSetOf()) { it in lines })
    }

    fun nextHunk() = moveHunk(1)

    fun previousHunk() = moveHunk(-1)

    fun stageSelection(): Job? = apply(PatchUse.Stage, "Stage")

    fun unstageSelection(): Job? = apply(PatchUse.Unstage, "Unstage")

    /** Throws away the selected unstaged lines for good; the caller confirms first. */
    fun discardSelection(): Job? = apply(PatchUse.Discard, "Discard")

    fun setSearch(query: String) {
        searchFlow.value = DiffSearch(query, find(query))
    }

    fun nextMatch() = moveMatch(1)

    fun previousMatch() = moveMatch(-1)

    private suspend fun load() {
        val target = targetFlow.value
        if (target == null) {
            stateFlow.value = DiffState.NoSelection
            return
        }
        if (stateFlow.value !is DiffState.Loaded) stateFlow.value = DiffState.Loading
        val view = viewFlow.value
        val options = DiffOptions(view.ignoreWhitespace, view.contextLines, allowLarge)
        stateFlow.value =
            when (val result = loadable { workspace.repository.diff(target, options) }) {
                is Loadable.Failed -> DiffState.Failed(result.error)
                is Loadable.Loading -> DiffState.Loading
                is Loadable.Ready -> present(result.value, view)
            }
        selectionFlow.update {
            if (it.hunk != null &&
                hunkAt(it.hunk) != null
            ) {
                it.copy(lines = emptySet())
            } else {
                firstHunk()
            }
        }
        searchFlow.update { it.copy(matches = find(it.query), current = 0) }
    }

    private fun present(
        result: DiffResult,
        view: DiffView,
    ): DiffState =
        when (result) {
            is DiffResult.TooLarge -> {
                DiffState.TooLarge(result.changedLines)
            }

            is DiffResult.Loaded -> {
                when {
                    result.files.isNotEmpty() -> DiffState.Loaded(result.files)
                    view.ignoreWhitespace -> DiffState.Empty(ONLY_WHITESPACE)
                    else -> DiffState.Empty(NO_CHANGES)
                }
            }
        }

    private fun files(): List<FileDiff> = (stateFlow.value as? DiffState.Loaded)?.files.orEmpty()

    private fun hunkAt(ref: HunkRef): Hunk? = files().getOrNull(ref.file)?.hunks?.getOrNull(ref.hunk)

    private fun allHunks(): List<HunkRef> =
        files().flatMapIndexed { file, diff -> diff.hunks.indices.map { HunkRef(file, it) } }

    private fun firstHunk(): DiffSelection = DiffSelection(allHunks().firstOrNull())

    private fun moveHunk(delta: Int) {
        val hunks = allHunks()
        if (hunks.isEmpty()) return
        val at = hunks.indexOf(selectionFlow.value.hunk)
        selectionFlow.value = DiffSelection(hunks[(at + delta).coerceIn(0, hunks.lastIndex)])
    }

    private fun apply(
        use: PatchUse,
        verb: String,
    ): Job? {
        val selection = selectionFlow.value
        val ref = selection.hunk ?: return null
        val file = files().getOrNull(ref.file) ?: return null
        val hunk = file.hunks.getOrNull(ref.hunk) ?: return null
        if (!stagingAvailability.enabled) return null
        val lines = selection.lines.takeIf { it.isNotEmpty() }
        val what = if (lines == null) "hunk" else "selected lines"
        return workspace.scope.launch {
            try {
                workspace.attempt(Task("$verb $what", retry = false)) {
                    workspace.repository.applyHunk(file, hunk, lines, use)
                }
            } catch (e: UnsupportedPatchException) {
                workspace.notifier.warning("$verb $what is not possible here", e.message.orEmpty())
            }
            load()
        }
    }

    private fun find(query: String): List<LineRef> {
        if (query.isBlank()) return emptyList()
        return allHunks().flatMap { ref ->
            hunkAt(ref)
                ?.lines
                .orEmpty()
                .withIndex()
                .filter { it.value.text.contains(query, ignoreCase = true) }
                .map { LineRef(ref, it.index) }
        }
    }

    private fun moveMatch(delta: Int) =
        searchFlow.update { search ->
            if (search.matches.isEmpty()) {
                search
            } else {
                val next = search.copy(current = Math.floorMod(search.current + delta, search.matches.size))
                next.currentMatch?.let { selectionFlow.value = DiffSelection(it.hunk) }
                next
            }
        }

    companion object {
        const val CONTEXT_STEP = 10
        const val NO_CHANGES = "This file has no textual changes."
        const val ONLY_WHITESPACE = "The only differences are whitespace, which is being ignored."
        const val WHITESPACE_BLOCKS_STAGING =
            "Turn off \"Ignore whitespace\" to stage, unstage or discard lines: the hidden whitespace changes " +
                "are part of the patch."

        private fun DiffDefaults.toView() = DiffView(split, ignoreWhitespace, wordDiff, wrap, contextLines)
    }
}
