package keel.core

import keel.git.Git
import keel.git.GitErrorKind
import keel.git.GitException
import keel.git.GitVersion
import keel.git.OpenResult
import keel.git.Repository
import keel.git.version
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.nio.file.Path

/** The application-wide services every screen shares. */
class AppContext(
    val paths: AppPaths,
    val scope: CoroutineScope,
    val notifier: Notifier = Notifier(scope),
    /** Builds the Git runner for a binary path; tests pass one with an isolated configuration. */
    private val gitFor: (String) -> Git = { Git(it) },
) {
    private val warn: (String) -> Unit = { notifier.warning("Keel could not use one of its files", it) }
    val settings: Store<Settings> = settingsStore(paths, warn)
    val session: Store<Session> = sessionStore(paths, warn)
    val recents: RecentsStore = RecentsStore(paths, warn)
    val drafts: DraftStore = DraftStore(paths, warn)

    /** The Git binary chosen in Settings, or the one on PATH. */
    fun git(): Git = gitFor(settings.current.gitPath?.takeIf { it.isNotBlank() } ?: Git.DEFAULT_EXECUTABLE)

    companion object {
        /**
         * An unexpected exception in one operation is reported and must not take the application down
         * with it.
         */
        fun crashHandler(notifier: () -> Notifier?): CoroutineExceptionHandler =
            CoroutineExceptionHandler { _, error ->
                notifier()?.post(
                    Severity.Error,
                    "Something went wrong inside Keel",
                    "The operation was stopped. Your repository was not changed by this error.",
                    detail = error.stackTraceToString(),
                )
            }
    }
}

/** The result of asking to open, clone or create a repository. */
sealed interface OpenOutcome {
    /** [existing] is true when the repository was already open and its window was brought forward. */
    data class Opened(
        val workspace: Workspace,
        val existing: Boolean = false,
    ) : OpenOutcome

    data class Failed(
        val error: UserError,
    ) : OpenOutcome
}

/**
 * The application: which repositories are open, whether the picker is showing, and the Git check.
 *
 * One [Workspace] is one window. With no workspace open the picker is always shown, so the user is
 * never left looking at a blank window.
 */
class AppModel(
    val context: AppContext,
) {
    private val scope get() = context.scope
    private val open = MutableStateFlow<List<Workspace>>(emptyList())
    private val picker = MutableStateFlow(true)
    private val check = MutableStateFlow<Loadable<GitVersion>>(Loadable.Loading)
    private val focusRequests = MutableSharedFlow<Workspace>(extraBufferCapacity = 1)

    val workspaces: StateFlow<List<Workspace>> = open.asStateFlow()
    val pickerVisible: StateFlow<Boolean> = picker.asStateFlow()

    /** The installed Git: still probing, usable, or missing or too old (with what to do about it). */
    val gitCheck: StateFlow<Loadable<GitVersion>> = check.asStateFlow()

    /** Emits the workspace whose window should come to the front. */
    val focus: SharedFlow<Workspace> = focusRequests.asSharedFlow()

    fun checkGit(): Job =
        scope.launch {
            check.value = Loadable.Loading
            check.value = probeGit()
        }

    fun showPicker() {
        picker.value = true
    }

    /** Hides the picker, unless that would leave no window at all. */
    fun hidePicker() {
        if (open.value.isNotEmpty()) picker.value = false
    }

    /**
     * Opens the repository containing [path].
     *
     * A repository that is already open is brought forward instead, unless [newWindow] asks for a
     * second window on it.
     */
    suspend fun open(
        path: Path,
        newWindow: Boolean = false,
    ): OpenOutcome =
        when (val result = openRepository(path)) {
            is OpenOutcome.Failed -> {
                result
            }

            is OpenOutcome.Opened -> {
                val root = result.workspace.repository.root
                val existing = open.value.firstOrNull { it.repository.root == root }.takeIf { !newWindow }
                if (existing != null) {
                    result.workspace.close()
                    focusRequests.tryEmit(existing)
                    picker.value = false
                    OpenOutcome.Opened(existing, existing = true)
                } else {
                    show(result.workspace)
                }
            }
        }

    /** Clones [url] into [destination] and opens the result. [onProgress] gets Git's progress lines. */
    suspend fun clone(
        url: String,
        destination: Path,
        onProgress: (String) -> Unit = {},
    ): OpenOutcome =
        guarded {
            show(Workspace(Repository.clone(url.trim(), destination, context.git(), onProgress), context))
        }

    /** Initializes a new repository at [path] and opens it. */
    suspend fun create(
        path: Path,
        initialBranch: String? = null,
    ): OpenOutcome = guarded { show(Workspace(Repository.init(path, initialBranch, context.git()), context)) }

    fun close(workspace: Workspace) {
        workspace.close()
        open.update { list -> list.filter { it !== workspace } }
        if (open.value.isEmpty()) picker.value = true
    }

    private suspend fun probeGit(): Loadable<GitVersion> =
        try {
            val version = context.git().version()
            when {
                version == null -> Loadable.Failed(gitProblem("The configured program is not Git", NOT_GIT))
                !version.supported -> Loadable.Failed(gitProblem("Git is too old", "${version.raw}. $TOO_OLD"))
                else -> Loadable.Ready(version)
            }
        } catch (e: GitException) {
            Loadable.Failed(e.toUserError())
        }

    private fun gitProblem(
        title: String,
        advice: String,
    ) = UserError(GitErrorKind.GitMissing, title, advice)

    private suspend fun openRepository(path: Path): OpenOutcome =
        guarded {
            when (val result = Repository.open(path, context.git())) {
                is OpenResult.Opened -> {
                    OpenOutcome.Opened(Workspace(result.repository, context))
                }

                is OpenResult.Missing -> {
                    failure(GitErrorKind.PathMissing, "The folder no longer exists", MISSING)
                }

                is OpenResult.NotARepository -> {
                    failure(GitErrorKind.NotARepository, "This folder is not a Git repository", NOT_A_REPOSITORY)
                }

                is OpenResult.PermissionDenied -> {
                    failure(GitErrorKind.PermissionDenied, "Permission denied", NO_ACCESS)
                }
            }
        }

    private fun failure(
        kind: GitErrorKind,
        title: String,
        advice: String,
    ) = OpenOutcome.Failed(UserError(kind, title, advice))

    private suspend fun guarded(block: suspend () -> OpenOutcome): OpenOutcome =
        try {
            block()
        } catch (e: GitException) {
            OpenOutcome.Failed(e.toUserError())
        } catch (e: IOException) {
            OpenOutcome.Failed(e.toUserError())
        }

    private fun show(workspace: Workspace): OpenOutcome {
        open.update { it + workspace }
        context.recents.touch(workspace.repository.root.toString())
        picker.value = false
        workspace.refreshAsync()
        return OpenOutcome.Opened(workspace)
    }

    companion object {
        const val NOT_GIT = "Set the path to a Git binary in Settings."
        const val TOO_OLD =
            "Keel needs Git ${GitVersion.MIN_MAJOR}.${GitVersion.MIN_MINOR} or newer. Update Git, or point " +
                "Settings at a newer binary."
        const val MISSING = "Forget this entry, or point it at the folder's new location."
        const val NOT_A_REPOSITORY = "Open another folder, or create a repository there."
        const val NO_ACCESS = "Check that you can read this folder."
    }
}
