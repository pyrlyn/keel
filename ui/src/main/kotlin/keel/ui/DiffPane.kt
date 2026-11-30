package keel.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.onClick
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import keel.core.DiffModel
import keel.core.DiffSelection
import keel.core.DiffState
import keel.core.DiffView
import keel.core.HunkRef
import keel.core.KeyAction
import keel.core.KeyContext
import keel.core.LineRef
import keel.core.Staging
import keel.git.DiffLine
import keel.git.DiffStatus
import keel.git.FileDiff
import keel.git.Hunk
import keel.git.IntraLine
import keel.git.LineKind
import keel.git.splitRows

/** One flattened row of the diff list. */
private sealed interface DiffRow {
    data class FileHeader(
        val file: FileDiff,
    ) : DiffRow

    data class Note(
        val text: String,
    ) : DiffRow

    data class HunkHeader(
        val ref: HunkRef,
        val hunk: Hunk,
    ) : DiffRow

    data class Line(
        val ref: HunkRef,
        val index: Int,
        val line: DiffLine,
        val emphasis: List<IntRange>,
    ) : DiffRow

    data class Split(
        val ref: HunkRef,
        val left: DiffLine?,
        val right: DiffLine?,
    ) : DiffRow
}

private const val BINARY_NOTE = "Binary file: there is no text to show."
private const val CONFLICT_NOTE = "This file has conflicts. Open the conflict resolver to see both sides."
private const val MODE_NOTE = "File mode changed"

private fun rows(
    files: List<FileDiff>,
    view: DiffView,
): List<DiffRow> =
    buildList {
        files.forEachIndexed { fileIndex, file ->
            add(DiffRow.FileHeader(file))
            when {
                file.binary -> {
                    add(DiffRow.Note(BINARY_NOTE))
                }

                file.combined -> {
                    add(DiffRow.Note(CONFLICT_NOTE))
                }

                file.hunks.isEmpty() && file.oldMode != file.newMode -> {
                    add(DiffRow.Note("$MODE_NOTE from ${file.oldMode} to ${file.newMode}."))
                }
            }
            file.hunks.forEachIndexed { hunkIndex, hunk ->
                val ref = HunkRef(fileIndex, hunkIndex)
                add(DiffRow.HunkHeader(ref, hunk))
                if (view.split) {
                    hunk.splitRows().forEach { add(DiffRow.Split(ref, it.left, it.right)) }
                } else {
                    val emphasis = if (view.wordDiff) IntraLine.forHunk(hunk) else emptyMap()
                    hunk.lines.forEachIndexed { index, line ->
                        add(DiffRow.Line(ref, index, line, emphasis[index].orEmpty()))
                    }
                }
            }
        }
    }

/**
 * The diff viewer: file headers, hunks and lines, with the toolbar toggles and, for diffs of the working
 * tree or index, staging of a hunk or of selected lines.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DiffPane(
    model: DiffModel,
    modifier: Modifier = Modifier,
    links: DiffLinks = DiffLinks(),
) {
    val state by model.state.collectAsState()
    val view by model.view.collectAsState()
    val selection by model.selection.collectAsState()
    var focusWithin by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    val searchFocus = remember { FocusRequester() }

    fun discard() {
        val confirm = links.confirmDiscard
        if (confirm == null) model.discardSelection() else confirm { model.discardSelection() }
    }
    KeyHandler(KeyContext.Diff) { action ->
        when (action) {
            KeyAction.NextHunk -> model.nextHunk()
            KeyAction.PreviousHunk -> model.previousHunk()
            KeyAction.ToggleWhitespace -> model.toggleWhitespace()
            KeyAction.ToggleSplit -> model.toggleSplit()
            else -> return@KeyHandler false
        }
        true
    }
    // Stage and Unstage mean "the hunk" only while focus is inside the diff; otherwise they mean the file.
    KeyHandler(KeyContext.Changes) { action ->
        when {
            !focusWithin || selection.hunk == null -> false
            action == KeyAction.Stage && model.staging == Staging.Worktree -> model.stageSelection() != null
            action == KeyAction.Unstage && model.staging == Staging.Index -> model.unstageSelection() != null
            else -> false
        }
    }
    KeyHandler(KeyContext.Global) { action ->
        if (action == KeyAction.Find && focusWithin) {
            searching = true
            true
        } else {
            false
        }
    }
    LaunchedEffect(searching) { if (searching) searchFocus.requestFocus() }

    Column(modifier.fillMaxSize().onFocusChanged { focusWithin = it.hasFocus }) {
        DiffToolbar(model, view, searching, onSearchToggle = { searching = !searching })
        if (searching) DiffSearchBar(model, searchFocus)
        when (val current = state) {
            is DiffState.NoSelection -> {
                EmptyState("No file selected", message = "Select a file to see its changes.")
            }

            is DiffState.Loading -> {
                LoadingState("Computing diff…")
            }

            is DiffState.Empty -> {
                EmptyState("No differences", message = current.reason)
            }

            is DiffState.TooLarge -> {
                EmptyState(
                    "This diff is very large",
                    message = "${current.changedLines} changed lines. Showing it may be slow.",
                ) { PrimaryButton("Open anyway", { model.openLarge() }) }
            }

            is DiffState.Failed -> {
                ErrorState(current.error, onRetry = { model.reload() }) {
                    val open = links.openExternally
                    val path = model.target.value?.pathOrNull()
                    if (open != null && path != null) SecondaryButton("Open externally", { open(path) })
                }
            }

            is DiffState.Loaded -> {
                DiffList(model, current.files, view, selection, links, ::discard)
            }
        }
    }
}

private fun keel.git.DiffTarget.pathOrNull(): String? =
    when (this) {
        is keel.git.DiffTarget.Worktree -> path
        is keel.git.DiffTarget.Index -> path
        is keel.git.DiffTarget.Untracked -> path
        is keel.git.DiffTarget.Commit -> path
        is keel.git.DiffTarget.Range -> path
        is keel.git.DiffTarget.Stash -> null
    }

@Composable
private fun DiffToolbar(
    model: DiffModel,
    view: DiffView,
    searching: Boolean,
    onSearchToggle: () -> Unit,
) {
    Toolbar {
        KeelChip(if (view.split) "Split view" else "Unified view", view.split, { model.toggleSplit() })
        KeelChip("Ignore whitespace", view.ignoreWhitespace, { model.toggleWhitespace() })
        KeelChip("Word diff", view.wordDiff, { model.toggleWordDiff() })
        KeelChip("Wrap", view.wrap, { model.toggleWrap() })
        LinkButton("Expand context (${view.contextLines} lines)", { model.expandContext() })
        LinkButton(if (searching) "Hide search" else "Search", onSearchToggle)
    }
}

@Composable
private fun DiffSearchBar(
    model: DiffModel,
    focus: FocusRequester,
) {
    val search by model.search.collectAsState()
    Toolbar {
        SearchField(
            search.query,
            model::setSearch,
            Modifier.width(Dimens.ListPaneWidth),
            label = "Search in diff",
            focusRequester = focus,
            onSubmit = model::nextMatch,
        )
        val count = search.matches.size
        Muted(
            when {
                search.query.isBlank() -> ""
                count == 0 -> "No matches"
                else -> "Match ${search.current + 1} of $count"
            },
        )
        LinkButton("Previous", model::previousMatch, enabled = count > 0)
        LinkButton("Next", model::nextMatch, enabled = count > 0)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DiffList(
    model: DiffModel,
    files: List<FileDiff>,
    view: DiffView,
    selection: DiffSelection,
    links: DiffLinks,
    onDiscard: () -> Unit,
) {
    val rows = remember(files, view.split, view.wordDiff) { rows(files, view) }
    val listState = rememberLazyListState()
    val horizontal = rememberScrollState()
    val search by model.search.collectAsState()
    var anchor by remember(selection.hunk) { mutableStateOf<Int?>(null) }
    LaunchedEffect(selection.hunk, rows) { reveal(listState, rows, selection.hunk) }

    fun pick(
        row: DiffRow.Line,
        extend: Boolean,
    ) {
        val from = anchor.takeIf { extend } ?: row.index
        anchor = from
        model.selectLines(row.ref, minOf(from, row.index)..maxOf(from, row.index))
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), listState) {
            itemsIndexed(rows) { _, row ->
                when (row) {
                    is DiffRow.FileHeader -> {
                        FileHeaderRow(row.file)
                    }

                    is DiffRow.Note -> {
                        Muted(row.text, Modifier.padding(Dimens.SpaceMd))
                    }

                    is DiffRow.HunkHeader -> {
                        HunkHeaderRow(model, row, selection, onDiscard)
                    }

                    is DiffRow.Line -> {
                        LineRow(
                            row,
                            style =
                                LineStyle(
                                    view.wrap,
                                    horizontal,
                                    row.matches(selection),
                                    row.matches(search.currentMatch),
                                ),
                            onPick = { extend -> pick(row, extend) },
                            onNumber =
                                links.blame?.let { blame ->
                                    { blame(files[row.ref.file].path, row.line.number()) }
                                },
                        )
                    }

                    is DiffRow.Split -> {
                        SplitRowView(
                            row,
                            view.wrap,
                            horizontal,
                            row.ref == selection.hunk,
                        ) { model.selectHunk(row.ref) }
                    }
                }
            }
        }
        VerticalScrollbar(rememberScrollbarAdapter(listState), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}

private fun DiffRow.Line.matches(selection: DiffSelection): Boolean =
    selection.hunk == ref && (selection.lines.isEmpty() || index in selection.lines)

private fun DiffRow.Line.matches(match: LineRef?): Boolean = match != null && match.hunk == ref && match.line == index

private fun DiffLine.number(): Int = newNumber ?: oldNumber ?: 1

/** Scrolls to the selected hunk only when it is off screen, so a click never makes the list jump. */
private suspend fun reveal(
    listState: LazyListState,
    rows: List<DiffRow>,
    ref: HunkRef?,
) {
    val index = rows.indexOfFirst { it is DiffRow.HunkHeader && it.ref == ref }
    if (index < 0) return
    val visible = listState.layoutInfo.visibleItemsInfo
    if (visible.none { it.index == index }) listState.scrollToItem(index)
}

@Composable
private fun FileHeaderRow(file: FileDiff) {
    val renamed = file.status == DiffStatus.Renamed || file.status == DiffStatus.Copied
    val path = if (renamed && file.oldPath != null) "${file.oldPath} → ${file.newPath}" else file.path
    val modes =
        when {
            file.oldMode != null && file.newMode != null && file.oldMode != file.newMode -> {
                "mode ${file.oldMode} → ${file.newMode}"
            }

            else -> {
                ""
            }
        }
    Row(
        Modifier
            .fillMaxWidth()
            .background(keelColors.sidebar)
            .padding(horizontal = Dimens.SpaceMd, vertical = Dimens.SpaceXs)
            .semantics(mergeDescendants = true) { heading() },
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(path, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, overflow = TextOverflow.Ellipsis)
        if (modes.isNotEmpty()) Muted(modes)
        if (file.binary) Badge("Binary")
        Badge(file.status.label)
    }
}

@Composable
private fun HunkHeaderRow(
    model: DiffModel,
    row: DiffRow.HunkHeader,
    selection: DiffSelection,
    onDiscard: () -> Unit,
) {
    val isSelected = selection.hunk == row.ref
    val lines = isSelected && selection.lines.isNotEmpty()
    val what = if (lines) "selected lines" else "hunk"
    val available = model.stagingAvailability
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (isSelected) keelColors.selection else keelColors.background)
            .clickable { model.selectHunk(row.ref) }
            .semantics { selected = isSelected }
            .padding(horizontal = Dimens.SpaceMd),
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            row.hunk.header,
            Modifier.weight(1f),
            color = keelColors.textMuted,
            style = LocalCodeStyle.current,
            maxLines = 1,
        )

        fun act(run: () -> Unit) {
            // The buttons act on this hunk even when another one was selected a moment ago.
            if (!isSelected) model.selectHunk(row.ref)
            run()
        }
        when (model.staging) {
            Staging.Worktree -> {
                LinkButton("Stage $what", { act { model.stageSelection() } }, enabled = available.enabled)
                LinkButton("Discard $what", { act(onDiscard) }, enabled = available.enabled)
            }

            Staging.Index -> {
                LinkButton("Unstage $what", { act { model.unstageSelection() } }, enabled = available.enabled)
            }

            Staging.None -> {}
        }
    }
    if (model.staging != Staging.None && !available.enabled && isSelected) {
        Muted(available.reason.orEmpty(), Modifier.padding(horizontal = Dimens.SpaceMd))
    }
}

private data class LineStyle(
    val wrap: Boolean,
    val horizontal: ScrollState,
    val selected: Boolean,
    val searchHit: Boolean,
)

@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
private fun LineRow(
    row: DiffRow.Line,
    style: LineStyle,
    onPick: (extend: Boolean) -> Unit,
    onNumber: (() -> Unit)?,
) {
    val line = row.line
    val colors = keelColors
    val background =
        when {
            style.searchHit -> colors.warning.copy(alpha = SEARCH_HIT_ALPHA)
            line.kind == LineKind.Added -> colors.addedBackground
            line.kind == LineKind.Removed -> colors.removedBackground
            else -> Color.Transparent
        }
    val number = line.newNumber ?: line.oldNumber
    val description = "${line.kind.label} line ${number ?: ""}: ${line.text}" + if (style.selected) ", selected" else ""
    Row(
        Modifier
            .fillMaxWidth()
            .background(background)
            .background(if (style.selected && line.kind != LineKind.Context) colors.selection else Color.Transparent)
            .onClick(keyboardModifiers = { isShiftPressed }, onClick = { onPick(true) })
            .onClick(keyboardModifiers = { !isShiftPressed }, onClick = { onPick(false) })
            // Dragging across lines with the button held extends the selection, like Shift-click.
            .onPointerEvent(PointerEventType.Enter) { if (it.buttons.isPrimaryPressed) onPick(true) }
            .semantics(mergeDescendants = true) {
                contentDescription = description
                selected = style.selected
            },
    ) {
        Gutter(line.oldNumber, onNumber)
        Gutter(line.newNumber, onNumber)
        Text(line.kind.prefix.toString(), Modifier.width(Dimens.SpaceLg), style = LocalCodeStyle.current)
        CodeText(emphasized(line, row.emphasis), style.wrap, style.horizontal, Modifier.weight(1f))
    }
}

private const val SEARCH_HIT_ALPHA = 0.35f

@Composable
private fun emphasized(
    line: DiffLine,
    ranges: List<IntRange>,
): AnnotatedString {
    val colors = keelColors
    val tone = if (line.kind == LineKind.Added) colors.addedEmphasis else colors.removedEmphasis
    return buildAnnotatedString {
        append(line.text)
        ranges.forEach { range ->
            val end = minOf(range.last + 1, line.text.length)
            if (range.first < end) addStyle(SpanStyle(background = tone), range.first, end)
        }
    }
}

@Composable
private fun Gutter(
    number: Int?,
    onClick: (() -> Unit)?,
) {
    val base = Modifier.width(Dimens.GutterWidth).padding(horizontal = Dimens.SpaceXs)
    Text(
        number?.toString().orEmpty(),
        if (onClick != null &&
            number != null
        ) {
            base.clickable(onClickLabel = "Blame this line", onClick = onClick)
        } else {
            base
        },
        color = keelColors.textMuted,
        style = LocalCodeStyle.current,
        maxLines = 1,
    )
}

/** One line of code in the code font: wrapped, or scrolled sideways with every other line. */
@Composable
internal fun CodeText(
    text: AnnotatedString,
    wrap: Boolean,
    horizontal: ScrollState,
    modifier: Modifier = Modifier,
) {
    Text(
        text,
        if (wrap) modifier else modifier.horizontalScroll(horizontal),
        style = LocalCodeStyle.current,
        softWrap = wrap,
        maxLines = if (wrap) Int.MAX_VALUE else 1,
    )
}

@Composable
private fun SplitRowView(
    row: DiffRow.Split,
    wrap: Boolean,
    horizontal: ScrollState,
    hunkSelected: Boolean,
    onPick: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onPick).semantics { selected = hunkSelected }) {
        SplitSide(row.left, row.left?.oldNumber, wrap, horizontal, Modifier.weight(1f))
        Box(Modifier.width(Dimens.Border).background(keelColors.border))
        SplitSide(row.right, row.right?.newNumber, wrap, horizontal, Modifier.weight(1f))
    }
}

@Composable
private fun SplitSide(
    line: DiffLine?,
    number: Int?,
    wrap: Boolean,
    horizontal: ScrollState,
    modifier: Modifier,
) {
    val colors = keelColors
    val background =
        when (line?.kind) {
            LineKind.Added -> colors.addedBackground
            LineKind.Removed -> colors.removedBackground
            else -> Color.Transparent
        }
    Row(
        modifier.background(background).semantics(mergeDescendants = true) {
            contentDescription =
                line?.let { "${it.kind.label} line ${number ?: ""}: ${it.text}" } ?: "no line on this side"
        },
    ) {
        Gutter(number, null)
        Text(
            line
                ?.kind
                ?.prefix
                ?.toString()
                .orEmpty(),
            Modifier.width(Dimens.SpaceLg),
            style = LocalCodeStyle.current,
        )
        CodeText(AnnotatedString(line?.text.orEmpty()), wrap, horizontal, Modifier.weight(1f))
    }
}
