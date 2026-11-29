package keel.core

import keel.git.ConfigScope
import keel.git.Git
import keel.git.GitErrorKind
import keel.git.GitException
import keel.git.GitVersion
import keel.git.Identity
import keel.git.OpenResult
import keel.git.Redactor
import keel.git.Repository
import keel.git.globalIdentity
import keel.git.setConfig
import keel.git.status
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.time.Instant

/** One known repository as the picker lists it. */
data class RepositoryEntry(
    val recent: RecentRepository,
    /** The folder is gone: moved, deleted, or on a drive that is not connected. */
    val missing: Boolean = false,
) {
    val path: String get() = recent.path
    val name: String get() = recent.name
    val pinned: Boolean get() = recent.pinned

    /** Null for an entry that was added but never opened. */
    val lastOpened: Instant? get() = recent.lastOpened.takeIf { it > 0 }?.let(Instant::ofEpochMilli)
}

/** What the picker reads about the selected repository; only one `git status`, so it stays cheap. */
data class RepositoryDetail(
    val path: String,
    /** Null when HEAD is detached. */
    val branch: String?,
    val dirty: Boolean,
)

/** A failure to open or relocate. [path] is the list row it belongs to, or null for a folder not listed. */
data class PickerFailure(
    val path: String?,
    val error: UserError,
)

/** Where the clone or create dialog stands. */
data class FormStatus(
    val running: Boolean = false,
    val progress: String = "",
    val error: UserError? = null,
)

sealed interface PickerDialog {
    /** Answered by the operating system's folder picker, not by a dialog Keel draws. */
    sealed interface Folder : PickerDialog {
        val title: String
    }

    data object OpenFolder : Folder {
        override val title = "Open repository"
    }

    /** Re-points [entry], whose folder moved, at its new location. */
    data class Locate(
        val entry: RepositoryEntry,
    ) : Folder {
        override val title = "Locate ${entry.name}"
    }

    data object CloneLocation : Folder {
        override val title = "Default clone location"
    }

    data object Clone : PickerDialog

    data object Create : PickerDialog

    data class Forget(
        val entry: RepositoryEntry,
    ) : PickerDialog
}

/**
 * The welcome screen and repository picker: the known repositories, opening, cloning and creating one,
 * and the first-run checks.
 *
 * It belongs to the application rather than to a workspace, because it is what is on screen when no
 * repository is open.
 */
class PickerModel(
    val app: AppModel,
) {
    private val context get() = app.context
    private val scope get() = context.scope
    private val entryFlow = MutableStateFlow<Loadable<List<RepositoryEntry>>>(Loadable.Loading)
    private val queryFlow = MutableStateFlow("")
    private val rowFlow = MutableStateFlow<List<RepositoryEntry>>(emptyList())
    private val selectedFlow = MutableStateFlow<String?>(null)
    private val detailFlow = MutableStateFlow<RepositoryDetail?>(null)
    private val busyFlow = MutableStateFlow<String?>(null)
    private val failureFlow = MutableStateFlow<PickerFailure?>(null)
    private val formFlow = MutableStateFlow(FormStatus())
    private val dialogFlow = MutableStateFlow<PickerDialog?>(null)
    private val identityFlow = MutableStateFlow<Loadable<Identity>>(Loadable.Loading)
    private val identityErrorFlow = MutableStateFlow<String?>(null)
    private var formJob: Job? = null
    private var detailJob: Job? = null
    private var gitChecked = false

    /** Every known repository, with missing folders marked. */
    val entries: StateFlow<Loadable<List<RepositoryEntry>>> = entryFlow.asStateFlow()
    val query: StateFlow<String> = queryFlow.asStateFlow()

    /** The entries matching [query], pinned ones first: the order they are shown and stepped through. */
    val rows: StateFlow<List<RepositoryEntry>> = rowFlow.asStateFlow()

    /** The path of the selected row. */
    val selected: StateFlow<String?> = selectedFlow.asStateFlow()

    /** Branch and dirty state of the selected repository; null while unknown or unreadable. */
    val detail: StateFlow<RepositoryDetail?> = detailFlow.asStateFlow()

    /** What the picker is waiting for ("Opening keel"), or null when idle. */
    val busy: StateFlow<String?> = busyFlow.asStateFlow()
    val failure: StateFlow<PickerFailure?> = failureFlow.asStateFlow()

    /** Progress and outcome of the clone or create dialog. */
    val form: StateFlow<FormStatus> = formFlow.asStateFlow()
    val dialog: StateFlow<PickerDialog?> = dialogFlow.asStateFlow()

    /** The global Git identity, for the first-run check. */
    val identity: StateFlow<Loadable<Identity>> = identityFlow.asStateFlow()
    val identityError: StateFlow<String?> = identityErrorFlow.asStateFlow()
    val gitCheck: StateFlow<Loadable<GitVersion>> get() = app.gitCheck
    val session: StateFlow<Session> get() = context.session.value
    val settings: StateFlow<Settings> get() = context.settings.value

    val selectedEntry: RepositoryEntry? get() = rowFlow.value.firstOrNull { it.path == selectedFlow.value }

    /** Re-reads the list. The first call also probes Git and reads the identity. */
    fun load(): Job =
        scope.launch {
            refresh()
            if (!gitChecked) {
                gitChecked = true
                probe()
            }
        }

    /** Runs the Git check again, after the user installed Git or fixed the path. */
    fun checkGit(): Job = scope.launch { probe() }

    fun setQuery(text: String) {
        queryFlow.value = text
        publish()
    }

    fun select(path: String?) {
        if (selectedFlow.value == path) return
        selectedFlow.value = path
        loadDetail()
    }

    /** Moves the selection by [delta] rows, stopping at the ends. */
    fun move(delta: Int) {
        val rows = rowFlow.value
        if (rows.isEmpty()) return
        val index = rows.indexOfFirst { it.path == selectedFlow.value }
        select(rows[(index + delta).coerceIn(0, rows.lastIndex)].path)
    }

    /** The default action: open the selected repository, or ask for a folder when there is none. */
    fun activate(): Job? {
        val entry = selectedEntry
        if (entry == null) ask(PickerDialog.OpenFolder)
        return entry?.let { open(it.path) }
    }

    /** Opens [dialog], replacing the one that is open; a clone still running in it is stopped. */
    fun ask(dialog: PickerDialog) {
        // The picker is its own window; a command may be asking from a workspace window.
        app.showPicker()
        stopForm()
        formFlow.value = FormStatus()
        dialogFlow.value = dialog
    }

    /** Closes the dialog; a clone still running is stopped, as closing its dialog means "cancel". */
    fun dismiss() {
        stopForm()
        dialogFlow.value = null
    }

    fun dismissFailure() {
        failureFlow.value = null
    }

    /** The answer to a [PickerDialog.Folder] request; null when the user cancelled the folder picker. */
    fun folderChosen(path: Path?): Job? {
        val request = dialogFlow.value as? PickerDialog.Folder ?: return null
        dialogFlow.value = null
        if (path == null) return null
        return when (request) {
            is PickerDialog.OpenFolder -> {
                open(path.toString())
            }

            is PickerDialog.Locate -> {
                relocate(request.entry, path)
            }

            is PickerDialog.CloneLocation -> {
                setCloneDirectory(path.toString())
                null
            }
        }
    }

    /**
     * Opens the repository containing [path]. One that is already open is brought forward instead,
     * unless [newWindow] asks for a second window.
     */
    fun open(
        path: String,
        newWindow: Boolean = false,
    ): Job =
        scope.launch {
            failureFlow.value = null
            val folder = pathOf(path)
            if (folder == null) {
                failureFlow.value = failure(path, GitErrorKind.PathMissing, INVALID_PATH)
                return@launch
            }
            busyFlow.value = "Opening ${folder.fileName ?: folder}"
            val outcome =
                try {
                    app.open(folder, newWindow)
                } finally {
                    busyFlow.value = null
                }
            if (outcome is OpenOutcome.Failed) {
                failureFlow.value = PickerFailure(path, outcome.error)
                // The failure is shown in the picker, which a palette command may have left hidden.
                app.showPicker()
            }
            refresh()
        }

    fun togglePin(entry: RepositoryEntry): Job {
        context.recents.setPinned(entry.path, !entry.pinned)
        return load()
    }

    /** Removes [entry] from the list. The folder on disk is not touched. */
    fun forget(entry: RepositoryEntry): Job {
        context.recents.remove(entry.path)
        if (failureFlow.value?.path == entry.path) failureFlow.value = null
        dialogFlow.value = null
        return load()
    }

    /** Points [entry] at [to], provided a repository is really there. */
    fun relocate(
        entry: RepositoryEntry,
        to: Path,
    ): Job =
        scope.launch {
            failureFlow.value = null
            try {
                when (val result = Repository.open(to, context.git())) {
                    is OpenResult.Opened -> context.recents.relocate(entry.path, result.repository.root.toString())
                    else -> failureFlow.value = failure(entry.path, GitErrorKind.NotARepository, NOT_THE_REPOSITORY)
                }
            } catch (e: GitException) {
                failureFlow.value = PickerFailure(entry.path, e.toUserError())
            }
            refresh()
        }

    /** Clones [url] into the folder [destination] and opens it. Progress and failure go to [form]. */
    fun clone(
        url: String,
        destination: String,
    ): Job =
        submit(cloneProblem(url, destination), STARTING_CLONE) {
            app.clone(url, Path.of(destination.trim())) { line ->
                formFlow.update { it.copy(progress = Redactor.redact(line)) }
            }
        }

    /** Stops the clone that is running; the dialog stays open so the user can change something and retry. */
    fun cancelClone() {
        formJob?.cancel()
    }

    /** Initializes a repository in the folder [path], creating the folder if needed, and opens it. */
    fun create(path: String): Job = submit(createProblem(path), STARTING_CREATE) { app.create(Path.of(path.trim())) }

    /** Where a clone goes when the user has not said: the default clone location, or the home folder. */
    fun defaultCloneParent(): String =
        context.settings.current.cloneDirectory ?: System.getProperty("user.home").orEmpty()

    /** Saves the global Git identity that commits are made with. */
    fun saveIdentity(
        name: String,
        email: String,
    ): Job =
        scope.launch {
            val problem =
                when {
                    name.isBlank() -> "Enter your name."
                    email.isBlank() -> "Enter your email address."
                    else -> GitSetting.UserEmail.problem(email.trim())
                }
            identityErrorFlow.value = problem
            if (problem != null) return@launch
            try {
                context.git().setConfig(null, GitSetting.UserName.key, name.trim(), ConfigScope.Global)
                context.git().setConfig(null, GitSetting.UserEmail.key, email.trim(), ConfigScope.Global)
            } catch (e: GitException) {
                val error = e.toUserError()
                identityErrorFlow.value = "${error.title}. ${error.advice}"
            }
            identityFlow.value = loadable { context.git().globalIdentity() }
        }

    /** Ends the first-run flow; later launches go straight to the picker. */
    fun finishFirstRun() = context.session.update { it.copy(firstRunDone = true) }

    fun setShowTips(show: Boolean) = context.settings.update { it.copy(showTips = show) }

    fun setCloneDirectory(path: String?) =
        context.settings.update { it.copy(cloneDirectory = path?.trim()?.takeIf(String::isNotEmpty)) }

    /** Stops a running clone without the "cancelled" note, which belongs to a dialog that stays open. */
    private fun stopForm() {
        val job = formJob
        formJob = null
        job?.cancel()
    }

    /** Runs a clone or create: reports a bad input at once, otherwise progress, then the outcome. */
    private fun submit(
        problem: String?,
        starting: String,
        work: suspend () -> OpenOutcome,
    ): Job {
        stopForm()
        if (problem != null) {
            formFlow.value = FormStatus(error = UserError(GitErrorKind.Unknown, problem, ""))
            return Job().apply { complete() }
        }
        formFlow.value = FormStatus(running = true, progress = starting)
        val job =
            scope.launch {
                try {
                    when (val outcome = work()) {
                        is OpenOutcome.Opened -> {
                            dialogFlow.value = null
                            formFlow.value = FormStatus()
                        }

                        is OpenOutcome.Failed -> {
                            formFlow.value = FormStatus(error = outcome.error)
                        }
                    }
                } catch (e: CancellationException) {
                    // Only the user's own "Cancel clone" leaves this job in place; then the dialog says so.
                    if (formJob === currentCoroutineContext()[Job]) formFlow.value = FormStatus(progress = CANCELLED)
                    throw e
                }
                refresh()
            }
        formJob = job
        return job
    }

    private suspend fun probe() {
        app.checkGit().join()
        identityFlow.value = loadable { context.git().globalIdentity() }
    }

    private suspend fun refresh() {
        val recents = context.recents.value.value
        val entries = withContext(Dispatchers.IO) { recents.map { RepositoryEntry(it, missing = !isFolder(it.path)) } }
        entryFlow.value = Loadable.Ready(entries)
        publish()
        loadDetail()
    }

    private fun publish() {
        val query = queryFlow.value.trim()
        val matching =
            entryFlow.value.valueOrNull.orEmpty().filter {
                query.isEmpty() || it.name.contains(query, ignoreCase = true) ||
                    it.path.contains(query, ignoreCase = true)
            }
        val rows = matching.filter { it.pinned } + matching.filterNot { it.pinned }
        rowFlow.value = rows
        if (rows.none { it.path == selectedFlow.value }) {
            // With no search the default is the repository used last, so Return reopens it.
            val fallback = if (query.isEmpty()) rows.maxByOrNull { it.recent.lastOpened } else rows.firstOrNull()
            selectedFlow.value = fallback?.path
        }
    }

    private fun loadDetail() {
        detailJob?.cancel()
        val entry = selectedEntry
        if (detailFlow.value?.path != entry?.path) detailFlow.value = null
        if (entry == null || entry.missing) return
        detailJob = scope.launch { detailFlow.value = readDetail(entry.path, context.git()) }
    }

    companion object {
        const val INVALID_PATH = "This is not a valid folder path."
        const val NOT_THE_REPOSITORY = "That folder is not a Git repository"
        const val FAILURE_ADVICE = "Choose another folder, or remove this entry from the list."
        const val STARTING_CLONE = "Starting clone"
        const val STARTING_CREATE = "Creating repository"
        const val CANCELLED = "Cancelled. Nothing was opened."
        private const val GIT_SUFFIX = ".git"

        /** The folder name Git itself would pick for [url]: its last path segment without `.git`. */
        fun repositoryNameFrom(url: String): String =
            url
                .trim()
                .trimEnd('/')
                .removeSuffix(GIT_SUFFIX)
                .substringAfterLast('/')
                .substringAfterLast(':')
                .substringAfterLast('\\')

        /** What stops a clone with these inputs, or null when it can start. */
        fun cloneProblem(
            url: String,
            destination: String,
        ): String? {
            val folder = pathOf(destination)
            return when {
                url.isBlank() -> "Enter the URL of the repository to clone."
                destination.isBlank() -> "Choose the folder to clone into."
                folder == null -> INVALID_PATH
                occupied(folder) -> "The destination already exists and is not an empty folder."
                else -> null
            }
        }

        fun createProblem(path: String): String? {
            val folder = pathOf(path)
            return when {
                path.isBlank() -> "Choose the folder for the new repository."
                folder == null -> INVALID_PATH
                Files.isRegularFile(folder) -> "A file with this name already exists."
                else -> null
            }
        }
    }
}

private suspend fun readDetail(
    path: String,
    git: Git,
): RepositoryDetail? =
    try {
        val folder = pathOf(path) ?: return null
        val opened = Repository.open(folder, git) as? OpenResult.Opened
        opened?.repository?.status()?.let { RepositoryDetail(path, it.branch.name, !it.clean) }
    } catch (_: GitException) {
        // The row still opens; the real error is shown when the user tries.
        null
    }

private fun failure(
    path: String?,
    kind: GitErrorKind,
    title: String,
) = PickerFailure(path, UserError(kind, title, PickerModel.FAILURE_ADVICE))

private fun isFolder(path: String): Boolean = pathOf(path)?.let(Files::isDirectory) ?: false

private fun occupied(folder: Path): Boolean =
    try {
        Files.exists(folder) && (!Files.isDirectory(folder) || Files.list(folder).use { it.findAny().isPresent })
    } catch (_: IOException) {
        // A folder that cannot be listed cannot be cloned into either.
        true
    }

private fun pathOf(text: String): Path? =
    try {
        text.trim().takeIf { it.isNotEmpty() }?.let(Path::of)
    } catch (_: InvalidPathException) {
        null
    }

/**
 * The picker's palette entries: open, clone and create, and one entry per known repository.
 *
 * Read each time the palette opens, so the repository list is the current one.
 */
fun pickerCommands(model: PickerModel): List<Command> {
    val actions =
        listOf(
            Command("repository.open", KeyAction.OpenRepository.title, action = KeyAction.OpenRepository) {
                model.ask(PickerDialog.OpenFolder)
            },
            Command("repository.clone", KeyAction.CloneRepository.title, action = KeyAction.CloneRepository) {
                model.ask(PickerDialog.Clone)
            },
            Command("repository.create", KeyAction.CreateRepository.title, action = KeyAction.CreateRepository) {
                model.ask(PickerDialog.Create)
            },
        )
    val repositories =
        model.app.context.recents.value.value.map { recent ->
            Command(
                id = "repository.open:${recent.path}",
                title = "Open ${recent.name}",
                category = CommandCategory.Repositories,
                context = { recent.path },
            ) { model.open(recent.path) }
        }
    return actions + repositories
}
