package keel.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import keel.core.Availability
import keel.core.CommitDialog
import keel.core.CommitForm
import keel.core.CommitModel
import keel.core.CommitWarning
import keel.core.KeyAction
import keel.core.KeyContext
import keel.core.Severity
import keel.core.UserError
import keel.git.ChangeArea
import keel.git.FileChange

/** How many lines of the description the editor shows docked, and after "Expand". */
private const val BODY_LINES = 2
private const val BODY_LINES_EXPANDED = 12

/** Up to this many staged files are named; beyond it only the count is shown. */
private const val STAGED_NAMES_LIMIT = 3

/** What the composer derives from the repository state, recomputed whenever any of it changes. */
private data class ComposerState(
    val commit: Availability,
    val amend: Availability,
    val warnings: List<CommitWarning>,
    val staged: List<FileChange>,
)

@Composable
private fun composerState(model: CommitModel): ComposerState {
    val form by model.form.collectAsState()
    val status by model.workspace.status.collectAsState()
    val operation by model.workspace.operation.collectAsState()
    val head by model.head.collectAsState()
    val identity by model.identity.collectAsState()
    val committing by model.committing.collectAsState()
    // The model reads all of these itself; naming them as keys is what makes the composer follow them.
    return remember(form, status, operation, head, identity, committing) {
        ComposerState(
            commit = model.availability(),
            amend = model.amendAvailability(),
            warnings = model.warnings(),
            staged = status.valueOrNull?.inArea(ChangeArea.Staged).orEmpty(),
        )
    }
}

/**
 * The commit composer docked under the Changes list: message, staged summary, trailers, the rarely
 * needed options, warnings, and Commit.
 */
@Composable
fun CommitComposer(
    model: CommitModel,
    modifier: Modifier = Modifier,
) {
    val form by model.form.collectAsState()
    val committing by model.committing.collectAsState()
    val state = composerState(model)
    val subjectFocus = remember { FocusRequester() }
    KeyHandler(KeyContext.Composer) { action ->
        when (action) {
            KeyAction.Commit -> {
                // The refusal is explained next to the button; the cursor goes where the fix is typed.
                if (form.subject.isBlank()) subjectFocus.requestFocus()
                model.commit()
                true
            }

            KeyAction.Amend -> {
                model.amend()
                true
            }

            KeyAction.CollapseComposer -> {
                model.collapse()
            }

            else -> {
                false
            }
        }
    }
    val spaced = Arrangement.spacedBy(Dimens.SpaceSm)
    Column(modifier.fillMaxWidth().padding(Dimens.SpaceMd), verticalArrangement = spaced) {
        // Only the form scrolls. Commit stays in view however little height the composer gets.
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = spaced) {
            ComposerHeader(model, form, state.staged)
            MessageFields(model, form, !committing, subjectFocus)
            CoAuthors(model, form, !committing)
            MoreOptions(model, form, !committing)
            ComposerNotes(model, state.warnings)
        }
        CommitActions(model, form, state)
    }
}

/** The composer's confirmations; shown by [ChangesDialogs]. */
@Composable
fun CommitDialogs(model: CommitModel) {
    val dialog by model.dialog.collectAsState()
    when (val asked = dialog) {
        is CommitDialog.AmendPublished -> {
            ConfirmDialog(
                title = "Amend a published commit?",
                message =
                    "\"${asked.head.subject}\" is already on a remote. Amending replaces it with a new commit: " +
                        "you will have to force-push, and anyone who already pulled it will have to recover.",
                confirmLabel = "Amend anyway",
                onConfirm = { model.confirm() },
                onDismiss = { model.dismissDialog() },
            )
        }

        null -> {}
    }
}

@Composable
private fun ComposerHeader(
    model: CommitModel,
    form: CommitForm,
    staged: List<FileChange>,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
        Text("New commit", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
        Muted(stagedSummary(staged), Modifier.weight(1f), maxLines = 1)
        LinkButton(if (form.expanded) "Collapse" else "Expand", { model.setExpanded(!form.expanded) })
    }
}

private fun stagedSummary(staged: List<FileChange>): String =
    when {
        staged.isEmpty() -> "No files staged"
        staged.size == 1 -> "1 file staged: ${staged.single().path}"
        staged.size <= STAGED_NAMES_LIMIT -> "${staged.size} files staged: ${staged.joinToString { it.path }}"
        else -> "${staged.size} files staged"
    }

@Composable
private fun MessageFields(
    model: CommitModel,
    form: CommitForm,
    enabled: Boolean,
    subjectFocus: FocusRequester,
) {
    KeelTextField(
        form.subject,
        { model.setSubject(it) },
        "Subject",
        Modifier.fillMaxWidth(),
        enabled = enabled,
        focusRequester = subjectFocus,
    )
    Muted(form.subjectGuidance())
    KeelTextField(
        form.body,
        { model.setBody(it) },
        "Description (optional)",
        Modifier.fillMaxWidth(),
        singleLine = false,
        enabled = enabled,
        minLines = if (form.expanded) BODY_LINES_EXPANDED else BODY_LINES,
    )
}

@Composable
private fun CoAuthors(
    model: CommitModel,
    form: CommitForm,
    enabled: Boolean,
) {
    var adding by remember { mutableStateOf(false) }
    form.coAuthors.forEach { coAuthor ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                coAuthor.trailer,
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            LinkButton("Remove ${coAuthor.name}", { model.removeCoAuthor(coAuthor) }, enabled = enabled)
        }
    }
    if (adding) {
        CoAuthorEntry(model, enabled) { adding = false }
    } else {
        LinkButton("Add co-author", { adding = true }, enabled = enabled)
    }
}

@Composable
private fun CoAuthorEntry(
    model: CommitModel,
    enabled: Boolean,
    onDone: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }

    fun add() {
        problem = model.coAuthorProblem(name, email)
        if (model.addCoAuthor(name, email)) onDone()
    }
    KeelTextField(name, { name = it }, "Co-author name", Modifier.fillMaxWidth(), enabled = enabled, onSubmit = ::add)
    KeelTextField(
        email,
        { email = it },
        "Co-author email",
        Modifier.fillMaxWidth(),
        error = problem,
        enabled = enabled,
        onSubmit = ::add,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
        SecondaryButton("Add", ::add, enabled = enabled)
        LinkButton("Cancel", onDone)
    }
}

/** Signing, date, empty commits and hook skipping: hidden until asked for, because they are rarely needed. */
@Composable
private fun MoreOptions(
    model: CommitModel,
    form: CommitForm,
    enabled: Boolean,
) {
    LinkButton(if (form.advanced) "Hide options" else "More options", { model.setAdvanced(!form.advanced) })
    if (!form.advanced) return
    val signByDefault by model.signByDefault.collectAsState()
    LabeledCheckbox(
        "Sign this commit (GPG or SSH)",
        form.sign ?: signByDefault,
        { model.setSign(it) },
        enabled = enabled,
    )
    KeelTextField(
        form.date,
        { model.setDate(it) },
        "Author date (blank means now)",
        Modifier.fillMaxWidth(),
        enabled = enabled,
    )
    LabeledCheckbox("Allow an empty commit", form.allowEmpty, { model.setAllowEmpty(it) }, enabled = enabled)
    LabeledCheckbox(
        "Skip hooks (dangerous: no pre-commit or commit-msg checks)",
        form.skipHooks,
        { model.setSkipHooks(it) },
        enabled = enabled,
    )
}

/** The warning region and the last failure, directly above Commit so they are read together with it. */
@Composable
private fun ComposerNotes(
    model: CommitModel,
    warnings: List<CommitWarning>,
) {
    val error by model.error.collectAsState()
    warnings.forEach { warning ->
        Banner(Severity.Warning, warning.text) {
            warning.fix?.let { fix -> SecondaryButton(fix.label, { model.apply(fix) }) }
        }
    }
    // A refusal that only repeats a warning already on screen adds nothing.
    error?.takeIf { failure -> warnings.none { it.text == failure.title } }?.let { CommitFailure(model, it) }
}

@Composable
private fun CommitFailure(
    model: CommitModel,
    error: UserError,
) {
    Banner(Severity.Error, error.title, message = error.advice) {
        // Only Git's own failures can succeed on a second try; a refusal needs the form changed first.
        if (error.advice.isNotBlank()) SecondaryButton("Retry", { model.commit() })
    }
    TechnicalDetail(error.detail)
}

@Composable
private fun CommitActions(
    model: CommitModel,
    form: CommitForm,
    state: ComposerState,
) {
    val committing by model.committing.collectAsState()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
        LabeledCheckbox(
            "Amend last commit",
            form.amend,
            { model.setAmend(it) },
            Modifier.weight(1f),
            enabled = state.amend.enabled && !committing,
        )
        if (committing) Spinner()
        PrimaryButton(
            if (form.amend) "Amend commit" else "Commit",
            { model.commit() },
            enabled = state.commit.enabled,
            shortcut = KeyAction.Commit.shortcut,
        )
    }
    if (committing) Muted("Committing…")
    state.amend.reason?.let { Muted(it) }
    state.commit.reason
        ?.takeIf { reason -> !committing && state.warnings.none { it.text == reason } }
        ?.let { Muted(it) }
}
