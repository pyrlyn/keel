package keel.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import keel.core.Availability
import keel.core.ChromeText
import keel.core.KeyAction
import keel.core.Keys
import keel.core.Loadable
import keel.core.Severity
import keel.core.Shortcut
import keel.core.SyncDialog
import keel.core.SyncEvent
import keel.core.SyncModel
import keel.core.SyncOptions
import keel.core.TimeText
import keel.git.BranchState
import keel.git.HostUrl
import keel.git.PullStrategy
import keel.git.Remote

private const val ADD_REMOTE = "Add remote…"
private const val NO_REMOTES_HELP =
    "This repository only exists on this computer. Add a remote to fetch, pull and push."
private const val URL_HINT = "https://host/owner/repo.git or git@host:owner/repo.git"
private const val HIDDEN_URL =
    "The current URL contains credentials and is not shown. Leave the field empty to keep it."
private const val PUSH_URL_HELP = "Without a push URL of its own, the remote is pushed to at its fetch URL."
private const val NO_SYNC_ACTIVITY = "Nothing has run yet. The output of fetch, pull and push appears here."
private const val GIT_DEFAULT = "Git default"
private const val MERGE_HELP = "Merge keeps both histories and joins them with a merge commit."
private const val REBASE_HELP =
    "Rebase replays your commits on top of the upstream ones. It rewrites your local commits, " +
        "so avoid it for commits you have already shared."
private const val LEASE_HELP =
    "The lease is the safety catch: if the remote branch has changed since your last fetch, " +
        "the push is refused instead of overwriting work you have not seen."
private const val KEPT_BRANCHES =
    "Your local branches and their commits are not deleted. Branches that tracked this remote " +
        "simply stop tracking it."

/** `⌘Enter` confirms a sync dialog from wherever the focus is inside it. */
private val CONFIRM = Shortcut(Keys.ENTER, primary = true)

/** "1 commit", "3 commits": a count with its noun, for the sentences of the sync and merge screens. */
internal fun counted(
    count: Int,
    noun: String,
): String = if (count == 1) "1 $noun" else "$count ${noun}s"

/** The Remotes screen: the remotes of the repository beside the sync panel of the current branch. */
@Composable
fun RemotesScreen(
    model: SyncModel,
    modifier: Modifier = Modifier,
) {
    ReloadOnChange(model.workspace) { model.load() }
    val remotes by model.remotes.collectAsState()
    when (val state = remotes) {
        Loadable.Loading -> {
            LoadingState("Loading remotes…", modifier)
        }

        is Loadable.Failed -> {
            ErrorState(state.error, modifier, onRetry = { model.load() })
        }

        is Loadable.Ready -> {
            TwoPane(modifier, list = { RemoteList(model, state.value) }, detail = { SyncPanel(model) })
        }
    }
}

@Composable
private fun RemoteList(
    model: SyncModel,
    remotes: List<Remote>,
) {
    if (remotes.isEmpty()) {
        EmptyState("No remotes", message = NO_REMOTES_HELP) {
            PrimaryButton(ADD_REMOTE, { model.ask(SyncDialog.AddRemote) })
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        Toolbar {
            SectionHeader("Remotes", Modifier.weight(1f), count = remotes.size)
            PrimaryButton(ADD_REMOTE, { model.ask(SyncDialog.AddRemote) })
        }
        LazyColumn(Modifier.fillMaxSize().semantics { collectionInfo = CollectionInfo(remotes.size, 1) }) {
            items(remotes, key = { it.name }) { remote -> RemoteRow(model, remote) }
        }
    }
}

@Composable
private fun RemoteRow(
    model: SyncModel,
    remote: Remote,
) {
    val desktop = LocalDesktop.current
    val web = HostUrl.web(remote.fetchUrl)

    // The buttons repeat per remote, so each one names its remote for a screen reader.
    fun named(action: String) = Modifier.semantics { contentDescription = "$action remote ${remote.name}" }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Dimens.SpaceMd, vertical = Dimens.SpaceSm),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceXs),
    ) {
        Text(remote.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
        SelectionContainer {
            Column {
                Text("Fetch: ${remote.safeFetchUrl}", style = LocalCodeStyle.current)
                Text("Push: ${remote.safePushUrl}", style = LocalCodeStyle.current)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
            LinkButton("Edit…", { model.ask(SyncDialog.EditRemote(remote)) }, named("Edit"))
            if (web != null) LinkButton("Open on host", { desktop.browse(web) }, named("Open on host:"))
            LinkButton("Remove…", { model.ask(SyncDialog.RemoveRemote(remote)) }, named("Remove"))
        }
    }
}

/** Whether each sync action can run now, and why not. */
private data class SyncActions(
    val fetch: Availability,
    val pull: Availability,
    val push: Availability,
    val force: Availability,
) {
    /** One line per distinct reason, naming every action it blocks. */
    val reasons: List<String>
        get() =
            listOf("Fetch" to fetch, "Pull" to pull, "Push" to push)
                .filter { !it.second.enabled }
                .groupBy({ it.second.reason.orEmpty() }, { it.first })
                .map { (reason, actions) -> "${actions.joinToString(", ")}: $reason" }
}

@Composable
private fun SyncPanel(model: SyncModel) {
    val status by model.workspace.status.collectAsState()
    val busy by model.workspace.busy.collectAsState()
    val remotes by model.remotes.collectAsState()
    val lastFetched by model.lastFetched.collectAsState()
    // The model answers from its own state; keying on what that state is made of keeps the answers fresh.
    val actions =
        remember(status, busy, remotes) {
            SyncActions(
                model.fetchAvailability(),
                model.pullAvailability(),
                model.pushAvailability(),
                model.forcePushAvailability(),
            )
        }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Dimens.SpaceLg),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
    ) {
        BranchSummary(status.valueOrNull?.branch, ChromeText.fetched(lastFetched))
        busy?.let { running -> WaitLine("$running is running…") }
        Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
            PrimaryButton(
                "Fetch",
                { model.fetch() },
                enabled = actions.fetch.enabled,
                shortcut = KeyAction.Fetch.shortcut,
            )
            PrimaryButton("Pull", { model.pull() }, enabled = actions.pull.enabled, shortcut = KeyAction.Pull.shortcut)
            PrimaryButton("Push", { model.push() }, enabled = actions.push.enabled, shortcut = KeyAction.Push.shortcut)
        }
        actions.reasons.forEach { Muted(it) }
        OptionsSection(model, actions.force)
        ActivitySection(model)
    }
}

@Composable
private fun BranchSummary(
    branch: BranchState?,
    fetched: String,
) {
    SectionHeader("Current branch")
    if (branch == null) {
        Muted("Reading the current branch…")
        return
    }
    Text(ChromeText.branch(branch), style = MaterialTheme.typography.titleMedium)
    val upstream = branch.upstream
    when {
        branch.detached -> Text(SyncModel.DETACHED)
        upstream == null -> Text("${ChromeText.NO_UPSTREAM}: the branch has not been pushed yet.")
        branch.ahead == null -> Text("Upstream: $upstream, which no longer exists on the remote.")
        else -> Text("Upstream: $upstream. ${ChromeText.sync(branch)}.")
    }
    Text(fetched)
}

@Composable
private fun OptionsSection(
    model: SyncModel,
    force: Availability,
) {
    val options by model.options.collectAsState()

    fun set(next: SyncOptions) = model.setOptions(next)
    SectionHeader("Options")
    LabeledCheckbox(
        "Prune remote branches that were deleted, on fetch",
        options.prune,
        { set(options.copy(prune = it)) },
    )
    Muted("Pull by")
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
        KeelChip(GIT_DEFAULT, options.pullStrategy == null, { set(options.copy(pullStrategy = null)) })
        PullStrategy.entries.forEach { strategy ->
            KeelChip(strategy.label, options.pullStrategy == strategy, { set(options.copy(pullStrategy = strategy)) })
        }
    }
    LabeledCheckbox("Push tags along with the branch", options.pushTags, { set(options.copy(pushTags = it)) })
    SecondaryButton(SyncModel.FORCE_PUSH, { model.askForcePush() }, enabled = force.enabled)
    if (!force.enabled) Muted("Force push: ${force.reason.orEmpty()}")
}

@Composable
private fun ActivitySection(model: SyncModel) {
    val events by model.events.collectAsState()
    SectionHeader("Activity")
    if (events.isEmpty()) {
        Muted(NO_SYNC_ACTIVITY)
        return
    }
    events.forEach { event -> ActivityEntry(event) }
}

@Composable
private fun ActivityEntry(event: SyncEvent) {
    val severity = if (event.ok) Severity.Success else Severity.Error
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.SpaceXs)) {
        Text(
            "${severity.label}: ${event.title}, ${TimeText.relative(event.time)}",
            color = keelColors.of(severity),
            style = MaterialTheme.typography.titleSmall,
        )
        SelectionContainer { Text(event.output, style = LocalCodeStyle.current) }
    }
}

/** Every dialog the sync flows can open. Mounted once per window, because the shortcuts work everywhere. */
@Composable
fun SyncDialogs(model: SyncModel) {
    val dialog by model.dialog.collectAsState()
    when (val shown = dialog) {
        null -> {}

        is SyncDialog.Publish -> {
            PublishDialog(shown.branch, shown.remotes, { model.publish(it) }, model::dismiss)
        }

        is SyncDialog.ChooseStrategy -> {
            StrategyDialog(model, shown)
        }

        is SyncDialog.ForcePush -> {
            SyncDialogFrame(
                title = "Force push ${shown.branch} to ${shown.remote}?",
                confirmLabel = "Force push with lease",
                onConfirm = { model.forcePush() },
                onDismiss = model::dismiss,
                destructive = true,
            ) {
                Text(
                    "This rewrites the history of ${shown.branch} on ${shown.remote}. Commits that are on the " +
                        "remote branch but not in your local branch are removed from it, for everyone who uses it.",
                )
                Text(LEASE_HELP)
            }
        }

        SyncDialog.AddRemote -> {
            AddRemoteDialog(model)
        }

        is SyncDialog.EditRemote -> {
            EditRemoteDialog(model, shown.remote)
        }

        is SyncDialog.RemoveRemote -> {
            SyncDialogFrame(
                title = "Remove remote ${shown.remote.name}?",
                confirmLabel = "Remove remote",
                onConfirm = { model.removeRemote(shown.remote) },
                onDismiss = model::dismiss,
                destructive = true,
            ) {
                Text("Keel forgets ${shown.remote.name} and the remote-tracking branches fetched from it.")
                Text(KEPT_BRANCHES)
            }
        }
    }
}

/**
 * The frame of a sync dialog: Cancel, one confirming button, and `⌘Enter` as that button's shortcut.
 *
 * A [destructive] dialog starts on Cancel. Otherwise the confirming button has the focus, unless
 * [focusConfirm] is off because a field of the dialog takes it.
 */
@Composable
private fun SyncDialogFrame(
    title: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    destructive: Boolean = false,
    enabled: Boolean = true,
    focusConfirm: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val initial = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (destructive || focusConfirm) initial.requestFocus() }
    val confirmKey =
        Modifier.onPreviewKeyEvent { event ->
            (enabled && event.toShortcut() == CONFIRM).also { if (it) onConfirm() }
        }
    KeelDialog(
        title,
        onDismiss,
        buttons = {
            if (destructive) {
                SecondaryButton("Cancel", onDismiss, confirmKey.focusRequester(initial))
                DangerButton(confirmLabel, onConfirm, confirmKey, enabled)
            } else {
                SecondaryButton("Cancel", onDismiss, confirmKey)
                PrimaryButton(confirmLabel, onConfirm, confirmKey.focusRequester(initial), enabled, CONFIRM)
            }
        },
    ) {
        Column(confirmKey, verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm), content = content)
    }
}

/**
 * Asks where to publish [branch]: the first push of a branch, which also sets its upstream. Shared by
 * Push on this screen and Publish on the Branches screen.
 */
@Composable
internal fun PublishDialog(
    branch: String,
    remotes: List<Remote>,
    onPublish: (remote: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var chosen by remember { mutableStateOf(remotes.firstOrNull()?.name) }
    val remote = chosen
    SyncDialogFrame(
        title = "Publish $branch?",
        confirmLabel = "Publish",
        onConfirm = { remote?.let(onPublish) },
        onDismiss = onDismiss,
        enabled = remote != null,
    ) {
        if (remote == null) {
            Text(SyncModel.NO_REMOTES)
        } else {
            Text(
                "$branch has no upstream yet. Publishing pushes it to $remote and sets $remote/$branch " +
                    "as its upstream.",
            )
        }
        if (remotes.size > 1) {
            Muted("Remote")
            Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
                remotes.forEach { KeelChip(it.name, it.name == remote, { chosen = it.name }) }
            }
        }
    }
}

@Composable
private fun StrategyDialog(
    model: SyncModel,
    shown: SyncDialog.ChooseStrategy,
) {
    val initial = remember { FocusRequester() }
    LaunchedEffect(Unit) { initial.requestFocus() }
    val confirmKey =
        Modifier.onPreviewKeyEvent { event ->
            (event.toShortcut() == CONFIRM).also { if (it) model.pull(PullStrategy.Merge) }
        }
    KeelDialog(
        "The branch has diverged. How should the pull combine it?",
        model::dismiss,
        buttons = {
            SecondaryButton("Cancel", model::dismiss, confirmKey)
            SecondaryButton("Pull with rebase", { model.pull(PullStrategy.Rebase) }, confirmKey)
            PrimaryButton(
                "Pull with merge",
                { model.pull(PullStrategy.Merge) },
                confirmKey.focusRequester(initial),
                shortcut = CONFIRM,
            )
        },
    ) {
        Text(
            "You have ${counted(shown.ahead, "commit")} the upstream does not have, and the upstream has " +
                "${counted(shown.behind, "commit")} you do not have.",
        )
        Text(MERGE_HELP)
        Text(REBASE_HELP)
    }
}

@Composable
private fun AddRemoteDialog(model: SyncModel) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val problem = model.remoteNameError(name)
    SyncDialogFrame(
        title = "Add a remote",
        confirmLabel = "Add remote",
        onConfirm = { model.addRemote(name, url) },
        onDismiss = model::dismiss,
        enabled = problem == null && url.isNotBlank(),
        focusConfirm = false,
    ) {
        val wide = Modifier.fillMaxWidth()
        KeelTextField(
            name,
            { name = it },
            "Name",
            wide,
            error = problem.takeIf { name.isNotBlank() },
            hint = "origin",
            focusRequester = focus,
        )
        KeelTextField(url, { url = it }, "URL", wide, hint = URL_HINT, code = true)
    }
}

@Composable
private fun EditRemoteDialog(
    model: SyncModel,
    remote: Remote,
) {
    // A URL with credentials in it is never put on screen, not even in a field.
    val fetchShown = remote.safeFetchUrl == remote.fetchUrl
    val pushShown = remote.safePushUrl == remote.pushUrl
    val separatePush = remote.pushUrl != remote.fetchUrl
    var fetch by remember { mutableStateOf(if (fetchShown) remote.fetchUrl else "") }
    var push by remember { mutableStateOf(if (separatePush && pushShown) remote.pushUrl else "") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val hiddenPush = separatePush && !pushShown
    SyncDialogFrame(
        title = "Edit remote ${remote.name}",
        confirmLabel = "Save",
        onConfirm = { model.editRemote(remote, fetch, if (hiddenPush && push.isBlank()) remote.pushUrl else push) },
        onDismiss = model::dismiss,
        enabled = fetch.isNotBlank() || !fetchShown,
        focusConfirm = false,
    ) {
        val wide = Modifier.fillMaxWidth()
        KeelTextField(fetch, { fetch = it }, "Fetch URL", wide, hint = URL_HINT, code = true, focusRequester = focus)
        if (!fetchShown) Muted(HIDDEN_URL)
        KeelTextField(push, { push = it }, "Push URL", wide, hint = URL_HINT, code = true)
        Muted(if (hiddenPush) HIDDEN_URL else PUSH_URL_HELP)
    }
}
