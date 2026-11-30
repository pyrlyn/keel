package keel.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import keel.core.Severity
import keel.core.Shortcut
import keel.core.UserError
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

/** Copies text to the system clipboard. Replaced in tests, which must not touch the real clipboard. */
val LocalCopyText =
    staticCompositionLocalOf<(String) -> Unit> {
        { text -> Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null) }
    }

@Composable
fun PrimaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shortcut: Shortcut? = null,
) {
    Button(onClick, modifier, enabled, shape = RoundedCornerShape(Dimens.Corner)) { ButtonLabel(label, shortcut) }
}

@Composable
fun SecondaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shortcut: Shortcut? = null,
) {
    OutlinedButton(onClick, modifier, enabled, shape = RoundedCornerShape(Dimens.Corner)) {
        ButtonLabel(label, shortcut)
    }
}

/** For actions that discard work or rewrite history. It is never the default button of a dialog. */
@Composable
fun DangerButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = keelColors
    OutlinedButton(
        onClick,
        modifier,
        enabled,
        shape = RoundedCornerShape(Dimens.Corner),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.error),
    ) { ButtonLabel(label, null) }
}

@Composable
fun LinkButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    TextButton(onClick, modifier, enabled) { ButtonLabel(label, null) }
}

@Composable
private fun ButtonLabel(
    label: String,
    shortcut: Shortcut?,
) {
    Text(label, maxLines = 1)
    if (shortcut != null) {
        Spacer(Modifier.width(Dimens.SpaceSm))
        // The spoken form replaces the symbols, which screen readers tend to skip. It repeats the label
        // because the platform reads a description instead of the button's text, not after it.
        Text(
            shortcut.label(),
            Modifier.semantics { contentDescription = "$label: ${shortcut.spoken()}" },
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

@Composable
fun LabeledCheckbox(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange, Modifier.semantics { contentDescription = label }, enabled = enabled)
        Text(label, color = if (enabled) keelColors.text else keelColors.textMuted)
    }
}

@Composable
fun KeelChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FilterChip(selected, onClick, label = { Text(label) }, modifier = modifier)
}

/** A small text tag. [tone] colours the border and text; the meaning is always in [text] itself. */
@Composable
fun Badge(
    text: String,
    modifier: Modifier = Modifier,
    tone: Color = keelColors.textMuted,
) {
    Text(
        text,
        modifier
            .border(Dimens.Border, tone, RoundedCornerShape(Dimens.Corner))
            .padding(horizontal = Dimens.SpaceXs),
        color = tone,
        style = MaterialTheme.typography.labelSmall,
        maxLines = 1,
    )
}

@Composable
fun SectionHeader(
    text: String,
    modifier: Modifier = Modifier,
    count: Int? = null,
) {
    Text(
        if (count == null) text else "$text ($count)",
        modifier.fillMaxWidth().padding(horizontal = Dimens.SpaceMd, vertical = Dimens.SpaceXs).semantics { heading() },
        color = keelColors.textMuted,
        style = MaterialTheme.typography.labelMedium,
    )
}

@Composable
fun Muted(
    text: String,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
) {
    Text(
        text,
        modifier,
        color = keelColors.textMuted,
        style = MaterialTheme.typography.bodySmall,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * A selectable list row with a keyboard-visible focus ring.
 *
 * [description] is the full accessible name of the row: screens put everything a sighted user reads
 * across the row's columns into it.
 */
@Composable
fun ListRow(
    selected: Boolean,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onDoubleClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val colors = keelColors
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.RowHeight)
            .background(if (selected) colors.selection else Color.Transparent)
            .border(Dimens.FocusRing, if (focused) colors.accent else Color.Transparent)
            .onFocusChanged { focused = it.isFocused }
            .combinedClickable(role = Role.Button, onDoubleClick = onDoubleClick, onClick = onClick)
            .semantics {
                contentDescription = description
                this.selected = selected
            }.padding(horizontal = Dimens.SpaceMd, vertical = Dimens.SpaceXs),
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** The "nothing here" state every data screen has: what is missing and what to do next. */
@Composable
fun EmptyState(
    title: String,
    modifier: Modifier = Modifier,
    message: String = "",
    actions: @Composable RowScope.() -> Unit = {},
) {
    Column(
        modifier.fillMaxSize().padding(Dimens.SpaceXl),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (message.isNotBlank()) Muted(message)
        Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm), content = actions)
    }
}

@Composable
fun LoadingState(
    label: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxSize().padding(Dimens.SpaceXl).semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spinner()
        Muted(label)
    }
}

@Composable
fun Spinner(modifier: Modifier = Modifier) {
    CircularProgressIndicator(modifier.size(Dimens.ProgressSize), strokeWidth = Dimens.ProgressStroke)
}

/** What is being waited for, in words and announced: a spinner alone says nothing to a screen reader. */
@Composable
fun WaitLine(text: String) {
    Row(
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spinner()
        Text(text)
    }
}

/** The failure state every data screen has: what went wrong, the next safe action, and a retry. */
@Composable
fun ErrorState(
    error: UserError,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Column(
        modifier.fillMaxSize().padding(Dimens.SpaceXl),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "${Severity.Error.label}: ${error.title}",
            Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
            color = keelColors.error,
            style = MaterialTheme.typography.titleMedium,
        )
        Text(error.advice)
        Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
            if (onRetry != null) PrimaryButton("Retry", onRetry)
            actions()
        }
        TechnicalDetail(error.detail)
    }
}

/**
 * Git's own output, hidden until asked for, selectable and copyable. Shows nothing when [detail] is blank.
 *
 * [copyText] is what "Copy details" copies when that should be more than the detail itself.
 */
@Composable
fun TechnicalDetail(
    detail: String?,
    modifier: Modifier = Modifier,
    copyText: String? = null,
) {
    if (detail.isNullOrBlank()) return
    var open by remember(detail) { mutableStateOf(false) }
    val copy = LocalCopyText.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Dimens.SpaceXs)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
            LinkButton(if (open) "Hide details" else "Show details", { open = !open })
            LinkButton("Copy details", { copy(copyText ?: detail) })
        }
        if (open) {
            SelectionContainer {
                Text(
                    detail,
                    Modifier
                        .widthIn(max = Dimens.WideDialogWidth)
                        .clip(RoundedCornerShape(Dimens.Corner))
                        .background(keelColors.sidebar)
                        .padding(Dimens.SpaceSm)
                        .semantics { contentDescription = "Technical details: $detail" },
                    style = LocalCodeStyle.current,
                )
            }
        }
    }
}

/** An inline message strip: a field-level problem, a warning above a button, an in-progress operation. */
@Composable
fun Banner(
    severity: Severity,
    title: String,
    modifier: Modifier = Modifier,
    message: String = "",
    actions: @Composable RowScope.() -> Unit = {},
) {
    val tone = keelColors.of(severity)
    val live = if (severity.sticky) LiveRegionMode.Assertive else LiveRegionMode.Polite
    Row(
        modifier
            .fillMaxWidth()
            .border(Dimens.Border, tone, RoundedCornerShape(Dimens.Corner))
            .padding(horizontal = Dimens.SpaceMd, vertical = Dimens.SpaceXs)
            .semantics { liveRegion = live },
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("${severity.label}: $title", color = tone, style = MaterialTheme.typography.titleSmall)
            if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodySmall)
        }
        actions()
    }
}

/** A list pane beside a detail pane, the layout most screens share. */
@Composable
fun TwoPane(
    modifier: Modifier = Modifier,
    list: @Composable () -> Unit,
    detail: @Composable () -> Unit,
) {
    Row(modifier.fillMaxSize()) {
        Box(Modifier.width(Dimens.ListPaneWidth).fillMaxSize()) { list() }
        Box(Modifier.width(Dimens.Border).fillMaxSize().background(keelColors.border))
        Box(Modifier.weight(1f).fillMaxSize()) { detail() }
    }
}

/** The strip of filters, search and actions above a screen's content. */
@Composable
fun Toolbar(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = Dimens.SpaceMd, vertical = Dimens.SpaceXs),
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}
