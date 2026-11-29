package keel.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.style.TextOverflow
import keel.core.Availability
import keel.core.KeyAction
import keel.core.KeyContext
import keel.core.Loadable
import keel.core.Severity
import keel.core.StashDialog
import keel.core.StashModel
import keel.core.TimeText
import keel.core.label
import keel.git.Stash
import keel.git.StashRequest

/** How many rows of the stash's file list are visible before it scrolls, leaving the diff its room. */
private const val STASH_FILES_VISIBLE = 5
private val StashFilesMaxHeight = Dimens.RowHeight * STASH_FILES_VISIBLE

/** What the screen derives from the repository state, recomputed whenever any of it changes. */
private data class StashNotes(
    val create: Availability,
    val conflict: String?,
)

@Composable
private fun stashNotes(model: StashModel): StashNotes {
    val status by model.workspace.status.collectAsState()
    val operation by model.workspace.operation.collectAsState()
    // The model reads these itself; naming them as keys is what makes the screen follow them.
    return remember(status, operation) { StashNotes(model.createAvailability(), model.conflictNote()) }
}

/** The Stash view: the list, a preview of the selected stash, and create, apply, pop, drop and branch. */
@Composable
fun StashScreen(
    model: StashModel,
    modifier: Modifier = Modifier,
) {
    val stashes by model.stashes.collectAsState()
    val notes = stashNotes(model)
    KeyHandler(KeyContext.Stash) { action -> stashKey(model, action) }
    // Create has its shortcut everywhere; handling it here keeps it working whatever hosts the screen.
    KeyHandler(KeyContext.Global) { action -> action == KeyAction.CreateStash && createFromKey(model) }
    ReloadOnChange(model.workspace) { model.load() }
    Column(modifier.fillMaxSize()) {
        Toolbar {
            PrimaryButton(
                "Create stash",
                { model.askCreate() },
                enabled = notes.create.enabled,
                shortcut = KeyAction.CreateStash.shortcut,
            )
            // A disabled button alone would not say why.
            notes.create.reason?.let { Muted(it, Modifier.weight(1f)) }
        }
        notes.conflict?.let { note ->
            Banner(Severity.Warning, note, Modifier.padding(horizontal = Dimens.SpaceMd)) {
                SecondaryButton("Open resolver", { model.openResolver() })
            }
        }
        when (val current = stashes) {
            is Loadable.Loading -> LoadingState("Reading stashes…")
            is Loadable.Failed -> ErrorState(current.error, onRetry = { model.load() })
            is Loadable.Ready -> StashContent(model, current.value)
        }
    }
}

/** Every dialog of the Stash view. Mounted once per window, outside the screen. */
@Composable
fun StashDialogs(model: StashModel) {
    val dialog by model.dialog.collectAsState()
    when (val asked = dialog) {
        StashDialog.Create -> {
            CreateStashDialog(model)
        }

        is StashDialog.ConfirmIgnored -> {
            ConfirmDialog(
                title = "Stash ignored files too?",
                message =
                    "Ignored files, such as build output and caches, will be removed from the working tree and " +
                        "kept in the stash until you apply it.",
                confirmLabel = "Stash everything",
                onConfirm = { model.confirm() },
                onDismiss = { model.dismissDialog() },
            )
        }

        is StashDialog.Pop -> {
            ConfirmDialog(
                title = "Pop ${asked.stash.ref}?",
                message =
                    "${asked.stash.label} will be applied to the working tree and then removed from the stash " +
                        "list. If applying stops on a conflict, Git keeps the stash.",
                confirmLabel = "Pop stash",
                onConfirm = { model.confirm() },
                onDismiss = { model.dismissDialog() },
            )
        }

        is StashDialog.Drop -> {
            ConfirmDialog(
                title = "Drop ${asked.stash.ref}?",
                message = "${asked.stash.label} will be deleted together with the changes it holds.",
                confirmLabel = "Drop stash",
                onConfirm = { model.confirm() },
                onDismiss = { model.dismissDialog() },
            )
        }

        is StashDialog.Branch -> {
            BranchFromStashDialog(model, asked.stash)
        }

        null -> {}
    }
}

private fun stashKey(
    model: StashModel,
    action: KeyAction,
): Boolean {
    val selected = model.selected.value
    return when (action) {
        KeyAction.NextStash -> {
            model.next()
        }

        KeyAction.PreviousStash -> {
            model.previous()
        }

        // Return applies and never pops: the stash stays in the list.
        KeyAction.ApplyStash -> {
            selected?.let { model.apply(it) } != null
        }

        KeyAction.DropStash -> {
            selected?.let { model.askDrop(it) }
            selected != null
        }

        else -> {
            false
        }
    }
}

private fun createFromKey(model: StashModel): Boolean {
    model.askCreate()
    return model.dialog.value == StashDialog.Create
}

@Composable
private fun StashContent(
    model: StashModel,
    stashes: List<Stash>,
) {
    val selected by model.selected.collectAsState()
    if (stashes.isEmpty()) {
        EmptyState(
            "No stashes",
            message =
                "A stash sets your uncommitted changes aside, leaving a clean working tree, and brings them back " +
                    "when you apply it.",
        )
        return
    }
    TwoPane(
        list = {
            // Keys keep the scroll position and focus where they were when a reload replaces the rows.
            LazyColumn(Modifier.fillMaxSize()) {
                items(stashes, key = { it.hash }) { stash -> StashRow(model, stash, stash.hash == selected?.hash) }
            }
        },
        detail = { selected?.let { StashDetail(model, it) } },
    )
}

@Composable
private fun StashRow(
    model: StashModel,
    stash: Stash,
    selected: Boolean,
) {
    val origin = origin(stash)
    ListRow(selected, "${stash.ref}, ${stash.message}, $origin", { model.select(stash) }) {
        Text(stash.ref, color = keelColors.textMuted, style = LocalCodeStyle.current, maxLines = 1)
        Column(Modifier.weight(1f)) {
            Text(
                stash.message,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Muted(origin, maxLines = 1)
        }
    }
}

/** Where and when the stash was made: "on main, 3 days ago". */
private fun origin(stash: Stash): String =
    listOfNotNull(stash.branch?.let { "on $it" }, TimeText.relative(stash.date.toInstant())).joinToString()

@Composable
private fun StashDetail(
    model: StashModel,
    stash: Stash,
) {
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(Dimens.SpaceMd), verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
            Text(stash.message, style = MaterialTheme.typography.titleMedium)
            Muted(
                listOfNotNull(
                    stash.ref,
                    stash.branch?.let { "made on $it" },
                    TimeText.absolute(stash.date.toInstant()),
                ).joinToString(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
                PrimaryButton("Apply", { model.apply(stash) }, shortcut = KeyAction.ApplyStash.shortcut)
                SecondaryButton("Pop…", { model.askPop(stash) })
                SecondaryButton("Branch from stash…", { model.askBranch(stash) })
                DangerButton("Drop…", { model.askDrop(stash) })
            }
        }
        StashFiles(model)
        DiffPane(model.diff, Modifier.weight(1f))
    }
}

@Composable
private fun StashFiles(model: StashModel) {
    val files by model.files.collectAsState()
    val inset = Modifier.padding(horizontal = Dimens.SpaceMd)
    when (val current = files) {
        is Loadable.Loading -> {
            Muted("Reading the stash…", inset)
        }

        // The diff pane below shows the same failure with its details and a retry.
        is Loadable.Failed -> {
            Muted(current.error.title, inset)
        }

        is Loadable.Ready -> {
            SectionHeader("Files", count = current.value.size)
            Column(inset.fillMaxWidth().heightIn(max = StashFilesMaxHeight).verticalScroll(rememberScrollState())) {
                current.value.forEach { file ->
                    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
                        Muted(file.status.label, maxLines = 1)
                        Text(
                            file.originalPath?.let { "$it → ${file.path}" } ?: file.path,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.MiddleEllipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CreateStashDialog(model: StashModel) {
    var message by remember { mutableStateOf("") }
    var untracked by remember { mutableStateOf(false) }
    var ignored by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }

    fun create() {
        model.create(StashRequest(message, includeUntracked = untracked, includeIgnored = ignored))
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    KeelDialog(
        "Stash changes",
        { model.dismissDialog() },
        buttons = {
            SecondaryButton("Cancel", { model.dismissDialog() })
            PrimaryButton("Stash", ::create)
        },
    ) {
        KeelTextField(
            message,
            { message = it },
            "Message (optional)",
            Modifier.fillMaxWidth(),
            focusRequester = focus,
            onSubmit = ::create,
        )
        // Ignored files are untracked too, so choosing them settles the first box.
        LabeledCheckbox("Include untracked files", untracked || ignored, { untracked = it }, enabled = !ignored)
        LabeledCheckbox("Include ignored files (rarely needed; asks again)", ignored, { ignored = it })
    }
}

@Composable
private fun BranchFromStashDialog(
    model: StashModel,
    stash: Stash,
) {
    var name by remember { mutableStateOf("") }
    // The name Git judged, with its verdict: a verdict about an older name must not enable the button.
    var judged by remember { mutableStateOf<Pair<String, String?>?>(null) }
    val focus = remember { FocusRequester() }
    val ready = name.isNotBlank() && judged == name to null

    fun create() {
        if (ready) model.branch(stash, name)
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(name) { judged = name to model.branchProblem(name) }
    KeelDialog(
        "Branch from ${stash.ref}",
        { model.dismissDialog() },
        buttons = {
            SecondaryButton("Cancel", { model.dismissDialog() })
            PrimaryButton("Create branch", ::create, enabled = ready)
        },
    ) {
        Muted(
            "Creates the branch at the commit ${stash.label} was made on, applies the stash there and removes it " +
                "from the list.",
        )
        KeelTextField(
            name,
            { name = it },
            "Branch name",
            Modifier.fillMaxWidth(),
            error = judged?.takeIf { it.first == name && name.isNotBlank() }?.second,
            focusRequester = focus,
            onSubmit = ::create,
        )
    }
}
