package keel.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import keel.core.BranchFilter
import keel.core.BranchesDialog
import keel.core.BranchesModel
import keel.core.Destination
import keel.core.KeyAction
import keel.core.KeyContext
import keel.core.Loadable
import keel.core.Severity
import keel.core.TimeText
import keel.git.Branch
import keel.git.Commit
import keel.git.OperationKind

private const val CREATE = "Create branch…"
private const val START_HINT = "HEAD, a branch, a tag or a commit hash"
private const val START_HELP = "Leave the start point empty to start at HEAD, the commit that is checked out now."
private const val NO_UPSTREAM = "No upstream"
private const val FIRST_COMMIT =
    "A branch exists once it has a commit. Make the first commit on the Changes screen; " +
        "other branches can start from there."
private const val UNMERGED =
    "It has commits that are not merged into the current branch. If no other branch or tag has them, " +
        "deleting the branch loses them."
private const val MERGED = "It is fully merged into the current branch, so its commits stay in the history."
private const val DIRTY =
    "You have uncommitted changes that the switch would overwrite. Nothing has been changed yet; " +
        "choose what happens to them."
private const val STASH_HELP =
    "Stash and switch puts the changes into a stash, where they wait until you apply it."
private const val BRING_HELP =
    "Bring changes along stashes them, switches, and applies them again on the other branch. " +
        "If they do not fit there, they stop as conflicts and the stash is kept."
private const val NO_CANDIDATES =
    "There are no remote branches yet. Fetch first, or publish this branch to create its upstream."

private fun tracking(branch: Branch): String? =
    when {
        branch.remote -> null
        branch.upstream == null -> NO_UPSTREAM
        branch.upstreamGone -> "Upstream ${branch.upstream} is gone"
        else -> listOfNotNull("Tracks ${branch.upstream}", branch.divergence).joinToString(", ")
    }

private fun lastCommit(branch: Branch): String =
    listOfNotNull(
        branch.lastCommitSubject.ifBlank { null },
        branch.lastCommitDate?.let { TimeText.relative(it.toInstant()) },
    ).joinToString(" · ")

/** A row as one sentence, so the list makes sense without its layout. */
private fun describe(
    branch: Branch,
    index: Int,
    count: Int,
): String =
    listOfNotNull(
        "${if (branch.remote) "Remote branch" else "Branch"} ${branch.name}",
        "current branch".takeIf { branch.current },
        tracking(branch),
        "last commit: ${lastCommit(branch)}",
        "${index + 1} of $count",
    ).joinToString(", ")

/** The Branches screen: local and remote branches in groups, and the detail of the selected one. */
@Composable
fun BranchesScreen(
    model: BranchesModel,
    modifier: Modifier = Modifier,
) {
    ReloadOnChange(model.workspace) { model.load() }
    val branches by model.branches.collectAsState()
    val selected by model.selected.collectAsState()
    val searchFocus = remember { FocusRequester() }
    // Without a first commit there is nothing to search, and nothing a new branch could start from.
    val listed = branches.valueOrNull?.isNotEmpty() == true
    KeyHandler(KeyContext.Branches) { action ->
        when (action) {
            KeyAction.CreateBranch, KeyAction.CreateBranchAlt -> listed.also { if (it) model.askCreate() }
            KeyAction.SearchBranches -> listed.also { if (it) searchFocus.requestFocus() }
            KeyAction.CheckoutBranch -> selected?.takeUnless { it.current }?.let(model::checkout) != null
            KeyAction.DeleteBranch -> selected?.let(model::askDelete) != null
            else -> false
        }
    }
    when (val state = branches) {
        Loadable.Loading -> {
            LoadingState("Loading branches…", modifier)
        }

        is Loadable.Failed -> {
            ErrorState(state.error, modifier, onRetry = { model.load() })
        }

        is Loadable.Ready -> {
            if (state.value.isEmpty()) NoBranches(model, modifier) else BranchesContent(model, searchFocus, modifier)
        }
    }
}

@Composable
private fun NoBranches(
    model: BranchesModel,
    modifier: Modifier,
) {
    val status by model.workspace.status.collectAsState()
    val name = status.valueOrNull?.branch?.name
    val title = if (name == null) "No branches yet" else "The default branch $name has no commits yet"
    EmptyState(title, modifier, message = FIRST_COMMIT) {
        PrimaryButton("Open Changes", { model.workspace.navigate(Destination.Changes) })
    }
}

@Composable
private fun BranchesContent(
    model: BranchesModel,
    searchFocus: FocusRequester,
    modifier: Modifier,
) {
    val query by model.query.collectAsState()
    val filters by model.filters.collectAsState()
    val refreshError by model.refreshError.collectAsState()
    Column(modifier.fillMaxSize()) {
        refreshError?.let { error ->
            Banner(Severity.Error, error.title, Modifier.padding(Dimens.SpaceSm), message = error.advice) {
                LinkButton("Retry", { model.load() })
            }
        }
        Toolbar {
            SearchField(query, model::setQuery, Modifier.weight(1f), "Search branches", searchFocus)
            BranchFilter.entries.forEach { filter ->
                KeelChip(filter.label, filter in filters, { model.toggleFilter(filter) })
            }
            PrimaryButton(CREATE, { model.askCreate() }, shortcut = KeyAction.CreateBranch.shortcut)
        }
        TwoPane(Modifier.weight(1f), list = { BranchList(model) }, detail = { BranchDetail(model) })
    }
}

@Composable
private fun BranchList(model: BranchesModel) {
    val groups by model.groups.collectAsState()
    val selected by model.selected.collectAsState()
    val filters by model.filters.collectAsState()
    if (groups.all.isEmpty()) {
        EmptyState("No branch matches the search and filters") {
            LinkButton(
                "Clear search and filters",
                {
                    model.setQuery("")
                    filters.forEach(model::toggleFilter)
                },
            )
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        group("Current", listOfNotNull(groups.current), counted = false, selected, model)
        group("Local", groups.local, counted = true, selected, model)
        group("Remote", groups.remote, counted = true, selected, model)
    }
}

private fun LazyListScope.group(
    title: String,
    branches: List<Branch>,
    counted: Boolean,
    selected: Branch?,
    model: BranchesModel,
) {
    if (branches.isEmpty()) return
    item(key = title) { SectionHeader(title, count = branches.size.takeIf { counted }) }
    itemsIndexed(branches, key = { _, branch -> branch.fullRef }) { index, branch ->
        ListRow(
            selected = branch.fullRef == selected?.fullRef,
            description = describe(branch, index, branches.size),
            onClick = { model.select(branch) },
            onDoubleClick = { if (!branch.current) model.checkout(branch) },
        ) {
            Column(Modifier.weight(1f)) {
                Text(branch.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                tracking(branch)?.let { Muted(it, maxLines = 1) }
                Muted(lastCommit(branch), maxLines = 1)
            }
            // Said in words: the current branch must not depend on position or colour.
            if (branch.current) Badge("Current")
        }
    }
}

@Composable
private fun BranchDetail(model: BranchesModel) {
    val selected by model.selected.collectAsState()
    val branch = selected
    if (branch == null) {
        EmptyState("No branch selected", message = "Select a branch to see its last commit and upstream.")
        return
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Dimens.SpaceLg),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
    ) {
        Text(branch.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
            Badge(if (branch.remote) "Remote branch" else "Local branch")
            if (branch.current) Badge("Current branch")
        }
        if (branch.remote) RemoteBranchActions(model, branch) else LocalBranchActions(model, branch)
        BranchFacts(branch)
    }
}

@Composable
private fun LocalBranchActions(
    model: BranchesModel,
    branch: Branch,
) {
    val other = model.otherBranchAvailability(branch)
    val spaced = Arrangement.spacedBy(Dimens.SpaceSm)
    Row(horizontalArrangement = spaced) {
        PrimaryButton(
            "Check out",
            { model.checkout(branch) },
            enabled = other.enabled,
            shortcut = KeyAction.CheckoutBranch.shortcut,
        )
        SecondaryButton("Rename…", { model.askRename(branch) })
        DangerButton("Delete…", { model.askDelete(branch) }, enabled = other.enabled)
    }
    Row(horizontalArrangement = spaced) {
        SecondaryButton("Set upstream…", { model.askSetUpstream(branch) })
        if (branch.upstream == null) {
            SecondaryButton("Publish…", { model.askPublish(branch) })
        } else {
            SecondaryButton("Unset upstream", { model.setUpstream(branch, null) })
        }
    }
    CombineActions(model, branch, other.enabled)
    if (!other.enabled) Muted(other.reason.orEmpty())
}

@Composable
private fun RemoteBranchActions(
    model: BranchesModel,
    branch: Branch,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
        PrimaryButton(
            "Check out as a local branch…",
            { model.checkout(branch) },
            shortcut = KeyAction.CheckoutBranch.shortcut,
        )
        DangerButton("Delete on remote…", { model.askDelete(branch) })
    }
    CombineActions(model, branch, enabled = true)
}

@Composable
private fun CombineActions(
    model: BranchesModel,
    branch: Branch,
    enabled: Boolean,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
        SecondaryButton("Merge into current…", { model.combine(OperationKind.Merge, branch) }, enabled = enabled)
        SecondaryButton("Rebase current onto…", { model.combine(OperationKind.Rebase, branch) }, enabled = enabled)
    }
}

@Composable
private fun BranchFacts(branch: Branch) {
    SectionHeader("Last commit")
    SelectionContainer { Text("${branch.commit.take(Commit.SHORT_HASH_LENGTH)} ${branch.lastCommitSubject}") }
    branch.lastCommitDate?.toInstant()?.let { Muted("${TimeText.absolute(it)} (${TimeText.relative(it)})") }
    if (branch.remote) return
    SectionHeader("Upstream")
    val upstream = branch.upstream
    when {
        upstream == null -> Muted("None. Publish the branch, or set an upstream, to pull and push it.")
        branch.upstreamGone -> Text("$upstream, which no longer exists on the remote.")
        else -> Text(upstream)
    }
    branch.divergence?.let { Text(it.replaceFirstChar(Char::uppercase)) }
}

/** Every dialog the branch flows can open. Mounted once per window, so the palette can open them too. */
@Composable
fun BranchesDialogs(model: BranchesModel) {
    val dialog by model.dialog.collectAsState()
    when (val shown = dialog) {
        null -> {}

        is BranchesDialog.Create -> {
            CreateBranchDialog(model, shown)
        }

        is BranchesDialog.Rename -> {
            RenameBranchDialog(model, shown.branch)
        }

        is BranchesDialog.Delete -> {
            val name = shown.branch.name
            ConfirmDialog(
                title = if (shown.merged) "Delete branch $name?" else "Delete unmerged branch $name?",
                message = if (shown.merged) MERGED else UNMERGED,
                confirmLabel = if (shown.merged) "Delete branch" else "Delete anyway",
                onConfirm = { model.delete(shown.branch, force = !shown.merged) },
                onDismiss = model::dismiss,
            )
        }

        is BranchesDialog.DeleteRemote -> {
            val branch = shown.branch
            ConfirmDialog(
                title = "Delete ${branch.shortName} on ${branch.remoteName}?",
                message =
                    "The branch is removed from the remote, for everyone who uses it. " +
                        "Local branches, yours and other people's, are not touched.",
                confirmLabel = "Delete on remote",
                onConfirm = { model.deleteRemote(branch) },
                onDismiss = model::dismiss,
            )
        }

        is BranchesDialog.CheckoutRemote -> {
            CheckoutRemoteDialog(model, shown.branch)
        }

        is BranchesDialog.DirtyCheckout -> {
            DirtyCheckoutDialog(model, shown.branch)
        }

        is BranchesDialog.SetUpstream -> {
            SetUpstreamDialog(model, shown)
        }

        is BranchesDialog.Publish -> {
            PublishDialog(shown.branch.name, shown.remotes, { model.publish(shown.branch, it) }, model::dismiss)
        }
    }
}

/** Git's verdict on a name or a revision. [problem] is null when [text] is acceptable. */
private data class Verdict(
    val text: String,
    val problem: String?,
)

/**
 * Asks [check] about [text] each time it changes. Null until the answer for the current text is in, so
 * a form cannot be confirmed on the strength of a verdict about an earlier text.
 */
@Composable
private fun verdictOn(
    text: String,
    check: suspend (String) -> String?,
): Verdict? {
    val verdict by produceState<Verdict?>(null, text) { value = Verdict(text, check(text)) }
    return verdict?.takeIf { it.text == text }
}

@Composable
private fun CreateBranchDialog(
    model: BranchesModel,
    shown: BranchesDialog.Create,
) {
    var name by remember { mutableStateOf("") }
    var start by remember { mutableStateOf(shown.startPoint) }
    var checkout by remember { mutableStateOf(true) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val nameVerdict = verdictOn(name, model::nameError)
    val startVerdict = verdictOn(start, model::startPointError)
    val accepted = nameVerdict != null && nameVerdict.problem == null
    val ready = name.isNotBlank() && accepted && startVerdict != null && startVerdict.problem == null
    val submit = { if (ready) model.create(name, start, checkout) }
    KeelDialog(
        "Create a branch",
        model::dismiss,
        buttons = {
            SecondaryButton("Cancel", model::dismiss)
            PrimaryButton("Create branch", { submit() }, enabled = ready)
        },
    ) {
        val wide = Modifier.fillMaxWidth()
        KeelTextField(
            name,
            { name = it },
            "Branch name",
            wide,
            error = nameVerdict?.problem.takeIf { name.isNotBlank() },
            focusRequester = focus,
            onSubmit = { submit() },
        )
        KeelTextField(
            start,
            { start = it },
            "Start point",
            wide,
            error = startVerdict?.problem,
            hint = START_HINT,
            code = true,
            onSubmit = { submit() },
        )
        Muted(START_HELP)
        LabeledCheckbox("Check out the new branch", checkout, { checkout = it })
    }
}

@Composable
private fun RenameBranchDialog(
    model: BranchesModel,
    branch: Branch,
) {
    var name by remember { mutableStateOf(branch.name) }
    var updateUpstream by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val verdict = verdictOn(name, model::nameError)
    val changed = name.trim() != branch.name
    val ready = name.isNotBlank() && changed && verdict != null && verdict.problem == null
    val submit = { if (ready) model.rename(branch, name, updateUpstream) }
    val upstream = branch.upstream?.takeUnless { branch.upstreamGone }
    KeelDialog(
        "Rename branch ${branch.name}",
        model::dismiss,
        buttons = {
            SecondaryButton("Cancel", model::dismiss)
            PrimaryButton("Rename", { submit() }, enabled = ready)
        },
    ) {
        KeelTextField(
            name,
            { name = it },
            "New name",
            Modifier.fillMaxWidth(),
            error = verdict?.problem.takeIf { changed && name.isNotBlank() },
            focusRequester = focus,
            onSubmit = { submit() },
        )
        if (upstream != null) {
            val remote = upstream.substringBefore('/')
            LabeledCheckbox("Also push the new name to $remote and track it", updateUpstream, { updateUpstream = it })
            Muted("Otherwise the branch keeps tracking $upstream. Either way, $upstream stays on the remote.")
        }
    }
}

@Composable
private fun CheckoutRemoteDialog(
    model: BranchesModel,
    branch: Branch,
) {
    var name by remember { mutableStateOf(branch.shortName) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val verdict = verdictOn(name, model::nameError)
    val ready = name.isNotBlank() && verdict != null && verdict.problem == null
    val submit = { if (ready) model.checkoutTracking(branch, name.trim()) }
    KeelDialog(
        "Check out ${branch.name}",
        model::dismiss,
        buttons = {
            SecondaryButton("Cancel", model::dismiss)
            PrimaryButton("Check out", { submit() }, enabled = ready)
        },
    ) {
        Text(
            "${branch.name} is a branch on the remote and cannot be checked out itself. " +
                "Keel creates a local branch that tracks it and checks that one out.",
        )
        KeelTextField(
            name,
            { name = it },
            "Local branch name",
            Modifier.fillMaxWidth(),
            error = verdict?.problem.takeIf { name.isNotBlank() },
            focusRequester = focus,
            onSubmit = { submit() },
        )
    }
}

@Composable
private fun DirtyCheckoutDialog(
    model: BranchesModel,
    branch: Branch,
) {
    val initial = remember { FocusRequester() }
    LaunchedEffect(Unit) { initial.requestFocus() }
    KeelDialog(
        "Switch to ${branch.name} with uncommitted changes?",
        model::dismiss,
        buttons = {
            SecondaryButton("Cancel", model::dismiss)
            SecondaryButton("Bring changes along", { model.checkoutWithStash(branch, bring = true) })
            // The default keeps the changes safe in a stash and cannot conflict.
            PrimaryButton(
                "Stash and switch",
                { model.checkoutWithStash(branch, bring = false) },
                Modifier.focusRequester(initial),
            )
        },
    ) {
        Text(DIRTY)
        Text(STASH_HELP)
        Text(BRING_HELP)
    }
}

@Composable
private fun SetUpstreamDialog(
    model: BranchesModel,
    shown: BranchesDialog.SetUpstream,
) {
    val branch = shown.branch
    val names = shown.candidates.map { it.name }
    // The same name on a remote is what an upstream almost always is.
    val likely = branch.upstream ?: shown.candidates.firstOrNull { it.shortName == branch.name }?.name
    var chosen by remember { mutableStateOf(likely?.takeIf { it in names }) }
    KeelDialog(
        "Set the upstream of ${branch.name}",
        model::dismiss,
        buttons = {
            SecondaryButton("Cancel", model::dismiss)
            PrimaryButton("Set upstream", { chosen?.let { model.setUpstream(branch, it) } }, enabled = chosen != null)
        },
    ) {
        Text("The upstream is the remote branch that ${branch.name} is compared with, pulled from and pushed to.")
        if (names.isEmpty()) Muted(NO_CANDIDATES)
        names.forEachIndexed { index, name ->
            ListRow(
                selected = name == chosen,
                description = "Remote branch $name, ${index + 1} of ${names.size}",
                onClick = { chosen = name },
            ) { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}
