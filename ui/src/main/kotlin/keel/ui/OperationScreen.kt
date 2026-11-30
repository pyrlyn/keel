package keel.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import keel.core.ConflictDetail
import keel.core.Destination
import keel.core.KeyAction
import keel.core.KeyContext
import keel.core.Loadable
import keel.core.OperationDialog
import keel.core.OperationForm
import keel.core.OperationMode
import keel.core.OperationModel
import keel.core.OperationPreview
import keel.core.OperationSetup
import keel.core.Severity
import keel.git.Commit
import keel.git.ConflictFile
import keel.git.ConflictSide
import keel.git.OperationKind
import keel.git.OperationState
import keel.git.ResultSegment

private const val REF_HINT = "A branch, a tag or a commit hash"
private const val MERGE_SETUP =
    "Merge brings the commits of another branch into the current branch. Nothing is rewritten."
private const val REBASE_SETUP =
    "Rebase replays the commits of the current branch on top of another branch. It rewrites those " +
        "commits, so avoid it for commits you have already shared."
private const val NO_FAST_FORWARD = "Always create a merge commit, even when a fast-forward is possible"
private const val FAST_FORWARD =
    "Fast-forward: the current branch simply moves forward to the other one. No merge commit is needed."
private const val FORCED_MERGE_COMMIT = "A fast-forward is possible, but a merge commit is created as asked."
private const val MERGE_COMMIT = "The two histories have diverged, so a merge commit joins them."
private const val CLEAN = "No conflicts are expected."
private const val NOT_TEXT =
    "Keel cannot show or combine this file line by line. Take one side for the whole file, or use a merge tool."
private const val DELETED = "The file is deleted in the working tree. Take a side to bring it back."
private const val MISSING_SIDE = "The file does not exist on this side."
private const val STAGED_RESULT = "Resolved: this result is staged. Mark the file unresolved to change it."
private const val ALL_RESOLVED = "All conflicts are resolved."
private const val MARKERS =
    "Git's conflict markers (<<<<<<<, =======, >>>>>>>) are still in the file. If you mark it resolved, " +
        "they become part of the file that is committed."
private const val ABORT_STASH =
    "The conflicted files go back to how they were before the stash was applied, and the resolutions " +
        "you have made are lost. The stash itself is kept."
private const val PREVIEW_COMMITS = 50
private const val MESSAGE_LINES = 3
private const val RESULT_LINES = 6
private val PaneHeight = 220.dp

private fun onResolverKey(
    model: OperationModel,
    action: KeyAction,
    abortFocus: FocusRequester,
): Boolean {
    val resolver = model.resolver
    return when (action) {
        KeyAction.ContinueOperation -> true.also { model.continueOperation() }

        KeyAction.TakeOurs -> resolver.takeForSelected(ConflictSide.Ours) != null

        KeyAction.TakeTheirs -> resolver.takeForSelected(ConflictSide.Theirs) != null

        // Escape only moves the focus: aborting still takes a press of the button and a confirmation.
        KeyAction.FocusAbort -> true.also { abortFocus.requestFocus() }

        KeyAction.NextConflictFile -> resolver.moveFile(1) != null

        KeyAction.PreviousConflictFile -> resolver.moveFile(-1) != null

        KeyAction.NextConflict -> resolver.moveConflict(1)

        KeyAction.PreviousConflict -> resolver.moveConflict(-1)

        else -> false
    }
}

/** Merge and rebase: the setup form while nothing is in progress, the conflict resolver while something is. */
@Composable
fun OperationScreen(
    model: OperationModel,
    modifier: Modifier = Modifier,
) {
    ReloadOnChange(model.workspace) { model.load() }
    val mode by model.mode.collectAsState()
    val abortFocus = remember { FocusRequester() }
    val resolving = mode is OperationMode.Resolving
    KeyHandler(KeyContext.Resolver) { action -> resolving && onResolverKey(model, action, abortFocus) }
    when (val shown = mode) {
        OperationMode.Loading -> LoadingState("Checking for an operation in progress…", modifier)
        OperationMode.Setup -> SetupView(model, modifier)
        is OperationMode.Resolving -> ResolverView(model, shown.state, abortFocus, modifier)
        is OperationMode.Failed -> ErrorState(shown.error, modifier, onRetry = { model.load() })
    }
}

/** The text of a field while it is typed, and what of it the model has not echoed back yet. */
private class TypedText(
    initial: String,
) {
    var text by mutableStateOf(initial)
        private set
    private val unconfirmed = ArrayDeque<String>()

    fun type(next: String) {
        text = next
        unconfirmed.addLast(next)
    }

    /**
     * The model's flow trails the keyboard, so an echo of something typed here must not overwrite what
     * has been typed since. Anything else is the model's own change (a side taken, a branch picked) and wins.
     */
    fun adopt(value: String) {
        val echo = unconfirmed.indexOf(value)
        if (echo >= 0) {
            repeat(echo + 1) { unconfirmed.removeFirst() }
        } else {
            unconfirmed.clear()
            text = value
        }
    }
}

/** A text field over text the model owns: typing shows at once, and the model's own changes replace it. */
@Composable
private fun ModelField(
    value: String,
    onEdit: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    lines: Int = 1,
    onSubmit: (() -> Unit)? = null,
) {
    val typed = remember { TypedText(value) }
    LaunchedEffect(value) { typed.adopt(value) }
    KeelTextField(
        typed.text,
        {
            typed.type(it)
            onEdit(it)
        },
        label,
        modifier,
        hint = hint,
        singleLine = lines == 1,
        minLines = lines,
        code = true,
        onSubmit = onSubmit,
    )
}

@Composable
private fun SetupView(
    model: OperationModel,
    modifier: Modifier,
) {
    val form by model.form.state.collectAsState()
    val start = model.form.startAvailability()
    val rebase = form.kind == OperationKind.Rebase
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Dimens.SpaceLg),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
    ) {
        Text("Merge or rebase", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
            OperationSetup.STARTABLE.forEach { kind ->
                KeelChip(kind.label, form.kind == kind, { model.form.setKind(kind) })
            }
        }
        Muted(if (rebase) REBASE_SETUP else MERGE_SETUP)
        ModelField(
            form.ref,
            model.form::setRef,
            if (rebase) "New base" else "Branch to merge in",
            Modifier.fillMaxWidth(),
            hint = REF_HINT,
            onSubmit = { model.start() },
        )
        Candidates(model, form)
        if (!rebase) LabeledCheckbox(NO_FAST_FORWARD, form.noFastForward, { model.form.setNoFastForward(it) })
        PreviewSection(form)
        Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
            PrimaryButton("Start ${form.kind.verb}", { model.start() }, enabled = start.enabled)
            SecondaryButton("Cancel", { model.workspace.navigate(Destination.Branches) })
        }
        if (!start.enabled) Muted(start.reason.orEmpty())
    }
}

@Composable
private fun Candidates(
    model: OperationModel,
    form: OperationForm,
) {
    val names = form.candidates
    if (names.isEmpty()) return
    SectionHeader("Branches", count = names.size)
    Column(Modifier.semantics { collectionInfo = CollectionInfo(names.size, 1) }) {
        names.forEachIndexed { index, name ->
            ListRow(
                selected = name == form.ref.trim(),
                description = "Branch $name, ${index + 1} of ${names.size}",
                onClick = { model.form.setRef(name) },
            ) { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun PreviewSection(form: OperationForm) {
    SectionHeader("Preview")
    when (val preview = form.preview) {
        null -> {
            Muted("Choose a branch to see what the ${form.kind.verb} would do.")
        }

        Loadable.Loading -> {
            WaitLine("Working out the preview…")
        }

        is Loadable.Failed -> {
            Banner(Severity.Error, preview.error.title, message = preview.error.advice)
        }

        is Loadable.Ready -> {
            PreviewBody(form, preview.value)
        }
    }
}

@Composable
private fun PreviewBody(
    form: OperationForm,
    preview: OperationPreview,
) {
    if (preview.upToDate) {
        Banner(Severity.Info, OperationSetup.upToDateText(form))
        return
    }
    val commits = counted(preview.commits.size, "commit")
    when (preview) {
        is OperationPreview.Merge -> {
            val merge = preview.preview
            Text("$commits will be merged into the current branch.")
            Text(
                when {
                    !merge.fastForward -> MERGE_COMMIT
                    form.noFastForward -> FORCED_MERGE_COMMIT
                    else -> FAST_FORWARD
                },
            )
            if (merge.conflicts.isEmpty()) {
                Muted(CLEAN)
            } else {
                val files = counted(merge.conflicts.size, "file")
                Banner(
                    Severity.Warning,
                    "Conflicts are expected in $files",
                    message = merge.conflicts.joinToString(", "),
                )
            }
        }

        is OperationPreview.Rebase -> {
            Text("$commits of the current branch will be replayed on top of ${form.ref.trim()}.")
        }
    }
    CommitLines(preview.commits)
}

@Composable
private fun CommitLines(commits: List<Commit>) {
    SelectionContainer {
        Column {
            commits.take(PREVIEW_COMMITS).forEach { commit ->
                Text("${commit.shortHash} ${commit.subject}", style = LocalCodeStyle.current, maxLines = 1)
            }
        }
    }
    val hidden = commits.size - PREVIEW_COMMITS
    if (hidden > 0) Muted("and ${counted(hidden, "more commit")}")
}

@Composable
private fun ResolverView(
    model: OperationModel,
    state: OperationState?,
    abortFocus: FocusRequester,
    modifier: Modifier,
) {
    val refreshError by model.refreshError.collectAsState()
    Column(modifier.fillMaxSize()) {
        refreshError?.let { error ->
            Banner(Severity.Error, error.title, Modifier.padding(Dimens.SpaceSm), message = error.advice) {
                LinkButton("Retry", { model.load() })
            }
        }
        ResolverHeader(model, state, abortFocus)
        TwoPane(Modifier.weight(1f), list = { ConflictFiles(model) }, detail = { FilePane(model) })
        if (state?.kind == OperationKind.Merge) {
            val message by model.message.collectAsState()
            ModelField(
                message,
                model::setMessage,
                "Merge commit message",
                Modifier.fillMaxWidth().padding(Dimens.SpaceSm),
                lines = MESSAGE_LINES,
            )
        }
    }
}

private fun remaining(files: List<ConflictFile>): String {
    val open = files.count { !it.resolved }
    return if (open == 0) ALL_RESOLVED else "$open of ${counted(files.size, "file")} still to resolve."
}

@Composable
private fun ResolverHeader(
    model: OperationModel,
    state: OperationState?,
    abortFocus: FocusRequester,
) {
    val files by model.resolver.files.collectAsState()
    val status by model.workspace.status.collectAsState()
    val busy by model.workspace.busy.collectAsState()
    // The model answers from the workspace's state; keying on it keeps the answer fresh.
    val proceed = remember(files, status, state) { model.continueAvailability() }
    val title = state?.let { "${it.kind.label} in progress" } ?: OperationModel.STASH_LABEL
    Column(
        Modifier.fillMaxWidth().padding(Dimens.SpaceMd),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceXs),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                listOfNotNull(state?.subject, state?.progress).joinToString(", ").ifEmpty { null }?.let { Muted(it) }
            }
            PrimaryButton(
                "Continue",
                { model.continueOperation() },
                enabled = proceed.enabled,
                shortcut = KeyAction.ContinueOperation.shortcut,
            )
            if (state?.kind?.canSkip == true) SecondaryButton("Skip this commit", { model.skip() })
            DangerButton("Abort…", { model.askAbort() }, Modifier.focusRequester(abortFocus))
        }
        busy?.let { running -> WaitLine("$running is running…") }
        // Announced on change, so the count of what is left never has to be looked for.
        Text(remaining(files), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (!proceed.enabled) Muted("Continue: ${proceed.reason.orEmpty()}")
        Muted(
            "Ours is ${model.meaning(ConflictSide.Ours)}. Theirs is ${model.meaning(ConflictSide.Theirs)}. " +
                "Base is ${model.meaning(ConflictSide.Base)}.",
        )
    }
}

@Composable
private fun ConflictFiles(model: OperationModel) {
    val files by model.resolver.files.collectAsState()
    val selected by model.resolver.selectedPath.collectAsState()
    Column(Modifier.fillMaxSize()) {
        SectionHeader("Conflicted files", count = files.size)
        LazyColumn(Modifier.fillMaxSize().semantics { collectionInfo = CollectionInfo(files.size, 1) }) {
            itemsIndexed(files, key = { _, file -> file.path }) { index, file ->
                val status = if (file.resolved) "Resolved" else "Unresolved"
                ListRow(
                    selected = file.path == selected,
                    description = "File ${file.path}, ${status.lowercase()}, ${index + 1} of ${files.size}",
                    onClick = { model.resolver.select(file.path) },
                ) {
                    Text(file.path, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.StartEllipsis)
                    Badge(status, tone = if (file.resolved) keelColors.success else keelColors.warning)
                }
            }
        }
    }
}

@Composable
private fun FilePane(model: OperationModel) {
    val detail by model.resolver.detail.collectAsState()
    when (val shown = detail) {
        null -> EmptyState("No file selected", message = "Select a conflicted file to resolve it.")
        Loadable.Loading -> LoadingState("Reading the file…")
        is Loadable.Failed -> ErrorState(shown.error, onRetry = { model.load() })
        is Loadable.Ready -> FileResolution(model, shown.value)
    }
}

@Composable
private fun FileResolution(
    model: OperationModel,
    detail: ConflictDetail,
) {
    val file = detail.file
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Dimens.SpaceLg),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
    ) {
        Text(file.path, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        FileActions(model, file)
        when {
            file.resolved -> {
                Muted(STAGED_RESULT)
                detail.result?.let { CodeBlock(it) }
            }

            detail.binary -> {
                Banner(Severity.Info, "This file is not text", message = NOT_TEXT)
            }

            else -> {
                if (!detail.exists) Banner(Severity.Info, DELETED)
                ComparisonPanes(model, detail)
                ConflictChooser(model, detail)
                if (detail.exists) ResultEditor(model, detail)
            }
        }
    }
}

@Composable
private fun FileActions(
    model: OperationModel,
    file: ConflictFile,
) {
    val resolver = model.resolver
    val tool by resolver.mergeTool.collectAsState()
    val spaced = Arrangement.spacedBy(Dimens.SpaceSm)
    if (file.resolved) {
        SecondaryButton("Mark unresolved", { resolver.markUnresolved(file.path) })
        return
    }
    Row(horizontalArrangement = spaced) {
        // Base, ours, theirs: the order of the panes below.
        ConflictSide.entries.filter { it in file.sides }.forEach { side ->
            SecondaryButton("File: take ${side.label.lowercase()}", { resolver.takeSide(side) })
        }
    }
    Row(horizontalArrangement = spaced) {
        PrimaryButton("Mark resolved", { resolver.markResolved(file.path) })
        tool?.let { name -> SecondaryButton("Open in $name", { resolver.runMergeTool() }) }
    }
}

@Composable
private fun ComparisonPanes(
    model: OperationModel,
    detail: ConflictDetail,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
        ConflictSide.entries.forEach { side ->
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.SpaceXs)) {
                Text(
                    "${side.label}: ${model.meaning(side)}",
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.labelMedium,
                )
                val text = detail.sides[side]
                if (text == null) Muted(MISSING_SIDE) else CodeBlock(text)
            }
        }
    }
}

/** Selectable code in a box that scrolls on its own once it is taller than a pane. */
@Composable
private fun CodeBlock(text: String) {
    SelectionContainer {
        Text(
            text,
            Modifier
                .fillMaxWidth()
                .heightIn(max = PaneHeight)
                .background(keelColors.sidebar, RoundedCornerShape(Dimens.Corner))
                .verticalScroll(rememberScrollState())
                .padding(Dimens.SpaceSm),
            style = LocalCodeStyle.current,
        )
    }
}

@Composable
private fun ConflictChooser(
    model: OperationModel,
    detail: ConflictDetail,
) {
    val selected by model.resolver.selectedConflict.collectAsState()
    val conflicts = detail.conflicts
    SectionHeader("Conflicts in the result", count = conflicts.size)
    if (conflicts.isEmpty() && detail.exists) Muted("No conflict markers are left in the result.")
    conflicts.forEachIndexed { index, conflict ->
        ConflictBlock(model, conflict, index, conflicts.size, index == selected)
    }
}

@Composable
private fun ConflictBlock(
    model: OperationModel,
    conflict: ResultSegment.Conflict,
    index: Int,
    count: Int,
    selected: Boolean,
) {
    val resolver = model.resolver
    val colors = keelColors
    val spaced = Arrangement.spacedBy(Dimens.SpaceSm)

    fun take(vararg sides: ConflictSide) = resolver.chooseConflict(index, sides.toList())
    Column(
        Modifier
            .fillMaxWidth()
            .border(
                if (selected) Dimens.FocusRing else Dimens.Border,
                if (selected) colors.accent else colors.border,
                RoundedCornerShape(Dimens.Corner),
            ).clickable { resolver.selectConflict(index) }
            .semantics { this.selected = selected }
            .padding(Dimens.SpaceSm),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceXs),
    ) {
        // The selection is said in words: the keys O and T act on this conflict, whatever the border colour.
        val position = "Conflict ${index + 1} of $count"
        Text(if (selected) "$position, selected" else position, style = MaterialTheme.typography.titleSmall)
        ConflictSide.entries.filter { it != ConflictSide.Base || conflict.base != null }.forEach { side ->
            Muted("${side.label} (${model.meaning(side)})")
            CodeBlock(conflict.lines(side).joinToString("\n"))
        }
        Row(horizontalArrangement = spaced) {
            SecondaryButton(
                "Take ours",
                { take(ConflictSide.Ours) },
                shortcut = KeyAction.TakeOurs.shortcut.takeIf { selected },
            )
            SecondaryButton(
                "Take theirs",
                { take(ConflictSide.Theirs) },
                shortcut = KeyAction.TakeTheirs.shortcut.takeIf { selected },
            )
            if (conflict.base != null) SecondaryButton("Take base", { take(ConflictSide.Base) })
        }
        Row(horizontalArrangement = spaced) {
            LinkButton("Keep both, ours first", { take(ConflictSide.Ours, ConflictSide.Theirs) })
            LinkButton("Keep both, theirs first", { take(ConflictSide.Theirs, ConflictSide.Ours) })
        }
    }
}

@Composable
private fun ResultEditor(
    model: OperationModel,
    detail: ConflictDetail,
) {
    SectionHeader("Result")
    ModelField(
        detail.result.orEmpty(),
        model.resolver::editResult,
        "Result of ${detail.file.path}",
        Modifier.fillMaxWidth(),
        lines = RESULT_LINES,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm), verticalAlignment = Alignment.CenterVertically) {
        SecondaryButton("Save result", { model.resolver.saveResult() }, enabled = detail.edited)
        if (detail.edited) Muted("Edited, not saved to the file yet.")
    }
}

/** Every dialog the merge and rebase flows can open. Mounted once per window. */
@Composable
fun OperationDialogs(model: OperationModel) {
    val dialog by model.dialog.collectAsState()
    when (val shown = dialog) {
        null -> {}

        is OperationDialog.Abort -> {
            val kind = shown.kind
            ConfirmDialog(
                title = if (kind == null) "Discard the resolutions?" else "Abort the ${kind.verb}?",
                message =
                    if (kind == null) {
                        ABORT_STASH
                    } else {
                        "The repository goes back to how it was before the ${kind.verb} started. The resolutions " +
                            "you have made, and a commit message you have written here, are lost."
                    },
                confirmLabel = if (kind == null) "Discard resolutions" else "Abort ${kind.verb}",
                onConfirm = { model.abort() },
                onDismiss = model::dismiss,
            )
        }

        is OperationDialog.MarkersRemain -> {
            ConfirmDialog(
                title = "Mark ${shown.path} resolved with conflict markers in it?",
                message = "${counted(shown.count, "conflict")} in the file is not resolved yet. $MARKERS",
                confirmLabel = "Mark resolved anyway",
                onConfirm = { model.resolver.confirmMarkResolved() },
                onDismiss = model::dismiss,
            )
        }
    }
}
