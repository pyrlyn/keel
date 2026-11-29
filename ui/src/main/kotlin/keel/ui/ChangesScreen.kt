package keel.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import keel.core.ChangeFilter
import keel.core.ChangesDialog
import keel.core.ChangesModel
import keel.core.KeyAction
import keel.core.KeyContext
import keel.core.Loadable
import keel.git.ChangeArea
import keel.git.ChangeKind
import keel.git.FileChange
import keel.git.RepoStatus

/** The composer never takes more than this share of the list pane, so the file list stays in reach. */
private const val COMPOSER_MAX_FRACTION = 0.6f

/** Up to this many files are named in the discard confirmation; beyond it only the count is shown. */
private const val DISCARD_NAMES_LIMIT = 5

/**
 * The Changes view: the working tree's files grouped by state, the diff of the selected one, and the
 * commit composer docked under the list.
 */
@Composable
fun ChangesScreen(
    model: ChangesModel,
    modifier: Modifier = Modifier,
) {
    val status by model.status.collectAsState()
    // Registered before the diff pane's handler, which is therefore asked first and takes S and U for the
    // selected hunk while the keyboard is inside the diff.
    KeyHandler(KeyContext.Changes) { action -> changesKey(model, action) }
    ReloadOnChange(model.workspace) { model.load() }
    Column(modifier.fillMaxSize()) {
        when (val current = status) {
            is Loadable.Loading -> LoadingState("Reading the working tree…")
            is Loadable.Failed -> ErrorState(current.error, onRetry = { model.workspace.refreshAsync() })
            is Loadable.Ready -> ChangesContent(model, current.value)
        }
    }
}

/** Every confirmation of the Changes view and its composer. Mounted once per window, outside the screen. */
@Composable
fun ChangesDialogs(model: ChangesModel) {
    val dialog by model.dialog.collectAsState()
    when (val asked = dialog) {
        is ChangesDialog.DiscardFiles -> {
            ConfirmDialog(
                title = "Discard changes?",
                message = discardMessage(asked.changes),
                confirmLabel = DISCARD_CONFIRM,
                onConfirm = { model.confirmDiscard() },
                onDismiss = { model.dismissDialog() },
            )
        }

        ChangesDialog.DiscardSelection -> {
            ConfirmDialog(
                title = "Discard the selected changes?",
                message = "The selected hunk or lines will be removed from the working tree. $NO_WAY_BACK",
                confirmLabel = DISCARD_CONFIRM,
                onConfirm = { model.confirmDiscard() },
                onDismiss = { model.dismissDialog() },
            )
        }

        null -> {}
    }
    CommitDialogs(model.commit)
}

private const val DISCARD_CONFIRM = "Discard changes"
private const val NO_WAY_BACK = "Git cannot bring this back."

private fun discardMessage(changes: List<FileChange>): String {
    val names = if (changes.size <= DISCARD_NAMES_LIMIT) changes.joinToString { it.path } else "${changes.size} files"
    val effect =
        when (changes.count { it.area == ChangeArea.Untracked }) {
            0 -> "Unstaged changes in $names will be thrown away."
            changes.size -> "Untracked, and about to be deleted: $names."
            else -> "Unstaged changes in $names will be thrown away; the untracked files among them will be deleted."
        }
    return "$effect $NO_WAY_BACK"
}

private fun changesKey(
    model: ChangesModel,
    action: KeyAction,
): Boolean =
    when (action) {
        KeyAction.Stage -> model.stageSelected() != null
        KeyAction.Unstage -> model.unstageSelected() != null
        KeyAction.NextFile -> model.next()
        KeyAction.PreviousFile -> model.previous()
        else -> false
    }

@Composable
private fun ColumnScope.ChangesContent(
    model: ChangesModel,
    status: RepoStatus,
) {
    val filter by model.filter.collectAsState()
    val query by model.query.collectAsState()
    val desktop = LocalDesktop.current
    val links =
        remember(model, desktop) {
            DiffLinks(
                openExternally = { path -> desktop.open(model.fileOf(path), model.editor) },
                blame = { path, _ -> model.blame(path) },
                confirmDiscard = { model.askDiscardSelection() },
            )
        }
    Toolbar {
        ChangeFilter.entries.forEach { entry -> KeelChip(entry.label, entry == filter, { model.setFilter(entry) }) }
        SearchField(query, { model.setQuery(it) }, Modifier.weight(1f), label = "Filter by path")
        SecondaryButton("Stage all", { model.stageAll() }, enabled = status.changes.any(model::canStage))
        SecondaryButton("Unstage all", { model.unstageAll() }, enabled = status.hasStaged)
    }
    TwoPane(
        Modifier.weight(1f),
        list = { ListPane(model, status, remember(status, filter, query) { model.visible(status) }) },
        detail = { DiffPane(model.diff, links = links) },
    )
}

@Composable
private fun ListPane(
    model: ChangesModel,
    status: RepoStatus,
    rows: List<FileChange>,
) {
    val listFocus = remember { FocusRequester() }
    val committed by model.commit.committed.collectAsState()
    // After a commit the message is gone and the next thing to do is in the list.
    LaunchedEffect(committed) { if (committed > 0) listFocus.requestFocus() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val composerMax = maxHeight * COMPOSER_MAX_FRACTION
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().focusRequester(listFocus)) {
                when {
                    status.clean -> NoChanges(model)
                    rows.isEmpty() -> EmptyState("No matching files", message = "Clear the search or choose All.")
                    else -> FileList(model, rows)
                }
            }
            Box(Modifier.fillMaxWidth().height(Dimens.Border).background(keelColors.border))
            CommitComposer(model.commit, Modifier.heightIn(max = composerMax))
        }
    }
}

@Composable
private fun NoChanges(model: ChangesModel) {
    EmptyState("No local changes", message = "The working tree matches the last commit.") {
        SecondaryButton("Open History", { model.openHistory() })
        // Without a pull wired in, the shortcut leads to where pulling is done.
        SecondaryButton(if (model.onPull != null) "Pull" else "Open Remotes", { model.pull() })
    }
}

@Composable
private fun FileList(
    model: ChangesModel,
    rows: List<FileChange>,
) {
    val selected by model.selected.collectAsState()
    // Keys keep the scroll position and focus where they were when a refresh replaces the rows.
    LazyColumn(Modifier.fillMaxSize()) {
        rows.groupBy { it.area }.forEach { (area, changes) ->
            item(key = area.name) { SectionHeader(area.label, count = changes.size) }
            items(
                changes,
                key = { "${it.area.name}:${it.path}" },
            ) { change -> FileRow(model, change, change == selected) }
        }
    }
}

@Composable
private fun FileRow(
    model: ChangesModel,
    change: FileChange,
    selected: Boolean,
) {
    val desktop = LocalDesktop.current
    val open: (() -> Unit)? =
        // A deleted file has nothing to open.
        if (change.kind == ChangeKind.Deleted) null else ({ desktop.open(model.fileOf(change.path), model.editor) })
    ListRow(selected, rowDescription(change), { model.select(change) }, onDoubleClick = open) {
        Muted(change.kind.label, maxLines = 1)
        Text(
            change.originalPath?.let { "$it → ${change.path}" } ?: change.path,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis,
        )
        if (change.submodule) Badge("Submodule")
        // Only the selected row carries its actions, so a long list stays readable; S and U do the same.
        if (selected) RowActions(model, change)
    }
}

/** Everything the row shows, as one sentence for a screen reader. */
private fun rowDescription(change: FileChange): String =
    listOfNotNull(
        change.path,
        change.originalPath?.let { "renamed from $it" },
        change.kind.label,
        change.area.label,
        "submodule".takeIf { change.submodule },
    ).joinToString()

@Composable
private fun RowActions(
    model: ChangesModel,
    change: FileChange,
) {
    when (change.area) {
        ChangeArea.Staged -> {
            LinkButton("Unstage", { model.unstage(listOf(change)) })
        }

        ChangeArea.Conflicted -> {
            LinkButton("Resolve", { model.openResolver() })
        }

        ChangeArea.Unstaged, ChangeArea.Untracked -> {
            LinkButton("Stage", { model.stage(listOf(change)) })
            LinkButton("Discard", { model.askDiscard(listOf(change)) })
        }
    }
}
