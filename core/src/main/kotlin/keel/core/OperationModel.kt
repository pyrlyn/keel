package keel.core

import keel.git.Commit
import keel.git.ConflictFile
import keel.git.ConflictSide
import keel.git.ConflictText
import keel.git.GitErrorKind
import keel.git.GitException
import keel.git.MergePreview
import keel.git.OperationKind
import keel.git.OperationState
import keel.git.RebasePreview
import keel.git.Repository
import keel.git.ResultSegment
import keel.git.abortOperation
import keel.git.abortStashApply
import keel.git.branches
import keel.git.configuredMergeTool
import keel.git.conflictFiles
import keel.git.conflictSide
import keel.git.continueOperation
import keel.git.markResolved
import keel.git.markUnresolved
import keel.git.merge
import keel.git.mergePreview
import keel.git.operationState
import keel.git.readWorktreeFile
import keel.git.rebase
import keel.git.rebasePreview
import keel.git.runMergeTool
import keel.git.skipOperation
import keel.git.takeSide
import keel.git.writeResolution
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.io.path.exists

/** What starting the operation chosen on the setup form would do. */
sealed interface OperationPreview {
    /** Nothing would change: the form says so instead of offering to start. */
    val upToDate: Boolean

    /** The commits the operation brings in (merge) or replays (rebase), newest first. */
    val commits: List<Commit>

    data class Merge(
        val preview: MergePreview,
    ) : OperationPreview {
        override val upToDate get() = preview.upToDate
        override val commits get() = preview.incoming
    }

    data class Rebase(
        val preview: RebasePreview,
    ) : OperationPreview {
        override val upToDate get() = preview.upToDate
        override val commits get() = preview.replayed
    }
}

/** The setup form of a merge or rebase. */
data class OperationForm(
    val kind: OperationKind = OperationKind.Merge,
    /** The branch to merge in, or the new base of a rebase. */
    val ref: String = "",
    val noFastForward: Boolean = false,
    /** Branches offered for [ref]; any other revision can be typed. */
    val candidates: List<String> = emptyList(),
    /** Null while no ref is entered. */
    val preview: Loadable<OperationPreview>? = null,
)

sealed interface OperationMode {
    data object Loading : OperationMode

    /** Nothing is in progress: the form that starts a merge or rebase. */
    data object Setup : OperationMode

    /** Conflicts wait to be resolved. [state] is null when they come from applying a stash. */
    data class Resolving(
        val state: OperationState?,
    ) : OperationMode

    data class Failed(
        val error: UserError,
    ) : OperationMode
}

/** One conflicted file as the resolver shows it. */
data class ConflictDetail(
    val file: ConflictFile,
    /** Each side's whole version of the file; empty for a file that is not text. */
    val sides: Map<ConflictSide, String>,
    /** The working-tree file, which becomes the resolution; null when it is deleted or not text. */
    val result: String?,
    val exists: Boolean,
    val segments: List<ResultSegment>,
    /** The result was typed into and not written to the file yet. */
    val edited: Boolean = false,
) {
    val conflicts: List<ResultSegment.Conflict> get() = segments.filterIsInstance<ResultSegment.Conflict>()

    /** Only whole sides can be taken for such a file. */
    val binary: Boolean get() = exists && result == null
}

sealed interface OperationDialog {
    /** [kind] is null for conflicts left by applying a stash. */
    data class Abort(
        val kind: OperationKind?,
    ) : OperationDialog

    /** The file still has [count] conflict blocks; marking it resolved would commit the markers. */
    data class MarkersRemain(
        val path: String,
        val count: Int,
    ) : OperationDialog
}

/** The setup form: which ref, which kind, and the preview of what starting would do. */
class OperationSetup internal constructor(
    private val workspace: Workspace,
) {
    private val repository get() = workspace.repository
    private val stateFlow = MutableStateFlow(OperationForm())
    private var previewJob: Job? = null

    val state: StateFlow<OperationForm> = stateFlow.asStateFlow()

    fun setKind(kind: OperationKind) {
        if (kind !in STARTABLE || kind == stateFlow.value.kind) return
        stateFlow.update { it.copy(kind = kind, preview = pending(it.ref)) }
        recompute()
    }

    fun setRef(ref: String) {
        stateFlow.update { it.copy(ref = ref, preview = pending(ref)) }
        recompute()
    }

    fun setNoFastForward(enabled: Boolean) = stateFlow.update { it.copy(noFastForward = enabled) }

    fun startAvailability(): Availability {
        val form = stateFlow.value
        return when (val preview = form.preview) {
            null -> Availability.disabled("Choose a branch or enter a revision first.")
            is Loadable.Loading -> Availability.disabled("The preview is still being computed.")
            is Loadable.Failed -> Availability.disabled(preview.error.title)
            is Loadable.Ready -> Availability.unless(preview.value.upToDate, upToDateText(form))
        }
    }

    internal fun reset(
        kind: OperationKind,
        ref: String,
    ) {
        // Cherry-pick and revert start from History; this form only sets up the two that take a branch.
        val startable = kind.takeIf { it in STARTABLE } ?: OperationKind.Merge
        stateFlow.value = OperationForm(startable, ref, preview = pending(ref))
    }

    /** Re-reads the branch list and the preview; the previous preview stays visible meanwhile. */
    internal suspend fun refresh() {
        val names =
            try {
                repository.branches().filterNot { it.current }.map { it.name }
            } catch (_: GitException) {
                emptyList()
            }
        stateFlow.update { it.copy(candidates = names) }
        compute()
    }

    private fun pending(ref: String): Loadable<OperationPreview>? = if (ref.isBlank()) null else Loadable.Loading

    private fun recompute() {
        previewJob?.cancel()
        previewJob = workspace.scope.launch { compute() }
    }

    private suspend fun compute() {
        val form = stateFlow.value
        val ref = form.ref.trim()
        if (ref.isEmpty()) return
        val preview = previewOf(form.kind, ref)
        // The form may have changed while Git was working; an answer to an old question is dropped.
        stateFlow.update { if (it.kind == form.kind && it.ref.trim() == ref) it.copy(preview = preview) else it }
    }

    private suspend fun previewOf(
        kind: OperationKind,
        ref: String,
    ): Loadable<OperationPreview> {
        val known = loadable { repository.commitExists(ref) }
        if (known is Loadable.Failed) return known
        if (known.valueOrNull != true) {
            val error = UserError(GitErrorKind.InvalidName, "No branch or commit named \"$ref\"", UNKNOWN_REF)
            return Loadable.Failed(error)
        }
        return loadable {
            if (kind == OperationKind.Rebase) {
                OperationPreview.Rebase(repository.rebasePreview(ref))
            } else {
                OperationPreview.Merge(repository.mergePreview(ref))
            }
        }
    }

    companion object {
        val STARTABLE = listOf(OperationKind.Merge, OperationKind.Rebase)
        const val UNKNOWN_REF = "Pick a branch from the list, or enter a tag or a commit hash."

        fun upToDateText(form: OperationForm): String =
            if (form.kind == OperationKind.Rebase) {
                "Already up to date: the current branch is already based on ${form.ref.trim()}."
            } else {
                "Already up to date: the current branch already contains ${form.ref.trim()}."
            }
    }
}

/** The conflicted files of the operation in progress and the ways to resolve them. */
class ConflictResolver internal constructor(
    private val workspace: Workspace,
    private val dialogFlow: MutableStateFlow<OperationDialog?>,
    private val reload: suspend () -> Unit,
) {
    private val repository get() = workspace.repository
    private val filesFlow = MutableStateFlow<List<ConflictFile>>(emptyList())
    private val selectedFlow = MutableStateFlow<String?>(null)
    private val detailFlow = MutableStateFlow<Loadable<ConflictDetail>?>(null)
    private val conflictFlow = MutableStateFlow(0)
    private val toolFlow = MutableStateFlow<String?>(null)
    private var toolRead = false

    val files: StateFlow<List<ConflictFile>> = filesFlow.asStateFlow()
    val selectedPath: StateFlow<String?> = selectedFlow.asStateFlow()

    /** The selected file; null when there is none. */
    val detail: StateFlow<Loadable<ConflictDetail>?> = detailFlow.asStateFlow()

    /** Which conflict block of the selected file the keyboard acts on, counting from zero. */
    val selectedConflict: StateFlow<Int> = conflictFlow.asStateFlow()

    /** The name of the merge tool Git is configured with; null hides the action. */
    val mergeTool: StateFlow<String?> = toolFlow.asStateFlow()

    val unresolved: Int get() = filesFlow.value.count { !it.resolved }

    private val shown: ConflictDetail? get() = detailFlow.value?.valueOrNull

    internal suspend fun show(files: List<ConflictFile>) {
        filesFlow.value = files
        val wanted = selectedFlow.value
        val file = files.firstOrNull { it.path == wanted } ?: files.firstOrNull { !it.resolved } ?: files.firstOrNull()
        selectedFlow.value = file?.path
        if (file == null) {
            detailFlow.value = null
        } else {
            if (shown?.file?.path != file.path) detailFlow.value = Loadable.Loading
            val fresh = loadable { read(file) }
            // Text typed while the file was being read must survive the refresh.
            detailFlow.update { now ->
                val typed = now?.valueOrNull?.takeIf { it.edited && it.file.path == file.path }
                if (typed == null) fresh else Loadable.Ready(typed.copy(file = file))
            }
        }
        conflictFlow.update { it.coerceIn(0, lastConflict()) }
        if (!toolRead) readTool()
    }

    internal fun clear() {
        filesFlow.value = emptyList()
        selectedFlow.value = null
        detailFlow.value = null
        conflictFlow.value = 0
    }

    /** Writes text typed into the result and not saved yet, so no action runs on a stale file. */
    internal fun writePending() {
        val detail = shown ?: return
        val text = detail.result
        if (!detail.edited || text == null) return
        repository.writeResolution(detail.file.path, text)
        detailFlow.value = Loadable.Ready(detail.copy(edited = false))
    }

    private suspend fun read(file: ConflictFile): ConflictDetail {
        val exists = repository.root.resolve(file.path).exists()
        val result = if (exists) repository.readWorktreeFile(file.path)?.takeUnless { NUL in it } else null
        val sides =
            if (exists && result == null) {
                emptyMap()
            } else {
                file.sides.sorted().associateWith { repository.conflictSide(file.path, it).orEmpty() }
            }
        return ConflictDetail(file, sides, result, exists, result?.let(ConflictText::parse).orEmpty())
    }

    private suspend fun readTool() {
        toolFlow.value =
            try {
                repository.configuredMergeTool()
            } catch (_: GitException) {
                null
            }
        toolRead = true
    }

    private fun lastConflict(): Int = maxOf(0, (shown?.conflicts?.size ?: 0) - 1)

    fun select(path: String): Job =
        workspace.scope.launch {
            if (shown?.edited == true) workspace.attempt(Task(SAVE, retry = false)) { writePending() }
            selectedFlow.value = path
            conflictFlow.value = 0
            reload()
        }

    /** Moves the file selection by [delta] rows; null when there is nowhere to go. */
    fun moveFile(delta: Int): Job? {
        val files = filesFlow.value
        val index = files.indexOfFirst { it.path == selectedFlow.value }
        val next = files.getOrNull(index + delta) ?: return null
        return select(next.path)
    }

    /** Moves to another conflict block of the selected file; false at either end. */
    fun moveConflict(delta: Int): Boolean {
        val next = conflictFlow.value + delta
        val count = shown?.conflicts?.size ?: 0
        if (next !in 0 until count) return false
        conflictFlow.value = next
        return true
    }

    fun selectConflict(index: Int) {
        conflictFlow.value = index.coerceIn(0, lastConflict())
    }

    /** Makes the whole file equal to one side. The file stays unresolved until it is marked. */
    fun takeSide(side: ConflictSide): Job {
        val detail = shown ?: return finished()
        dropEdit()
        val task = Task("Take ${side.label.lowercase()} for ${detail.file.path}", retry = false)
        return change(task) { repository.takeSide(detail.file, side) }
    }

    /** Replaces the [index]-th conflict block of the selected file with the lines of [sides], in order. */
    fun chooseConflict(
        index: Int,
        sides: List<ConflictSide>,
    ): Job {
        val detail = shown ?: return finished()
        val text = detail.result ?: return finished()
        val resolved = ConflictText.render(ConflictText.choose(ConflictText.parse(text), index, sides))
        // The rendered text already holds whatever was typed.
        dropEdit()
        val names = sides.joinToString(" then ") { it.label.lowercase() }
        return change(Task("Take $names in ${detail.file.path}", retry = false)) {
            repository.writeResolution(detail.file.path, resolved)
        }
    }

    /** Takes [side] for the selected conflict block; null when the file has none left. */
    fun takeForSelected(side: ConflictSide): Job? {
        if (shown?.conflicts.isNullOrEmpty()) return null
        return chooseConflict(conflictFlow.value, listOf(side))
    }

    /** Typing in the result. Nothing touches the file until an action or [saveResult] writes it. */
    fun editResult(text: String) {
        detailFlow.update { now ->
            val detail = now?.valueOrNull ?: return@update now
            Loadable.Ready(detail.copy(result = text, segments = ConflictText.parse(text), edited = true))
        }
        conflictFlow.update { it.coerceIn(0, lastConflict()) }
    }

    fun saveResult(): Job = change(Task(SAVE, retry = false)) { writePending() }

    /**
     * Stages [path] as resolved. A file that still has conflict markers is not staged; a dialog asks
     * first, because committing markers is almost never what is wanted.
     */
    fun markResolved(path: String): Job =
        workspace.scope.launch {
            val typed = shown?.takeIf { it.file.path == path }
            val text = if (typed != null) typed.result else repository.readWorktreeFile(path)
            val remaining = text?.let(ConflictText::conflictCount) ?: 0
            if (remaining > 0) dialogFlow.value = OperationDialog.MarkersRemain(path, remaining) else mark(path)
        }

    /** Stages the file of the open "markers remain" dialog anyway. */
    fun confirmMarkResolved(): Job {
        val asked = dialogFlow.value as? OperationDialog.MarkersRemain ?: return finished()
        dialogFlow.value = null
        return workspace.scope.launch { mark(asked.path) }
    }

    private suspend fun mark(path: String) {
        workspace.attempt(Task("Mark $path resolved", retry = false)) {
            writePending()
            repository.markResolved(path)
        }
        reload()
    }

    /** Takes a resolution back; the working-tree file is left as it is. */
    fun markUnresolved(path: String): Job =
        change(Task("Mark $path unresolved", retry = false)) { repository.markUnresolved(path) }

    /** Opens Git's configured merge tool on the selected file and waits for it to close. */
    fun runMergeTool(): Job {
        val path = selectedFlow.value ?: return finished()
        return change(Task("Merge tool for $path", retry = false)) {
            writePending()
            repository.runMergeTool(path)
        }
    }

    private fun dropEdit() =
        detailFlow.update { now -> now?.valueOrNull?.let { Loadable.Ready(it.copy(edited = false)) } ?: now }

    private fun change(
        task: Task,
        block: suspend () -> Unit,
    ): Job =
        workspace.scope.launch {
            workspace.attempt(task) { block() }
            reload()
        }

    private companion object {
        const val SAVE = "Save the result"
        const val NUL = '\u0000'
    }
}

/**
 * Merge and rebase from setup to finish, and the conflict resolver every stopped operation shares:
 * merge, rebase, cherry-pick, revert, and the conflicts a stash can leave behind.
 */
class OperationModel(
    val workspace: Workspace,
) {
    private val repository get() = workspace.repository
    private val reloading = Mutex()
    private val modeFlow = MutableStateFlow<OperationMode>(OperationMode.Loading)
    private val errorFlow = MutableStateFlow<UserError?>(null)
    private val messageFlow = MutableStateFlow("")
    private val dialogFlow = MutableStateFlow<OperationDialog?>(null)
    private var messageOwner: Any? = null

    val mode: StateFlow<OperationMode> = modeFlow.asStateFlow()

    /** A failed refresh while the resolver is open: the resolver stays, with Abort, and this is shown. */
    val refreshError: StateFlow<UserError?> = errorFlow.asStateFlow()

    /** The message of the commit that concludes a merge; other operations keep the one Git prepared. */
    val message: StateFlow<String> = messageFlow.asStateFlow()
    val dialog: StateFlow<OperationDialog?> = dialogFlow.asStateFlow()
    val form = OperationSetup(workspace)
    val resolver = ConflictResolver(workspace, dialogFlow, ::reload)

    fun load(): Job = workspace.scope.launch { reload() }

    /**
     * Opens the screen for [kind] with [ref] as the other side. While an operation is in progress the
     * resolver is shown instead, whatever was asked for.
     */
    fun setup(
        kind: OperationKind,
        ref: String?,
    ): Job {
        form.reset(kind, ref.orEmpty())
        // A resolver kept open after stash conflicts must not survive leaving and coming back.
        if (lingering()) resolver.clear()
        return load()
    }

    // One reload at a time: a slow one that started earlier must not overwrite a newer answer.
    private suspend fun reload() =
        reloading.withLock {
            when (val read = loadable { repository.operationState() to repository.conflictFiles() }) {
                is Loadable.Ready -> {
                    errorFlow.value = null
                    show(read.value.first, read.value.second)
                }

                is Loadable.Failed -> {
                    if (modeFlow.value is OperationMode.Resolving) {
                        errorFlow.value = read.error
                    } else {
                        modeFlow.value = OperationMode.Failed(read.error)
                    }
                }

                Loadable.Loading -> {}
            }
        }

    private suspend fun show(
        state: OperationState?,
        files: List<ConflictFile>,
    ) {
        when {
            state != null || files.any { !it.resolved } -> {
                adoptMessage(state)
                modeFlow.value = OperationMode.Resolving(state)
                resolver.show(files)
            }

            // Git forgets stash conflicts once the last file is staged; the list stays until the user leaves.
            lingering() -> {
                resolver.show(resolver.files.value.map { it.copy(resolved = true) })
            }

            else -> {
                resolver.clear()
                messageOwner = null
                modeFlow.value = OperationMode.Setup
                form.refresh()
            }
        }
    }

    /** Takes Git's prepared message when another step begins, and keeps what was typed otherwise. */
    private fun adoptMessage(state: OperationState?) {
        val owner = state?.let { Triple(it.kind, it.subject, it.step) }
        if (owner == messageOwner) return
        messageOwner = owner
        messageFlow.value = state?.message.orEmpty()
    }

    private fun lingering(): Boolean =
        modeFlow.value == OperationMode.Resolving(null) && resolver.files.value.isNotEmpty()

    private fun inProgress(): Boolean =
        workspace.operation.value != null || workspace.status.value.valueOrNull
            ?.hasConflicts == true || lingering()

    fun setMessage(text: String) {
        messageFlow.value = text
    }

    fun dismiss() {
        dialogFlow.value = null
    }

    /** What "ours", "theirs" and "base" stand for in the operation in progress. */
    fun meaning(side: ConflictSide): String {
        val kind = (modeFlow.value as? OperationMode.Resolving)?.state?.kind
        return when (side) {
            ConflictSide.Base -> BASE_MEANING
            ConflictSide.Ours -> kind?.oursMeaning ?: STASH_OURS
            ConflictSide.Theirs -> kind?.theirsMeaning ?: STASH_THEIRS
        }
    }

    /** One line for the palette: what is in progress, or null. */
    fun summary(): String? {
        val state = workspace.operation.value
        return when {
            state != null -> listOfNotNull("${state.kind.label} in progress", state.progress).joinToString(", ")
            inProgress() -> STASH_LABEL
            else -> null
        }
    }

    fun resolverAvailability(): Availability = Availability.unless(!inProgress(), NOTHING_IN_PROGRESS)

    /** Starting another merge or rebase has to wait for the one in progress. */
    fun setupAvailability(): Availability = Availability.unless(inProgress(), FINISH_FIRST)

    fun continueAvailability(): Availability =
        when {
            !inProgress() -> Availability.disabled(NOTHING_IN_PROGRESS)

            workspace.status.value.valueOrNull
                ?.hasConflicts == true -> Availability.disabled(UNRESOLVED)

            else -> Availability.Enabled
        }

    fun skipAvailability(): Availability {
        val state = workspace.operation.value
        return when {
            state == null -> Availability.disabled(NOTHING_IN_PROGRESS)
            !state.kind.canSkip -> Availability.disabled("A ${state.kind.verb} has no step to skip.")
            else -> Availability.Enabled
        }
    }

    /** Starts the merge or rebase of the setup form. */
    fun start(): Job =
        workspace.scope.launch {
            reload()
            val plan = form.state.value
            val ref = plan.ref.trim()
            val resolving = modeFlow.value is OperationMode.Resolving
            val blocked = if (resolving) Availability.disabled(FINISH_FIRST) else form.startAvailability()
            if (!blocked.enabled) {
                workspace.notifier.warning("Cannot start the ${plan.kind.verb}", blocked.reason.orEmpty())
            } else if (plan.kind == OperationKind.Rebase) {
                advance(plan.kind, "Rebase onto $ref") { repository.rebase(ref) }
            } else {
                advance(plan.kind, "Merge $ref") { repository.merge(ref, plan.noFastForward) }
            }
        }

    /** Concludes the current step. After stash conflicts there is no step: it just leaves the resolver. */
    fun continueOperation(): Job =
        workspace.scope.launch {
            reload()
            val mode = modeFlow.value as? OperationMode.Resolving
            val state = mode?.state
            when {
                mode == null -> {
                    workspace.notifier.warning("Nothing to continue", NOTHING_IN_PROGRESS)
                }

                resolver.unresolved > 0 -> {
                    workspace.notifier.warning("Cannot continue yet", UNRESOLVED)
                }

                state == null -> {
                    leave()
                }

                else -> {
                    val message = messageFlow.value.takeIf { state.kind == OperationKind.Merge }
                    advance(state.kind, "Continue ${state.kind.verb}") { repository.continueOperation(state, message) }
                }
            }
        }

    /** Drops the commit the operation stopped on and goes on with the next one. */
    fun skip(): Job =
        workspace.scope.launch {
            reload()
            val state = (modeFlow.value as? OperationMode.Resolving)?.state
            if (state == null || !state.kind.canSkip) {
                workspace.notifier.warning("Nothing to skip", skipAvailability().reason ?: NOTHING_IN_PROGRESS)
            } else {
                // The commit is dropped, and what was typed for it with it.
                resolver.clear()
                advance(state.kind, "Skip this commit") { repository.skipOperation(state) }
            }
        }

    /** Opens the confirmation. Nothing is aborted until it is confirmed. */
    fun askAbort() {
        val mode = modeFlow.value as? OperationMode.Resolving
        if (mode == null && !inProgress()) {
            workspace.notifier.warning("Nothing to abort", NOTHING_IN_PROGRESS)
        } else {
            dialogFlow.value = OperationDialog.Abort(mode?.state?.kind ?: workspace.operation.value?.kind)
        }
    }

    /** Puts the repository back where it was before the operation; every resolution made so far is lost. */
    fun abort(): Job {
        dismiss()
        return workspace.scope.launch {
            reload()
            val mode = modeFlow.value as? OperationMode.Resolving
            if (mode == null) {
                workspace.notifier.warning("Nothing to abort", NOTHING_IN_PROGRESS)
                return@launch
            }
            val label = mode.state?.kind?.label ?: STASH_LABEL
            val aborted =
                workspace.attempt(Task("Abort", success = "$label aborted", retry = false)) {
                    val state = mode.state
                    if (state == null) repository.abortStashApply() else repository.abortOperation(state)
                }
            if (aborted) {
                resolver.clear()
                workspace.navigate(Destination.Changes)
            }
            reload()
        }
    }

    private suspend fun leave() {
        resolver.clear()
        workspace.notifier.success("All conflicts are resolved", LEFT_STAGED)
        workspace.navigate(Destination.Changes)
        reload()
    }

    /** Runs one step of an operation and reports where it left the repository. */
    private suspend fun advance(
        kind: OperationKind,
        title: String,
        step: suspend () -> Unit,
    ) {
        var stopped = false
        val worked =
            workspace.attempt(Task(title, retry = false)) {
                resolver.writePending()
                stopped = repository.stopsForConflicts(step)
            }
        reload()
        when {
            stopped -> {
                workspace.notifier.warning("${kind.label} stopped for conflicts", STOPPED)
            }

            worked && modeFlow.value !is OperationMode.Resolving -> {
                workspace.notifier.success("${kind.label} finished")
                workspace.navigate(Destination.History())
            }
        }
    }

    companion object {
        const val NOTHING_IN_PROGRESS = "No merge, rebase, cherry-pick or revert is in progress."
        const val UNRESOLVED = "Some files still have conflicts. Resolve every file first."
        const val STOPPED = "Resolve the conflicted files, then continue. Abort puts everything back."
        const val FINISH_FIRST = "Finish or abort the operation in progress first."
        const val LEFT_STAGED = "The changes are staged; commit them when you are ready."
        const val STASH_LABEL = "Stash conflicts"
        const val STASH_OURS = "your files as they were before the stash was applied"
        const val STASH_THEIRS = "the stashed changes"
        const val BASE_MEANING = "the common ancestor of both sides"
    }
}

private fun finished(): Job = Job().apply { complete() }

/**
 * Runs a step that may stop for conflicts and tells whether it did. Stopping is an expected outcome of a
 * merge or rebase, not a failure, so it is judged by the repository's state rather than by Git's wording.
 */
private suspend fun Repository.stopsForConflicts(step: suspend () -> Unit): Boolean =
    try {
        step()
        false
    } catch (e: GitException) {
        if (conflictFiles().none { !it.resolved }) throw e
        true
    }

/** The palette entries of merge, rebase and the resolver. */
fun operationCommands(model: OperationModel): List<Command> {
    val workspace = model.workspace
    return listOf(
        Command(
            "operation.resolver",
            "Open conflict resolver",
            context = model::summary,
            availability = model::resolverAvailability,
        ) { workspace.navigate(Destination.Operation()) },
        Command(
            "operation.continue",
            "Continue the operation in progress",
            action = KeyAction.ContinueOperation,
            context = model::summary,
            availability = model::continueAvailability,
        ) { model.continueOperation() },
        Command(
            "operation.skip",
            "Skip the current commit",
            context = model::summary,
            availability = model::skipAvailability,
        ) { model.skip() },
        Command(
            "operation.abort",
            "Abort the operation in progress…",
            context = model::summary,
            availability = model::resolverAvailability,
        ) { model.askAbort() },
        Command(
            "operation.merge",
            "Merge a branch into the current branch…",
            availability = model::setupAvailability,
        ) { workspace.navigate(Destination.Operation(OperationKind.Merge)) },
        Command(
            "operation.rebase",
            "Rebase the current branch…",
            availability = model::setupAvailability,
        ) { workspace.navigate(Destination.Operation(OperationKind.Rebase)) },
    )
}
