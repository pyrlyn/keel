package keel.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import keel.core.BlameDialog
import keel.core.BlameModel
import keel.core.BlameSearch
import keel.core.BlameState
import keel.core.KeyAction
import keel.core.KeyContext
import keel.core.Loadable
import keel.core.Severity
import keel.core.TimeText
import keel.git.BlameLine
import keel.git.CommitDetail

private const val PATH_WEIGHT = 2f
private const val SAME_COMMIT_ALPHA = 0.45f
private const val MATCH_ALPHA = 0.35f
private val BlameGutterWidth = 240.dp
private val DiffDialogHeight = 420.dp

private const val NO_FILE_MESSAGE =
    "Enter a path above, or arrive here from a line number in a diff or from a commit in History."
private const val OTHER_REVISION = "To blame another revision, change the commit above."

/** Who last changed a line, in words: the gutter shows it once per group, a screen reader needs it per line. */
private fun describe(line: BlameLine): String =
    if (line.uncommitted) {
        "Line ${line.number}, not committed yet"
    } else {
        "Line ${line.number}, ${line.author}, ${TimeText.relative(line.authorTime)}, commit ${line.shortHash}"
    }

private fun gutterLabel(line: BlameLine): String =
    if (line.uncommitted) {
        "Not committed yet"
    } else {
        "${line.shortHash} ${line.author}, ${TimeText.relative(line.authorTime)}"
    }

/** The Blame screen: a file at a revision with the commit that last changed each line beside it. */
@Composable
fun BlameScreen(
    model: BlameModel,
    modifier: Modifier = Modifier,
) {
    ReloadOnChange(model.workspace) { model.load() }
    val state by model.state.collectAsState()
    val searchFocus = remember { FocusRequester() }
    val hasText = state is BlameState.Loaded || state is BlameState.Plain
    // A line without an older revision still takes the "older" key: the model answers with a notice.
    KeyHandler(KeyContext.Blame) { action ->
        when (action) {
            KeyAction.NextBlameLine -> model.moveLine(1) != null
            KeyAction.PreviousBlameLine -> model.moveLine(-1) != null
            KeyAction.NextBlameGroup -> model.nextGroup() != null
            KeyAction.PreviousBlameGroup -> model.previousGroup() != null
            KeyAction.OpenBlameCommit -> (model.selected != null).also { if (it) model.openInHistory() }
            KeyAction.OlderRevision -> (model.selected != null).also { if (it) model.older() }
            else -> false
        }
    }
    KeyHandler(KeyContext.Global) { action ->
        // The search field exists only while there is text to search.
        (action == KeyAction.Find && hasText).also { if (it) searchFocus.requestFocus() }
    }
    Column(modifier.fillMaxSize()) {
        BlameHeader(model, searchFocus, hasText)
        when (val shown = state) {
            BlameState.NoFile -> {
                EmptyState("No file selected", message = NO_FILE_MESSAGE)
            }

            BlameState.Loading -> {
                LoadingState("Computing blame…")
            }

            is BlameState.Failed -> {
                BlameFailure(model, shown)
            }

            is BlameState.Loaded -> {
                Row(Modifier.weight(1f)) {
                    BlameLines(model, shown.result.lines, Modifier.weight(1f))
                    Box(Modifier.width(Dimens.Border).fillMaxHeight().background(keelColors.border))
                    Box(Modifier.width(Dimens.DetailPaneWidth).fillMaxHeight()) { CommitPanel(model) }
                }
            }

            is BlameState.Plain -> {
                Banner(
                    Severity.Info,
                    "Shown without blame",
                    Modifier.padding(horizontal = Dimens.SpaceMd),
                    message = "This is the file's text only; who changed each line is not known.",
                ) {
                    LinkButton("Try blame again", { model.load() })
                }
                PlainLines(model, shown.lines, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun BlameFailure(
    model: BlameModel,
    shown: BlameState.Failed,
) {
    val trail by model.trail.collectAsState()
    Column(Modifier.fillMaxSize()) {
        ErrorState(shown.error, Modifier.weight(1f), onRetry = { model.load() }) {
            if (shown.canShowPlain) SecondaryButton("Show the file without blame", { model.showPlain() })
            if (trail.isNotEmpty()) SecondaryButton("Back to the previous revision", { model.back() })
        }
        Muted(OTHER_REVISION, Modifier.fillMaxWidth().padding(Dimens.SpaceMd))
    }
}

/** The path and commit selector, the move-detection toggle and the search in the file. */
@Composable
private fun BlameHeader(
    model: BlameModel,
    searchFocus: FocusRequester,
    hasText: Boolean,
) {
    val target by model.target.collectAsState()
    val trail by model.trail.collectAsState()
    val moves by model.detectMoves.collectAsState()
    // The fields are a draft until "Blame" is pressed; arriving at another file or revision resets them.
    var path by remember(target) { mutableStateOf(target?.path.orEmpty()) }
    var revision by remember(target) { mutableStateOf(target?.revision ?: BlameModel.HEAD) }
    val apply = { model.open(path, revision) }
    Toolbar {
        KeelTextField(path, { path = it }, "Path", Modifier.weight(PATH_WEIGHT), code = true, onSubmit = { apply() })
        KeelTextField(
            revision,
            { revision = it },
            "Commit, branch or tag",
            Modifier.weight(1f),
            code = true,
            onSubmit = { apply() },
        )
        PrimaryButton("Blame", { apply() })
        if (trail.isNotEmpty()) SecondaryButton("Back", { model.back() })
    }
    Toolbar {
        LabeledCheckbox("Follow moved and copied lines", moves, { model.toggleDetectMoves() })
        if (hasText) BlameSearchBar(model, searchFocus)
    }
}

@Composable
private fun RowScope.BlameSearchBar(
    model: BlameModel,
    searchFocus: FocusRequester,
) {
    val search by model.search.collectAsState()
    SearchField(
        search.query,
        model::setSearch,
        Modifier.weight(1f),
        label = "Search in file",
        focusRequester = searchFocus,
        onSubmit = { model.nextMatch() },
    )
    if (search.query.isNotBlank()) {
        Muted(matchCount(search))
        LinkButton("Previous", { model.previousMatch() }, enabled = search.matches.isNotEmpty())
        LinkButton("Next", { model.nextMatch() }, enabled = search.matches.isNotEmpty())
    }
}

private fun matchCount(search: BlameSearch): String =
    if (search.matches.isEmpty()) "No match" else "${search.current + 1} of ${search.matches.size}"

/** How one line is painted: its place in the selection and in the search. */
private data class LineLook(
    val selected: Boolean,
    val sameCommit: Boolean,
    val match: Boolean,
    val wrap: Boolean,
)

@Composable
private fun lineBackground(look: LineLook): Color {
    val colors = keelColors
    return when {
        look.selected -> colors.selection
        look.match -> colors.warning.copy(alpha = MATCH_ALPHA)
        look.sameCommit -> colors.selection.copy(alpha = colors.selection.alpha * SAME_COMMIT_ALPHA)
        else -> Color.Transparent
    }
}

@Composable
private fun BlameLines(
    model: BlameModel,
    lines: List<BlameLine>,
    modifier: Modifier,
) {
    val selectedLine by model.selectedLine.collectAsState()
    val search by model.search.collectAsState()
    val settings by model.workspace.app.settings.value
        .collectAsState()
    val wrap = settings.diff.wrap
    val selectedHash = lines.firstOrNull { it.number == selectedLine }?.hash
    val listState = rememberLazyListState()
    val horizontal = rememberScrollState()
    KeepInView(listState, (selectedLine ?: 0) - 1)
    SelectionContainer(modifier) {
        LazyColumn(Modifier.fillMaxSize().semantics { collectionInfo = CollectionInfo(lines.size, 1) }, listState) {
            itemsIndexed(lines, key = { _, line -> line.number }) { index, line ->
                val first = index == 0 || lines[index - 1].hash != line.hash
                val look =
                    LineLook(
                        selected = line.number == selectedLine,
                        sameCommit = line.hash == selectedHash,
                        match = line.number in search.matches,
                        wrap = wrap,
                    )
                BlameLineRow(line, first, look, horizontal) { model.selectLine(line.number) }
            }
        }
    }
}

@Composable
private fun BlameLineRow(
    line: BlameLine,
    first: Boolean,
    look: LineLook,
    horizontal: ScrollState,
    onPick: () -> Unit,
) {
    val description = describe(line) + if (look.match) ", search match" else ""
    Column(Modifier.fillMaxWidth().background(lineBackground(look))) {
        // A rule above each group stands in for the gutter label that only its first line carries.
        if (first) Box(Modifier.fillMaxWidth().height(Dimens.Border).background(keelColors.border))
        Row(verticalAlignment = Alignment.Top) {
            DisableSelection {
                Row(
                    Modifier
                        .clickable(role = Role.Button, onClick = onPick)
                        .semantics {
                            contentDescription = description
                            selected = look.selected
                        }.padding(horizontal = Dimens.SpaceSm),
                    horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
                ) {
                    Muted(if (first) gutterLabel(line) else "", Modifier.width(BlameGutterWidth), maxLines = 1)
                    LineNumber(line.number)
                }
            }
            CodeText(AnnotatedString(line.text), look.wrap, horizontal, Modifier.weight(1f))
        }
    }
}

@Composable
private fun LineNumber(number: Int) {
    Text(
        number.toString(),
        Modifier.width(Dimens.GutterWidth),
        color = keelColors.textMuted,
        style = LocalCodeStyle.current,
        textAlign = TextAlign.End,
        maxLines = 1,
    )
}

/** The file's text alone, shown when blame failed and the user asked for the text anyway. */
@Composable
private fun PlainLines(
    model: BlameModel,
    lines: List<String>,
    modifier: Modifier,
) {
    val selectedLine by model.selectedLine.collectAsState()
    val search by model.search.collectAsState()
    val settings by model.workspace.app.settings.value
        .collectAsState()
    val listState = rememberLazyListState()
    val horizontal = rememberScrollState()
    KeepInView(listState, (selectedLine ?: 0) - 1)
    SelectionContainer(modifier) {
        LazyColumn(Modifier.fillMaxSize().semantics { collectionInfo = CollectionInfo(lines.size, 1) }, listState) {
            itemsIndexed(lines) { index, text ->
                val number = index + 1
                val look = LineLook(number == selectedLine, false, number in search.matches, settings.diff.wrap)
                Row(Modifier.fillMaxWidth().background(lineBackground(look))) {
                    DisableSelection {
                        Box(
                            Modifier
                                .clickable(role = Role.Button) { model.selectLine(number) }
                                .semantics {
                                    contentDescription = "Line $number"
                                    selected = look.selected
                                }.padding(horizontal = Dimens.SpaceSm),
                        ) {
                            LineNumber(number)
                        }
                    }
                    CodeText(AnnotatedString(text), look.wrap, horizontal, Modifier.weight(1f))
                }
            }
        }
    }
}

/** The commit behind the selected line and what can be done with it. */
@Composable
private fun CommitPanel(model: BlameModel) {
    val commit by model.commit.collectAsState()
    val selectedLine by model.selectedLine.collectAsState()
    when (val shown = commit) {
        null -> {
            if (selectedLine == null) {
                EmptyState("No line selected", message = "Select a line to see the commit that last changed it.")
            } else {
                EmptyState("Not committed yet", message = "Line $selectedLine has changes that are not in any commit.")
            }
        }

        Loadable.Loading -> {
            LoadingState("Loading commit…")
        }

        is Loadable.Failed -> {
            ErrorState(shown.error)
        }

        is Loadable.Ready -> {
            CommitFacts(model, shown.value)
        }
    }
}

@Composable
private fun CommitFacts(
    model: BlameModel,
    detail: CommitDetail,
) {
    val commit = detail.commit
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Dimens.SpaceLg),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
    ) {
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
                Text(commit.subject, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                if (detail.body.isNotBlank()) Text(detail.body.trim())
                Text("Commit ${commit.hash}", style = LocalCodeStyle.current, overflow = TextOverflow.Ellipsis)
                val written = commit.authorDate.toInstant()
                Text("${commit.authorName} <${commit.authorEmail}>")
                Muted("${TimeText.absolute(written)} (${TimeText.relative(written)})")
            }
        }
        PrimaryButton("Open in History", { model.openInHistory() }, shortcut = KeyAction.OpenBlameCommit.shortcut)
        SecondaryButton("Show diff", { model.showDiff() })
        SecondaryButton("Older revision", { model.older() }, shortcut = KeyAction.OlderRevision.shortcut)
        Muted("Older revision blames the file as it was before this commit changed the selected line.")
    }
}

/** The one dialog Blame opens: what the selected line's commit changed in the file. */
@Composable
fun BlameDialogs(model: BlameModel) {
    val dialog by model.dialog.collectAsState()
    when (val shown = dialog) {
        null -> {}

        is BlameDialog.Diff -> {
            KeelDialog(
                "Changes to ${shown.path} in ${shown.shortHash}",
                model::dismiss,
                wide = true,
                buttons = { PrimaryButton("Close", model::dismiss) },
            ) {
                // The dialog's body scrolls, so the diff inside it needs a height of its own.
                DiffPane(model.diff, Modifier.height(DiffDialogHeight))
            }
        }
    }
}
