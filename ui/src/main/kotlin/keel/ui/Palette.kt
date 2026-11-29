package keel.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import keel.core.CommandCategory
import keel.core.Keys
import keel.core.PaletteItem
import keel.core.PaletteModel
import keel.core.PaletteOutcome
import keel.core.Severity

const val PALETTE_TITLE = "Command palette"
const val PALETTE_HINT = "Type a command, a repository or a branch"
const val PALETTE_NO_MATCHES = "No matches"
const val PALETTE_FOOTER = "Up and Down move the highlight. Enter runs it. Escape closes."

private val PaletteListHeight = 360.dp
private val MarkSize = 14.dp
private val MarkStroke = 1.5.dp

/** Fractions of the mark's box that the three category drawings are built from. */
private object Mark {
    const val NEAR = 0.2f
    const val MIDDLE = 0.5f
    const val FAR = 0.8f
    const val DOT = 0.12f
}

/**
 * The command palette: a search field over ranked results, driven from the keyboard.
 *
 * [busy] names something still loading (branches, say); typing is never blocked by it. The same panel
 * serves as the branch switcher, with another [title] and a model that lists branches.
 */
@Composable
fun PaletteDialog(
    model: PaletteModel,
    onDismiss: () -> Unit,
    title: String = PALETTE_TITLE,
    hint: String = PALETTE_HINT,
    busy: String? = null,
) {
    val keys = LocalKeys.current
    DisposableEffect(keys) {
        keys.modals++
        onDispose { keys.modals-- }
    }
    val query by model.query.collectAsState()
    val items by model.items.collectAsState()
    val highlight by model.highlight.collectAsState()
    val message by model.message.collectAsState()
    val focus = remember { FocusRequester() }
    val run = { if (model.invoke() == PaletteOutcome.Ran) onDismiss() }
    LaunchedEffect(Unit) {
        model.reset()
        focus.requestFocus()
    }
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            Modifier.width(Dimens.WideDialogWidth).semantics { paneTitle = title },
            shape = RoundedCornerShape(Dimens.Corner),
            border = BorderStroke(Dimens.Border, keelColors.border),
            tonalElevation = Dimens.SpaceXs,
        ) {
            Column(
                Modifier.padding(Dimens.SpaceMd).onPreviewKeyEvent { event ->
                    when (event.toShortcut()?.takeIf { !it.primary && !it.alt }?.key) {
                        Keys.UP -> model.move(-1)
                        Keys.DOWN -> model.move(1)
                        else -> return@onPreviewKeyEvent false
                    }
                    true
                },
                verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
            ) {
                KeelTextField(
                    query,
                    model::setQuery,
                    title,
                    Modifier.fillMaxWidth(),
                    hint = hint,
                    focusRequester = focus,
                    onSubmit = run,
                )
                message?.let { Banner(Severity.Warning, "Not available", message = it) }
                if (busy != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
                        Spinner()
                        Muted(busy)
                    }
                }
                PaletteResults(items, highlight, query) { index ->
                    model.highlight(index)
                    run()
                }
                Muted(PALETTE_FOOTER)
            }
        }
    }
}

@Composable
private fun PaletteResults(
    items: List<PaletteItem>,
    highlight: Int,
    query: String,
    onPick: (Int) -> Unit,
) {
    if (items.isEmpty()) {
        Muted(
            if (query.isBlank()) PALETTE_NO_MATCHES else "$PALETTE_NO_MATCHES for \"$query\"",
            Modifier.padding(Dimens.SpaceMd).semantics { liveRegion = LiveRegionMode.Polite },
        )
        return
    }
    val list = rememberLazyListState()
    LaunchedEffect(highlight, items) { if (highlight in items.indices) list.animateScrollToItem(highlight) }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = PaletteListHeight), state = list) {
        itemsIndexed(items, key = { _, item -> item.command.id }) { index, item ->
            PaletteRow(item, selected = index == highlight) { onPick(index) }
        }
    }
}

@Composable
private fun PaletteRow(
    item: PaletteItem,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val command = item.command
    val shortcut = command.shortcut
    val description =
        listOfNotNull(
            command.title,
            item.subtitle,
            shortcut?.spoken(),
            "Unavailable".takeIf { !item.availability.enabled },
        ).joinToString(". ")
    // The highlighted row is a live region so moving the highlight is announced, not only drawn.
    val announce = if (selected) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier
    ListRow(selected, description, onClick, announce) {
        val tone = if (item.availability.enabled) keelColors.text else keelColors.textMuted
        CategoryMark(command.category, tone)
        Column(Modifier.weight(1f)) {
            Text(emphasized(command.title, item.positions), color = tone, maxLines = 1)
            item.subtitle?.let { Muted(it, maxLines = 1) }
        }
        if (shortcut != null) {
            Text(
                shortcut.label(),
                Modifier.semantics { contentDescription = shortcut.spoken() },
                color = keelColors.textMuted,
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

/** The title with the characters the query matched in bold. */
private fun emphasized(
    title: String,
    positions: List<Int>,
) = buildAnnotatedString {
    val matched = positions.toSet()
    title.forEachIndexed { index, char ->
        if (index in matched) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(char) } else append(char)
    }
}

/** A small drawing per category, decoration only: the row's accessible name already says what it is. */
@Composable
private fun CategoryMark(
    category: CommandCategory,
    tone: Color,
) {
    Canvas(Modifier.size(MarkSize)) {
        when (category) {
            CommandCategory.Commands -> chevron(tone)
            CommandCategory.Repositories -> folder(tone)
            CommandCategory.Branches -> fork(tone)
        }
    }
}

private fun DrawScope.at(
    x: Float,
    y: Float,
) = Offset(size.width * x, size.height * y)

private fun DrawScope.chevron(tone: Color) {
    drawLine(tone, at(Mark.NEAR, Mark.NEAR), at(Mark.FAR, Mark.MIDDLE), MarkStroke.toPx())
    drawLine(tone, at(Mark.FAR, Mark.MIDDLE), at(Mark.NEAR, Mark.FAR), MarkStroke.toPx())
}

private fun DrawScope.folder(tone: Color) {
    val span = Mark.FAR - Mark.NEAR
    drawRect(
        tone,
        at(Mark.NEAR, Mark.NEAR),
        Size(size.width * span, size.height * span),
        style = Stroke(MarkStroke.toPx()),
    )
    drawLine(tone, at(Mark.NEAR, Mark.MIDDLE), at(Mark.FAR, Mark.MIDDLE), MarkStroke.toPx())
}

private fun DrawScope.fork(tone: Color) {
    drawLine(tone, at(Mark.NEAR, Mark.NEAR), at(Mark.NEAR, Mark.FAR), MarkStroke.toPx())
    drawLine(tone, at(Mark.NEAR, Mark.MIDDLE), at(Mark.FAR, Mark.NEAR), MarkStroke.toPx())
    drawCircle(tone, size.minDimension * Mark.DOT, at(Mark.FAR, Mark.NEAR))
}
