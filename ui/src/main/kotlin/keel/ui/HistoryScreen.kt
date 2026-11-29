package keel.ui

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import keel.core.Destination
import keel.core.HistoryDetail
import keel.core.HistoryDialog
import keel.core.HistoryModel
import keel.core.HistoryRow
import keel.core.HistoryState
import keel.core.KeyAction
import keel.core.KeyContext
import keel.core.Severity
import keel.core.TimeText
import keel.git.ChangedFile
import keel.git.Commit
import keel.git.GraphRow
import keel.git.RefKind
import keel.git.RefLabel
import keel.git.ResetMode
import java.time.OffsetDateTime

private const val HALF = 0.5f
private const val MAX_LANES = 8
private const val MAX_REF_BADGES = 3
private const val MAX_REF_SUGGESTIONS = 8
private const val ACTIONS_PER_ROW = 4
private const val FACTS_WEIGHT = 2f
private const val DIFF_WEIGHT = 3f

/** How many rows stay visible below the selection when the keyboard moves it past the last visible row. */
private const val SCROLL_MARGIN = 2
private val LaneWidth = 12.dp
private val NodeRadius = 4.dp
private val LaneStroke = 1.5.dp

private const val SEARCH_LABEL = "Search message, author or hash"
private const val COMPARE = "Compare with selected commit"
private const val STOP_COMPARING = "Remove from comparison"
private const val EMPTY_MESSAGE =
    "History appears here after the first commit. Stage your files and commit them in Changes."

private fun relative(commit: Commit): String = TimeText.relative(commit.authorDate.toInstant())

private fun dated(at: OffsetDateTime): String {
    val instant = at.toInstant()
    return "${TimeText.absolute(instant)} (${TimeText.relative(instant)})"
}

/** A ref as it is written on a badge. Tags say so, because a tag and a branch can share a name. */
private fun badgeText(ref: RefLabel): String = if (ref.kind == RefKind.Tag) "tag: ${ref.name}" else ref.name

private fun spoken(ref: RefLabel): String =
    when (ref.kind) {
        RefKind.Head -> "checked out (HEAD)"
        RefKind.LocalBranch -> "branch ${ref.name}"
        RefKind.RemoteBranch -> "remote branch ${ref.name}"
        RefKind.Tag -> "tag ${ref.name}"
    }

/** A row as one sentence: the graph is only a drawing, so everything it shows is also said here. */
private fun describe(
    commit: Commit,
    index: Int,
    loaded: HistoryState.Loaded,
): String =
    listOfNotNull(
        "Commit ${commit.shortHash}",
        commit.subject,
        "by ${commit.authorName}",
        relative(commit),
        "merge commit".takeIf { commit.isMerge },
        commit.refs.takeIf { it.isNotEmpty() }?.joinToString(", ", transform = ::spoken),
        "${index + 1} of ${loaded.rows.size}" + if (loaded.hasMore) " or more" else "",
    ).joinToString(", ")

private fun graphWidth(graph: GraphRow) = LaneWidth * minOf(graph.laneCount, MAX_LANES)

/**
 * Draws one row of the graph across the full height of the row, so the lanes of adjacent rows meet.
 * A merge is a square and any other commit a circle: the shape, not the colour, tells them apart.
 */
private fun DrawScope.drawLanes(
    graph: GraphRow,
    merge: Boolean,
    palette: List<Color>,
) {
    val lane = LaneWidth.toPx()
    val left = Dimens.SpaceMd.toPx()
    val stroke = LaneStroke.toPx()
    val radius = NodeRadius.toPx()

    fun x(index: Int) = left + lane * (index + HALF)

    fun colour(index: Int) = palette[index % palette.size]
    val node = Offset(x(graph.lane), center.y)
    clipRect(right = left + graphWidth(graph).toPx()) {
        graph.passing.forEach { drawLine(colour(it), Offset(x(it), 0f), Offset(x(it), size.height), stroke) }
        graph.incoming.forEach { drawLine(colour(it), Offset(x(it), 0f), node, stroke) }
        graph.outgoing.forEach { drawLine(colour(it), node, Offset(x(it), size.height), stroke) }
        if (merge) {
            drawRect(colour(graph.lane), Offset(node.x - radius, node.y - radius), Size(radius * 2, radius * 2))
        } else {
            drawCircle(colour(graph.lane), radius, node)
        }
    }
}

/** One thing that can be started from a commit; the context menu and the detail pane list the same ones. */
private data class CommitAction(
    val label: String,
    val run: () -> Unit,
)

@Composable
private fun commitActions(
    model: HistoryModel,
    commit: Commit,
): List<CommitAction> {
    val copy = LocalCopyText.current
    val desktop = LocalDesktop.current
    val actions = model.actions
    return listOfNotNull(
        CommitAction("Check out…") { actions.askCheckout(commit) },
        CommitAction("Create branch…") { actions.askBranch(commit) },
        CommitAction("Cherry-pick…") { actions.askCherryPick(commit) },
        CommitAction("Revert…") { actions.askRevert(commit) },
        CommitAction("Reset…") { actions.askReset(commit) },
        CommitAction("Tag…") { actions.tagCommit(commit) }.takeIf { actions.canTag },
        CommitAction("Copy hash") { copy(commit.hash) },
        model.hostUrl(commit)?.let { url -> CommitAction("Open on host") { desktop.browse(url) } },
    )
}

/** The History screen: the commit graph and list on the left, the selected commit and its diff on the right. */
@Composable
fun HistoryScreen(
    model: HistoryModel,
    modifier: Modifier = Modifier,
) {
    ReloadOnChange(model.workspace) { model.load() }
    val state by model.state.collectAsState()
    val searchFocus = remember { FocusRequester() }
    val copy = LocalCopyText.current
    val keys = LocalKeys.current
    // The toolbar stays through a failed load, so a filter that caused the failure can be cleared.
    val hasToolbar = state is HistoryState.Loaded || state is HistoryState.Failed
    KeyHandler(KeyContext.History) { action ->
        val actions = model.actions
        // While a field has focus the copy keys belong to the text selected in it.
        val commit = model.selectedCommit.takeUnless { action == KeyAction.CopyHash && keys.typing }
        when (action) {
            KeyAction.NextCommit, KeyAction.NextCommitArrow -> model.move(1) != null
            KeyAction.PreviousCommit, KeyAction.PreviousCommitArrow -> model.move(-1) != null
            KeyAction.SearchHistory -> hasToolbar.also { if (it) searchFocus.requestFocus() }
            KeyAction.CheckoutCommit -> commit?.let(actions::askCheckout) != null
            KeyAction.BranchFromCommit -> commit?.let(actions::askBranch) != null
            KeyAction.RevertCommit -> commit?.let(actions::askRevert) != null
            KeyAction.CopyHash -> commit?.let { copy(it.hash) } != null
            else -> false
        }
    }
    Column(modifier.fillMaxSize()) {
        if (hasToolbar) HistoryToolbar(model, searchFocus)
        when (val shown = state) {
            HistoryState.Loading -> {
                LoadingState("Loading history…")
            }

            HistoryState.Empty -> {
                EmptyState("No commits yet", message = EMPTY_MESSAGE) {
                    PrimaryButton("Go to Changes", { model.workspace.navigate(Destination.Changes) })
                }
            }

            is HistoryState.Failed -> {
                val simple by model.simpleList.collectAsState()
                ErrorState(shown.error, onRetry = { model.load() }) {
                    if (!simple) SecondaryButton("Show a simple list", { model.setSimpleList(true) })
                }
            }

            is HistoryState.Loaded -> {
                if (shown.graphFailed) GraphFailedBanner(model)
                TwoPane(Modifier.weight(1f), list = { CommitList(model, shown) }, detail = { DetailPane(model) })
            }
        }
    }
}

@Composable
private fun GraphFailedBanner(model: HistoryModel) {
    Banner(
        Severity.Warning,
        "The commit graph could not be drawn",
        Modifier.padding(horizontal = Dimens.SpaceMd),
        message = "The commits are listed without it.",
    ) {
        LinkButton("Retry", { model.load() })
        LinkButton("Show a simple list", { model.setSimpleList(true) })
    }
}

@Composable
private fun HistoryToolbar(
    model: HistoryModel,
    searchFocus: FocusRequester,
) {
    val query by model.query.collectAsState()
    val simple by model.simpleList.collectAsState()
    Toolbar {
        SearchField(
            query.search,
            { model.setSearch(it) },
            Modifier.weight(1f),
            label = SEARCH_LABEL,
            focusRequester = searchFocus,
        )
        SecondaryButton("Filters…", { model.openFilters() })
        if (simple) LinkButton("Show the graph", { model.setSimpleList(false) })
    }
    val chips = HistoryModel.chips(query)
    if (chips.isEmpty()) return
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Dimens.SpaceMd),
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        chips.forEach { chip ->
            val clears = Modifier.semantics { contentDescription = "Clear filter ${chip.label}" }
            KeelChip("${chip.label} ✕", true, { model.clear(chip.filter) }, clears)
        }
        LinkButton("Clear all", { model.clearFilters() })
    }
}

@Composable
private fun CommitList(
    model: HistoryModel,
    loaded: HistoryState.Loaded,
) {
    val selection by model.selection.collectAsState()
    val rows = loaded.rows
    val listState = rememberLazyListState()
    KeepInView(listState, rows.indexOfFirst { it.commit.hash == selection.firstOrNull() })
    Column(Modifier.fillMaxSize()) {
        SectionHeader(if (loaded.hasMore) "Commits (${rows.size} loaded)" else "Commits (${rows.size})")
        if (rows.isEmpty()) {
            EmptyState("No commit matches these filters") {
                LinkButton("Clear all filters", { model.clearFilters() })
            }
        } else {
            CommitRows(model, loaded, selection, listState)
        }
    }
}

@Composable
private fun CommitRows(
    model: HistoryModel,
    loaded: HistoryState.Loaded,
    selection: List<String>,
    listState: LazyListState,
) {
    val rows = loaded.rows
    // With more pages to come the total is unknown, which is what a negative count says.
    val total = if (loaded.hasMore) -1 else rows.size
    LazyColumn(Modifier.fillMaxSize().semantics { collectionInfo = CollectionInfo(total, 1) }, listState) {
        itemsIndexed(rows, key = { _, row -> row.commit.hash }) { index, row ->
            CommitRow(model, row, describe(row.commit, index, loaded), selection)
        }
        if (loaded.hasMore) {
            item(key = "more") {
                // Composed only once the end of the list scrolls into view, which is when the next page is due.
                LaunchedEffect(rows.size) { model.loadMore() }
                Row(
                    Modifier.fillMaxWidth().padding(Dimens.SpaceMd),
                    horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Spinner()
                    Muted("Loading more commits…")
                }
            }
        }
    }
}

/** Scrolls the list when the selection moves out of sight, as it does when the keyboard moves it. */
@Composable
internal fun KeepInView(
    listState: LazyListState,
    index: Int,
) {
    LaunchedEffect(index) {
        val visible = listState.layoutInfo.visibleItemsInfo
        if (index < 0 || visible.isEmpty()) return@LaunchedEffect
        when {
            index <= visible.first().index -> listState.scrollToItem(index)
            index >= visible.last().index -> listState.scrollToItem(maxOf(index - visible.size + SCROLL_MARGIN, 0))
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun CommitRow(
    model: HistoryModel,
    row: HistoryRow,
    description: String,
    selection: List<String>,
) {
    val commit = row.commit
    val graph = row.graph
    val palette = with(keelColors) { listOf(accent, warning, success, error, textMuted) }
    val actions = commitActions(model, commit)
    val compared = commit.hash in selection
    // Read when the click arrives: the click itself does not say which keys were held.
    var comparing by remember { mutableStateOf(false) }
    val drawn =
        Modifier
            .drawWithContent {
                drawContent()
                if (graph != null) drawLanes(graph, commit.isMerge, palette)
            }.onPointerEvent(PointerEventType.Press, PointerEventPass.Initial) {
                comparing = it.keyboardModifiers.isCtrlPressed || it.keyboardModifiers.isMetaPressed
            }
    ContextMenuArea(
        items = {
            val compare =
                when {
                    compared && selection.size > 1 -> STOP_COMPARING
                    !compared && selection.isNotEmpty() -> COMPARE
                    else -> null
                }
            val compareItem = compare?.let { label -> ContextMenuItem(label) { model.toggleCompare(commit.hash) } }
            actions.map { ContextMenuItem(it.label, it.run) } + listOfNotNull(compareItem)
        },
    ) {
        ListRow(
            selected = compared,
            description = description,
            onClick = { if (comparing) model.toggleCompare(commit.hash) else model.select(commit.hash) },
            modifier = drawn,
        ) {
            if (graph != null) Spacer(Modifier.width(graphWidth(graph)))
            Column(Modifier.weight(1f)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceXs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RefBadges(commit, MAX_REF_BADGES)
                    Text(commit.subject, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Muted("${commit.shortHash} · ${commit.authorName} · ${relative(commit)}", maxLines = 1)
            }
        }
    }
}

/** The ref labels of a commit and, in words, whether it is a merge. At most [limit] refs are spelled out. */
@Composable
private fun RefBadges(
    commit: Commit,
    limit: Int,
) {
    val colors = keelColors
    commit.refs.take(limit).forEach { ref ->
        val tone =
            when (ref.kind) {
                RefKind.Head -> colors.accent
                RefKind.LocalBranch -> colors.success
                RefKind.RemoteBranch -> colors.textMuted
                RefKind.Tag -> colors.warning
            }
        Badge(badgeText(ref), tone = tone)
    }
    val hidden = commit.refs.size - limit
    if (hidden > 0) Badge("+$hidden")
    if (commit.isMerge) Badge("Merge")
}

@Composable
private fun DetailPane(model: HistoryModel) {
    val detail by model.detail.collectAsState()
    val file by model.file.collectAsState()
    when (val shown = detail) {
        HistoryDetail.None -> {
            EmptyState("No commit selected", message = "Select a commit to see its message, its files and its diff.")
        }

        HistoryDetail.Loading -> {
            LoadingState("Loading commit…")
        }

        is HistoryDetail.Failed -> {
            ErrorState(shown.error, onRetry = { model.load() })
        }

        is HistoryDetail.Single -> {
            val commit = shown.detail.commit
            FactsAndDiff(model, commit.hash) {
                CommitFacts(model, commit, shown.detail.body)
                ChangedFiles(model, shown.detail.files, file)
            }
        }

        is HistoryDetail.Compare -> {
            FactsAndDiff(model, shown.newer.hash) {
                CompareFacts(model, shown)
                ChangedFiles(model, shown.files, file)
            }
        }
    }
}

/** The detail pane: the facts on top, and under them the diff, whose line numbers open blame at [revision]. */
@Composable
private fun FactsAndDiff(
    model: HistoryModel,
    revision: String,
    facts: @Composable () -> Unit,
) {
    val workspace = model.workspace
    val links =
        remember(workspace, revision) {
            DiffLinks(blame = { path, _ -> workspace.navigate(Destination.Blame(path, revision)) })
        }
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .weight(FACTS_WEIGHT)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(Dimens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
        ) {
            facts()
        }
        Box(Modifier.fillMaxWidth().height(Dimens.Border).background(keelColors.border))
        DiffPane(model.diff, Modifier.weight(DIFF_WEIGHT), links)
    }
}

@Composable
private fun CommitFacts(
    model: HistoryModel,
    commit: Commit,
    body: String,
) {
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
            Text(commit.subject, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            if (body.isNotBlank()) Text(body.trim())
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceXs)) { RefBadges(commit, commit.refs.size) }
    commitActions(model, commit).chunked(ACTIONS_PER_ROW).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
            row.forEach { SecondaryButton(it.label, it.run) }
        }
    }
    SelectionContainer {
        Column {
            Text("Commit ${commit.hash}", style = LocalCodeStyle.current)
            Text("Author: ${commit.authorName} <${commit.authorEmail}>, ${dated(commit.authorDate)}")
            // Git records who applied the commit separately; it only matters when that was someone else.
            if (commit.committerName != commit.authorName || commit.committerEmail != commit.authorEmail) {
                Text("Committer: ${commit.committerName} <${commit.committerEmail}>, ${dated(commit.commitDate)}")
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm), verticalAlignment = Alignment.CenterVertically) {
        when {
            commit.parents.isEmpty() -> Muted("No parents: this is the first commit.")
            commit.isMerge -> Muted("Parents (a merge):")
            else -> Muted("Parent:")
        }
        commit.parents.forEach { parent ->
            LinkButton(parent.take(Commit.SHORT_HASH_LENGTH), { model.select(parent) })
        }
    }
}

@Composable
private fun CompareFacts(
    model: HistoryModel,
    shown: HistoryDetail.Compare,
) {
    val older = shown.older
    val newer = shown.newer
    Text(
        "Comparing ${older.shortHash} with ${newer.shortHash}",
        Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
    )
    Text("From ${older.shortHash} ${older.subject} (${relative(older)})")
    Text("To ${newer.shortHash} ${newer.subject} (${relative(newer)})")
    Muted("The diff shows what changed between the two commits.")
    LinkButton("Stop comparing", { model.select(newer.hash) })
}

@Composable
private fun ChangedFiles(
    model: HistoryModel,
    files: List<ChangedFile>,
    selected: String?,
) {
    SectionHeader("Changed files", count = files.size)
    if (files.isEmpty()) {
        Muted("No file differs.")
        return
    }
    Muted("Select a file to show only its changes; select it again to show all of them.")
    files.forEach { file ->
        val from = file.originalPath?.let { " (from $it)" }.orEmpty()
        ListRow(
            selected = file.path == selected,
            description = "${file.status.label} ${file.path}$from",
            onClick = { model.selectFile(file.path) },
        ) {
            Badge(file.status.label)
            Text("${file.path}$from", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Every dialog History can open. Mounted once per window, next to the Tags dialogs "Tag…" hands over to. */
@Composable
fun HistoryDialogs(model: HistoryModel) {
    val dialog by model.dialog.collectAsState()
    val actions = model.actions
    when (val shown = dialog) {
        null -> {}

        is HistoryDialog.Filters -> {
            FiltersDialog(model, shown)
        }

        is HistoryDialog.Checkout -> {
            CheckoutDialog(model, shown)
        }

        is HistoryDialog.Branch -> {
            BranchNameDialog(
                start = "commit ${shown.commit.shortHash}",
                attempted = shown.attempted,
                error = shown.error,
                onCreate = { actions.createBranch(it) },
                onDismiss = model::dismiss,
            )
        }

        is HistoryDialog.Revert -> {
            ConfirmDialog(
                title = "Revert commit ${shown.commit.shortHash}?",
                message =
                    "A new commit is created that undoes the changes of \"${shown.commit.subject}\". " +
                        "The existing history stays as it is.",
                confirmLabel = "Revert",
                onConfirm = { actions.revert(shown.commit) },
                onDismiss = model::dismiss,
                destructive = false,
            )
        }

        is HistoryDialog.CherryPick -> {
            ConfirmDialog(
                title = "Cherry-pick commit ${shown.commit.shortHash}?",
                message =
                    "The changes of \"${shown.commit.subject}\" are applied to the current branch as a new commit.",
                confirmLabel = "Cherry-pick",
                onConfirm = { actions.cherryPick(shown.commit) },
                onDismiss = model::dismiss,
                destructive = false,
            )
        }

        is HistoryDialog.Reset -> {
            ResetDialog(model, shown)
        }

        is HistoryDialog.HardReset -> {
            ConfirmDialog(
                title = "Discard uncommitted changes and reset to ${shown.commit.shortHash}?",
                message = ResetMode.Hard.explanation,
                confirmLabel = "Reset and discard",
                onConfirm = { actions.reset(shown.commit, ResetMode.Hard) },
                onDismiss = model::dismiss,
            )
        }
    }
}

@Composable
private fun FiltersDialog(
    model: HistoryModel,
    shown: HistoryDialog.Filters,
) {
    val draft = shown.draft
    val wide = Modifier.fillMaxWidth()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    KeelDialog(
        "Filter history",
        model::dismiss,
        buttons = {
            SecondaryButton("Cancel", model::dismiss)
            PrimaryButton("Apply filters", { model.applyFilters() })
        },
    ) {
        KeelTextField(
            draft.ref.orEmpty(),
            { model.editFilters(draft.copy(ref = it)) },
            "Branch, tag or commit",
            wide,
            error = shown.refError,
            hint = "Leave empty to show every branch",
            focusRequester = focus,
        )
        val typed = draft.ref.orEmpty().trim()
        val suggestions = shown.refs.filter { it != typed && it.contains(typed, ignoreCase = true) }
        if (suggestions.isNotEmpty()) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
            ) {
                suggestions.take(MAX_REF_SUGGESTIONS).forEach { name ->
                    KeelChip(name, false, { model.editFilters(draft.copy(ref = name)) })
                }
            }
        }
        KeelTextField(
            draft.path,
            { model.editFilters(draft.copy(path = it)) },
            "Path",
            wide,
            hint = "A file or folder, relative to the repository",
            code = true,
        )
        KeelTextField(
            draft.since,
            { model.editFilters(draft.copy(since = it)) },
            "Since",
            wide,
            error = shown.sinceError,
            hint = HistoryModel.DATE_FORMAT_HINT,
        )
        KeelTextField(
            draft.until,
            { model.editFilters(draft.copy(until = it)) },
            "Until",
            wide,
            error = shown.untilError,
            hint = HistoryModel.DATE_FORMAT_HINT,
        )
    }
}

@Composable
private fun CheckoutDialog(
    model: HistoryModel,
    shown: HistoryDialog.Checkout,
) {
    val commit = shown.commit
    val actions = model.actions
    DetachedHeadDialog(
        title = "Check out commit ${commit.shortHash}?",
        target = "Commit ${commit.shortHash} ${commit.subject}.",
        onDismiss = model::dismiss,
        onBranch = { actions.askBranch(commit) },
        onDetach = { actions.checkoutDetached(commit) },
    ) {
        if (shown.branches.isNotEmpty()) {
            Muted("A branch already points at this commit. Switching to it keeps you on a branch.")
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
            ) {
                shown.branches.forEach { name -> SecondaryButton("Switch to $name", { actions.checkoutBranch(name) }) }
            }
        }
    }
}

@Composable
private fun ResetDialog(
    model: HistoryModel,
    shown: HistoryDialog.Reset,
) {
    val commit = shown.commit
    val actions = model.actions
    KeelDialog(
        "Reset the current branch to ${commit.shortHash}?",
        model::dismiss,
        buttons = {
            SecondaryButton("Cancel", model::dismiss)
            // A hard reset asks once more, so its button only leads on.
            if (shown.mode.destructive) {
                DangerButton("Reset hard…", { actions.confirmReset() })
            } else {
                PrimaryButton("Reset", { actions.confirmReset() })
            }
        },
    ) {
        Text("Commit ${commit.shortHash} ${commit.subject}.")
        Muted("Choose what happens to the commits that are undone and to your files.")
        Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
            ResetMode.entries.forEach { mode ->
                KeelChip(mode.title, mode == shown.mode, { actions.chooseResetMode(mode) })
            }
        }
        ResetMode.entries.forEach { mode ->
            val text = "${mode.title}: ${mode.explanation}"
            if (mode == shown.mode) Text(text) else Muted(text)
        }
    }
}
