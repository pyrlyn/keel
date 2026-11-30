package keel.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.Dialog
import keel.core.Keys

/**
 * A text field with a label that stays visible and an error line that is text, not only a red border.
 *
 * [onSubmit], when given, runs on a bare Enter in a single-line field.
 */
@Composable
fun KeelTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    error: String? = null,
    hint: String? = null,
    singleLine: Boolean = true,
    enabled: Boolean = true,
    minLines: Int = 1,
    code: Boolean = false,
    focusRequester: FocusRequester? = null,
    onSubmit: (() -> Unit)? = null,
) {
    val keys = LocalKeys.current
    DisposableEffect(keys) { onDispose { keys.typing = false } }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier =
            modifier
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .onFocusChanged { keys.typing = it.isFocused }
                .onPreviewKeyEvent { event ->
                    val enter = event.toShortcut()?.let { it.key == Keys.ENTER && !it.primary && !it.shift } ?: false
                    if (enter && singleLine && onSubmit != null) {
                        onSubmit()
                        true
                    } else {
                        false
                    }
                },
        enabled = enabled,
        label = { Text(label) },
        placeholder = hint?.let { { Text(it) } },
        supportingText = error?.let { { Text("Error: $it") } },
        isError = error != null,
        singleLine = singleLine,
        minLines = minLines,
        textStyle = if (code) LocalCodeStyle.current else MaterialTheme.typography.bodyMedium,
        shape = RoundedCornerShape(Dimens.Corner),
    )
}

@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String = "Search",
    focusRequester: FocusRequester? = null,
    onSubmit: (() -> Unit)? = null,
) {
    KeelTextField(
        value,
        onValueChange,
        label,
        modifier,
        focusRequester = focusRequester,
        onSubmit = onSubmit,
    )
}

/**
 * A modal dialog with a title, a scrolling body and a row of buttons.
 *
 * While it is open the screen's own shortcuts are off (see [KeyDispatcher.modals]). Escape and a click
 * outside call [onDismiss], which must always mean "cancel".
 */
@Composable
fun KeelDialog(
    title: String,
    onDismiss: () -> Unit,
    wide: Boolean = false,
    buttons: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val keys = LocalKeys.current
    DisposableEffect(keys) {
        keys.modals++
        onDispose { keys.modals-- }
    }
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            Modifier.width(if (wide) Dimens.WideDialogWidth else Dimens.DialogWidth).semantics { paneTitle = title },
            shape = RoundedCornerShape(Dimens.Corner),
            border = androidx.compose.foundation.BorderStroke(Dimens.Border, keelColors.border),
            tonalElevation = Dimens.SpaceXs,
        ) {
            Column(Modifier.padding(Dimens.SpaceLg), verticalArrangement = Arrangement.spacedBy(Dimens.SpaceMd)) {
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
                    content = content,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                    content = buttons,
                )
            }
        }
    }
}

/**
 * Asks before doing something.
 *
 * A [destructive] confirmation starts with focus on Cancel, so neither Enter nor Space can discard work
 * by reflex; a harmless one starts on the confirm button.
 */
@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    destructive: Boolean = true,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val initial = remember { FocusRequester() }
    LaunchedEffect(Unit) { initial.requestFocus() }
    KeelDialog(
        title,
        onDismiss,
        buttons = {
            val cancel = if (destructive) Modifier.focusRequester(initial) else Modifier
            SecondaryButton("Cancel", onDismiss, cancel)
            if (destructive) {
                DangerButton(confirmLabel, onConfirm)
            } else {
                PrimaryButton(confirmLabel, onConfirm, Modifier.focusRequester(initial))
            }
        },
    ) {
        Text(message)
        content()
    }
}

/**
 * Asks for one line of text: a branch name, a tag name, a URL.
 *
 * [validate] returns the problem with the current text, or null when it is acceptable; the confirm
 * button stays disabled until then, and the problem is shown under the field.
 */
@Composable
fun PromptDialog(
    title: String,
    label: String,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    initial: String = "",
    validate: (String) -> String? = { null },
    content: @Composable ColumnScope.() -> Unit = {},
) {
    var text by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    val problem = validate(text)
    val ready = text.isNotBlank() && problem == null
    LaunchedEffect(Unit) { focus.requestFocus() }
    KeelDialog(
        title,
        onDismiss,
        buttons = {
            SecondaryButton("Cancel", onDismiss)
            PrimaryButton(confirmLabel, { onConfirm(text.trim()) }, enabled = ready)
        },
    ) {
        KeelTextField(
            text,
            { text = it },
            label,
            Modifier.fillMaxWidth(),
            error = problem.takeIf { text.isNotBlank() },
            focusRequester = focus,
            onSubmit = { if (ready) onConfirm(text.trim()) },
        )
        content()
    }
}
