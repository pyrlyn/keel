package keel.core

import keel.git.BranchState
import keel.git.FetchOptions
import keel.git.GitErrorKind
import keel.git.GitException
import keel.git.PullStrategy
import keel.git.PushOptions
import keel.git.Remote
import keel.git.addRemote
import keel.git.configuredPullStrategy
import keel.git.fetch
import keel.git.lastFetched
import keel.git.pull
import keel.git.push
import keel.git.remotes
import keel.git.removeRemote
import keel.git.setRemoteUrls
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant

/** The per-action options of the sync panel. They last for the session; Git's own config is the default. */
data class SyncOptions(
    val prune: Boolean = false,
    /** Null uses `pull.rebase` from Git's configuration, and merge when that is not set. */
    val pullStrategy: PullStrategy? = null,
    val pushTags: Boolean = false,
)

/** One finished fetch, pull or push with Git's own output, for the activity area of the Remotes screen. */
data class SyncEvent(
    val title: String,
    val output: String,
    val ok: Boolean,
    val time: Instant,
)

/** The dialogs of fetch, pull, push and remote management. One is open at a time. */
sealed interface SyncDialog {
    /** The current branch has no upstream: pick the remote to push to and track. */
    data class Publish(
        val branch: String,
        val remotes: List<Remote>,
    ) : SyncDialog

    /** Local and remote history both moved and no pull strategy is configured. */
    data class ChooseStrategy(
        val ahead: Int,
        val behind: Int,
    ) : SyncDialog

    data class ForcePush(
        val remote: String,
        val branch: String,
    ) : SyncDialog

    data object AddRemote : SyncDialog

    data class EditRemote(
        val remote: Remote,
    ) : SyncDialog

    data class RemoveRemote(
        val remote: Remote,
    ) : SyncDialog
}

/** How publishing a branch is reported, wherever it is started from. */
internal fun publishTask(
    branch: String,
    remote: String,
) = Task("Publish $branch", success = "Published $branch to $remote", progress = true)

/** Pushes [branch] to [remote] and makes that its upstream. The Branches screen publishes through this too. */
internal suspend fun Workspace.publish(
    branch: String,
    remote: String,
): Boolean =
    attempt(publishTask(branch, remote)) { report ->
        repository.push(PushOptions(remote, branch, setUpstream = true), report)
    }

/** Remotes, and fetch, pull and push for the current branch. */
class SyncModel(
    val workspace: Workspace,
    private val clock: () -> Instant = Instant::now,
) {
    private val repository get() = workspace.repository
    private val remotesFlow = MutableStateFlow<Loadable<List<Remote>>>(Loadable.Loading)
    private val lastFetchedFlow = MutableStateFlow<Instant?>(null)
    private val optionsFlow = MutableStateFlow(SyncOptions())
    private val eventsFlow = MutableStateFlow<List<SyncEvent>>(emptyList())
    private val dialogFlow = MutableStateFlow<SyncDialog?>(null)

    val remotes: StateFlow<Loadable<List<Remote>>> = remotesFlow.asStateFlow()
    val lastFetched: StateFlow<Instant?> = lastFetchedFlow.asStateFlow()
    val options: StateFlow<SyncOptions> = optionsFlow.asStateFlow()

    /** Newest first. */
    val events: StateFlow<List<SyncEvent>> = eventsFlow.asStateFlow()
    val dialog: StateFlow<SyncDialog?> = dialogFlow.asStateFlow()

    /** The checked-out branch as the last status saw it; null until the first status arrives. */
    val branch: BranchState? get() =
        workspace.status.value.valueOrNull
            ?.branch

    fun load(): Job = workspace.scope.launch { reload() }

    private suspend fun reload() {
        remotesFlow.value = loadable { repository.remotes() }
        try {
            lastFetchedFlow.value = repository.lastFetched()
        } catch (_: GitException) {
            // The remotes failure above is already shown; the time simply stays as it was.
        } catch (_: IOException) {
            // Same: an unreadable FETCH_HEAD only means the time is unknown.
        }
    }

    /** The shortcuts work from any screen, so the status and the remotes may not have been read yet. */
    private suspend fun prepare() {
        if (workspace.status.value !is Loadable.Ready) workspace.refresh()
        if (remotesFlow.value !is Loadable.Ready) reload()
    }

    fun setOptions(options: SyncOptions) {
        optionsFlow.value = options
    }

    /** Opens a dialog of remote management: add, edit or remove. */
    fun ask(dialog: SyncDialog) {
        dialogFlow.value = dialog
    }

    fun dismiss() {
        dialogFlow.value = null
    }

    fun fetchAvailability(): Availability {
        val busy = workspace.busy.value
        val remotes = remotesFlow.value
        return when {
            busy != null -> Availability.disabled("$busy is still running.")
            remotes is Loadable.Ready && remotes.value.isEmpty() -> Availability.disabled(NO_REMOTES)
            else -> Availability.Enabled
        }
    }

    fun pullAvailability(): Availability {
        val remote = fetchAvailability()
        val branch = branch
        return when {
            !remote.enabled -> remote
            branch == null || branch.detached -> Availability.disabled(DETACHED)
            branch.upstream == null -> Availability.disabled(NO_UPSTREAM)
            else -> Availability.Enabled
        }
    }

    fun pushAvailability(): Availability {
        val remote = fetchAvailability()
        val branch = branch
        return when {
            !remote.enabled -> remote
            branch == null || branch.detached -> Availability.disabled(DETACHED)
            branch.unborn -> Availability.disabled(UNBORN)
            else -> Availability.Enabled
        }
    }

    /** Rewriting the remote branch only makes sense when there is one to rewrite. */
    fun forcePushAvailability(): Availability {
        val push = pushAvailability()
        return if (push.enabled && branch?.upstream == null) Availability.disabled(NO_UPSTREAM) else push
    }

    fun fetch(): Job =
        workspace.scope.launch {
            prepare()
            if (!allowed("Fetch", fetchAvailability())) return@launch
            run(Task("Fetch", success = "Fetched", progress = true)) { report ->
                repository.fetch(FetchOptions(prune = optionsFlow.value.prune), report)
            }
        }

    /**
     * Pulls the current branch. [strategy] overrides the option of the sync panel, which overrides Git's
     * `pull.rebase`. With none of them set, a branch that has diverged asks how to combine the two
     * histories instead of silently merging.
     */
    fun pull(strategy: PullStrategy? = null): Job {
        // An explicit strategy is the answer to the dialog that asked for one.
        if (strategy != null) dismiss()
        return workspace.scope.launch {
            prepare()
            if (!allowed("Pull", pullAvailability())) return@launch
            val chosen = strategy ?: optionsFlow.value.pullStrategy ?: configuredStrategy()
            val ahead = branch?.ahead ?: 0
            val behind = branch?.behind ?: 0
            if (chosen == null && ahead > 0 && behind > 0) {
                dialogFlow.value = SyncDialog.ChooseStrategy(ahead, behind)
            } else {
                val task = Task("Pull", success = "Pulled", progress = true, actions = ::rejectionActions)
                run(task) { report -> repository.pull(chosen ?: PullStrategy.Merge, report) }
            }
        }
    }

    private suspend fun configuredStrategy(): PullStrategy? =
        try {
            repository.configuredPullStrategy()
        } catch (_: GitException) {
            null
        }

    /** Pushes the current branch. Without an upstream it asks where to publish it. */
    fun push(): Job =
        workspace.scope.launch {
            prepare()
            if (!allowed("Push", pushAvailability())) return@launch
            val name = branch?.name ?: return@launch
            val upstream = branch?.upstream
            if (upstream == null) {
                dialogFlow.value = SyncDialog.Publish(name, remotesFlow.value.valueOrNull.orEmpty())
            } else {
                runPush(pushOptions(name, upstream, optionsFlow.value.pushTags))
            }
        }

    /** Pushes the current branch to [remote] and tracks it there. */
    fun publish(remote: String): Job {
        dismiss()
        return workspace.scope.launch {
            val name = branch?.name ?: return@launch
            val options = PushOptions(remote, name, setUpstream = true, tags = optionsFlow.value.pushTags)
            run(publishTask(name, remote)) { report -> repository.push(options, report) }
        }
    }

    /** Opens the confirmation for overwriting the remote branch. Nothing is pushed until it is confirmed. */
    fun askForcePush() {
        val name = branch?.name
        val upstream = branch?.upstream
        if (name == null || upstream == null) {
            workspace.notifier.warning("Force push is not available", forcePushAvailability().reason ?: NO_UPSTREAM)
        } else {
            dialogFlow.value = SyncDialog.ForcePush(upstream.substringBefore('/'), name)
        }
    }

    fun forcePush(): Job {
        dismiss()
        return workspace.scope.launch {
            val name = branch?.name ?: return@launch
            val upstream = branch?.upstream ?: return@launch
            runPush(pushOptions(name, upstream, optionsFlow.value.pushTags).copy(forceWithLease = true))
        }
    }

    private suspend fun runPush(options: PushOptions) {
        val title = if (options.forceWithLease) "Force push" else "Push"
        val task = Task(title, success = "Pushed to ${options.remote}", progress = true, actions = ::rejectionActions)
        run(task) { report -> repository.push(options, report) }
    }

    /** The next safe actions after a rejected push or a pull that could not combine the histories. */
    private fun rejectionActions(error: UserError): List<NoticeAction> {
        val history = NoticeAction(SHOW_HISTORY) { workspace.navigate(Destination.History()) }
        return when (error.kind) {
            GitErrorKind.NonFastForward -> {
                listOf(NoticeAction(PULL) { pull() }, NoticeAction(FORCE_PUSH) { askForcePush() }, history)
            }

            GitErrorKind.StaleLease -> {
                listOf(NoticeAction(FETCH) { fetch() }, history)
            }

            GitErrorKind.Diverged -> {
                listOf(history)
            }

            else -> {
                emptyList()
            }
        }
    }

    /** Runs a transfer, keeps Git's output for the activity area, and re-reads what the transfer changed. */
    private suspend fun run(
        task: Task,
        block: suspend (report: (String) -> Unit) -> String,
    ) {
        workspace.attempt(task) { report ->
            try {
                record(task.title, block(report).ifBlank { NO_OUTPUT }, ok = true)
            } catch (e: GitException) {
                val error = e.toUserError()
                val text = listOf(error.title, error.advice, error.detail).joinToString("\n").trim()
                record(task.title, text, ok = false)
                throw e
            } finally {
                // Inside the block, so a retry from the error toast refreshes the panel as well.
                withContext(NonCancellable) { reload() }
            }
        }
    }

    private fun record(
        title: String,
        output: String,
        ok: Boolean,
    ) = eventsFlow.update { (listOf(SyncEvent(title, output, ok, clock())) + it).take(MAX_EVENTS) }

    /** A shortcut can ask for something that is unavailable; say why instead of doing nothing. */
    private fun allowed(
        title: String,
        availability: Availability,
    ): Boolean {
        if (availability.enabled) return true
        val actions =
            if (availability.reason == NO_REMOTES) {
                listOf(NoticeAction(BranchesModel.OPEN_REMOTES) { workspace.navigate(Destination.Remotes) })
            } else {
                emptyList()
            }
        workspace.notifier.warning("$title is not available", availability.reason.orEmpty(), actions)
        return false
    }

    /** The problem with [name] as the name of a new remote, or null. */
    fun remoteNameError(name: String): String? {
        val trimmed = name.trim()
        val taken =
            remotesFlow.value.valueOrNull
                .orEmpty()
                .any { it.name == trimmed }
        return when {
            trimmed.isEmpty() -> "Enter a name for the remote."
            !REMOTE_NAME.matches(trimmed) -> "Use letters, digits, dots, dashes and underscores only."
            taken -> "A remote named \"$trimmed\" already exists."
            else -> null
        }
    }

    fun addRemote(
        name: String,
        url: String,
    ): Job {
        dismiss()
        val task = Task("Add remote ${name.trim()}", success = "Added remote ${name.trim()}")
        return edit(task) { repository.addRemote(name.trim(), url.trim()) }
    }

    /**
     * Changes a remote's URLs. A blank [fetchUrl] keeps the current one: the dialog cannot show a URL
     * that carries credentials, so it cannot hand it back either.
     */
    fun editRemote(
        remote: Remote,
        fetchUrl: String,
        pushUrl: String,
    ): Job {
        dismiss()
        val fetch = fetchUrl.trim().ifEmpty { remote.fetchUrl }
        val task = Task("Edit remote ${remote.name}", success = "Updated remote ${remote.name}")
        return edit(task) { repository.setRemoteUrls(remote.name, fetch, pushUrl.trim()) }
    }

    fun removeRemote(remote: Remote): Job {
        dismiss()
        val task = Task("Remove remote ${remote.name}", success = "Removed remote ${remote.name}")
        return edit(task) { repository.removeRemote(remote.name) }
    }

    private fun edit(
        task: Task,
        block: suspend () -> Unit,
    ): Job =
        workspace.scope.launch {
            workspace.attempt(task) { block() }
            reload()
        }

    companion object {
        const val MAX_EVENTS = 20
        const val NO_REMOTES = "This repository has no remote. Add one first."
        const val NO_UPSTREAM = "The current branch has no upstream. Push it once to set one."
        const val DETACHED = "No branch is checked out. Check out a branch first."
        const val UNBORN = "There is nothing to push yet. Make a first commit."
        const val NO_OUTPUT = "Done. Git printed nothing."
        const val PULL = "Pull"
        const val FETCH = "Fetch"
        const val FORCE_PUSH = "Force push with lease…"
        const val SHOW_HISTORY = "Show in History"
        private val REMOTE_NAME = Regex("""[A-Za-z0-9._-]+""")
    }
}

private fun pushOptions(
    name: String,
    upstream: String,
    tags: Boolean,
): PushOptions {
    val remoteBranch = upstream.substringAfter('/')
    // An upstream under another name needs the full refspec, or the push would create a new branch.
    val refspec = if (remoteBranch == name) name else "$name:$remoteBranch"
    return PushOptions(upstream.substringBefore('/'), refspec, tags = tags)
}

/** The palette entries and global shortcuts of fetch, pull and push. */
fun syncCommands(model: SyncModel): List<Command> {
    val branch = { model.branch?.name }
    return listOf(
        Command("sync.fetch", "Fetch", action = KeyAction.Fetch, availability = model::fetchAvailability) {
            model.fetch()
        },
        Command(
            "sync.pull",
            "Pull",
            action = KeyAction.Pull,
            context = branch,
            availability = model::pullAvailability,
        ) { model.pull() },
        Command(
            "sync.pull.merge",
            "Pull with merge",
            context = branch,
            availability = model::pullAvailability,
        ) { model.pull(PullStrategy.Merge) },
        Command(
            "sync.pull.rebase",
            "Pull with rebase",
            context = branch,
            availability = model::pullAvailability,
        ) { model.pull(PullStrategy.Rebase) },
        Command(
            "sync.push",
            "Push",
            action = KeyAction.Push,
            context = branch,
            availability = model::pushAvailability,
        ) { model.push() },
        Command(
            "sync.push.force",
            "Force push with lease…",
            context = branch,
            availability = model::forcePushAvailability,
        ) { model.askForcePush() },
        Command("sync.remote.add", "Add remote…") { model.ask(SyncDialog.AddRemote) },
    )
}
