package keel.ui

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import keel.core.FormStatus
import keel.core.KeyAction
import keel.core.KeyContext
import keel.core.Keymap
import keel.core.Loadable
import keel.core.PickerDialog
import keel.core.PickerFailure
import keel.core.PickerModel
import keel.core.RepositoryDetail
import keel.core.RepositoryEntry
import keel.core.Severity
import keel.core.TimeText
import keel.core.UserError
import keel.git.GitVersion
import keel.git.Identity
import kotlinx.coroutines.launch
import java.io.File
import java.nio.file.Path

private const val TAGLINE = "A fast, focused Git client."
private const val IDENTITY_MISSING = "Commits need a name and an email address."
private const val OK = "OK"
private const val LOCATE = "Locate…"
private const val REMOVE = "Remove from list"
private const val REVEAL = "Reveal in file manager"
private const val OPEN = "Open"
private const val OPEN_IN_NEW_WINDOW = "Open in new window"
private const val SETTINGS = "Settings"
private const val OPEN_SETTINGS = "Open Settings"

/**
 * The welcome screen and repository picker.
 *
 * Until the first-run checks are finished or skipped it is the welcome screen, with those checks above
 * the list; afterwards it is the picker, with search. Both share the actions, the list and the detail.
 */
@Composable
fun PickerScreen(
    model: PickerModel,
    modifier: Modifier = Modifier,
    onOpenSettings: () -> Unit,
) {
    val session by model.session.collectAsState()
    val search = remember { FocusRequester() }
    LaunchedEffect(model) { model.load() }
    PickerKeys(model, search.takeIf { session.firstRunDone })
    Column(
        modifier.fillMaxSize().background(keelColors.background).padding(Dimens.SpaceLg),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceMd),
    ) {
        Header()
        Actions(model)
        if (session.firstRunDone) Search(model, search)
        Row(Modifier.weight(1f).fillMaxWidth()) {
            RepositoryList(model, onOpenSettings, Modifier.weight(1f).fillMaxHeight())
            SelectedDetail(model)
        }
        LinkButton(SETTINGS, onOpenSettings)
    }
}

/**
 * The dialogs the picker asks for. A [PickerDialog.Folder] request has no dialog of Keel's own: it is
 * answered by the operating system's folder picker.
 */
@Composable
fun PickerDialogs(model: PickerModel) {
    val dialog by model.dialog.collectAsState()
    val desktop = LocalDesktop.current
    when (val current = dialog) {
        null -> {}

        is PickerDialog.Folder -> {
            LaunchedEffect(current) { model.folderChosen(desktop.pickFolder(current.title)) }
        }

        PickerDialog.Clone -> {
            CloneDialog(model)
        }

        PickerDialog.Create -> {
            CreateDialog(model)
        }

        is PickerDialog.Forget -> {
            ConfirmDialog(
                title = "Remove ${current.entry.name} from the list?",
                message = "Keel forgets this repository. The folder ${current.entry.path} on disk is not touched.",
                confirmLabel = "Remove",
                onConfirm = { model.forget(current.entry) },
                onDismiss = model::dismiss,
                destructive = false,
            )
        }
    }
}

/** [search] is null while the search field is not on screen. */
@Composable
private fun PickerKeys(
    model: PickerModel,
    search: FocusRequester?,
) {
    val app = model.app
    // Escape closes the picker only over an open repository: with none, it is the only window.
    KeyHandler(KeyContext.Global) { action ->
        when (action) {
            KeyAction.OpenRepository -> handled { model.ask(PickerDialog.OpenFolder) }
            KeyAction.CloneRepository -> handled { model.ask(PickerDialog.Clone) }
            KeyAction.Find -> search != null && handled { search.requestFocus() }
            KeyAction.Dismiss -> app.workspaces.value.isNotEmpty() && handled { app.hidePicker() }
            else -> false
        }
    }
    KeyHandler(KeyContext.Picker) { action ->
        when (action) {
            KeyAction.CreateRepository -> handled { model.ask(PickerDialog.Create) }
            KeyAction.PinRepository -> model.selectedEntry?.let { handled { model.togglePin(it) } } ?: false
            KeyAction.OpenSelectedRepository -> handled { model.activate() }
            KeyAction.NextRepository -> handled { model.move(1) }
            KeyAction.PreviousRepository -> handled { model.move(-1) }
            else -> false
        }
    }
}

/** Runs [block] and reports the key press as used. */
private inline fun handled(block: () -> Unit): Boolean {
    block()
    return true
}

@Composable
private fun Header() {
    Column {
        // The wordmark is this text, so it is the heading a screen reader announces: "Keel".
        Text("Keel", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        Muted(TAGLINE)
    }
}

@Composable
private fun Actions(model: PickerModel) {
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
        PrimaryButton(
            KeyAction.OpenRepository.title,
            { model.ask(PickerDialog.OpenFolder) },
            shortcut = KeyAction.OpenRepository.shortcut,
        )
        PrimaryButton(
            KeyAction.CloneRepository.title,
            { model.ask(PickerDialog.Clone) },
            shortcut = KeyAction.CloneRepository.shortcut,
        )
        PrimaryButton(
            KeyAction.CreateRepository.title,
            { model.ask(PickerDialog.Create) },
            shortcut = KeyAction.CreateRepository.shortcut,
        )
    }
}

@Composable
private fun Search(
    model: PickerModel,
    focus: FocusRequester,
) {
    val query by model.query.collectAsState()
    val rows by model.rows.collectAsState()
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm), verticalAlignment = Alignment.CenterVertically) {
        SearchField(
            query,
            model::setQuery,
            // Arrow keys are bare keys, which the dispatcher keeps away from text fields; the list must
            // still be steppable while the search field has focus.
            Modifier.width(Dimens.ListPaneWidth).onPreviewKeyEvent { event ->
                when (event.toShortcut()?.let { Keymap.find(it, KeyContext.Picker) }) {
                    KeyAction.NextRepository -> handled { model.move(1) }
                    KeyAction.PreviousRepository -> handled { model.move(-1) }
                    else -> false
                }
            },
            label = "Search repositories",
            focusRequester = focus,
            onSubmit = { model.activate() },
        )
        // Announced when the result changes, without moving focus out of the field.
        Muted(resultCount(rows.size), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

private fun resultCount(count: Int): String = if (count == 1) "1 repository" else "$count repositories"

@Composable
private fun RepositoryList(
    model: PickerModel,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val entries by model.entries.collectAsState()
    val rows by model.rows.collectAsState()
    val selected by model.selected.collectAsState()
    val failure by model.failure.collectAsState()
    val pinned = rows.filter { it.pinned }
    val recent = rows.filterNot { it.pinned }
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(Dimens.SpaceXs)) {
        item { Notices(model, failure.takeIf { known -> rows.none { it.path == known?.path } }, onOpenSettings) }
        when {
            entries is Loadable.Loading -> item { LoadingState("Reading repositories") }
            entries.valueOrNull.isNullOrEmpty() -> item { NoRepositories() }
            rows.isEmpty() -> item { EmptyState("No repositories match", message = "Try another search.") }
        }
        section("Pinned", pinned, selected, failure, model)
        section("Recent", recent, selected, failure, model)
    }
}

@Composable
private fun NoRepositories() {
    EmptyState(
        "No repositories yet",
        message = "Open a folder, clone from a URL, or create a new repository with the buttons above.",
    )
}

private fun LazyListScope.section(
    title: String,
    rows: List<RepositoryEntry>,
    selected: String?,
    failure: PickerFailure?,
    model: PickerModel,
) {
    if (rows.isEmpty()) return
    item(key = title) { SectionHeader(title, count = rows.size) }
    items(rows, key = { it.path }) { entry ->
        RepositoryRow(entry, entry.path == selected, model)
        failure?.takeIf { it.path == entry.path }?.let { RowFailure(entry, it.error, model) }
    }
}

/** Everything above the rows that is not a row: Git problems, first-run checks, prompts and progress. */
@Composable
private fun Notices(
    model: PickerModel,
    unlisted: PickerFailure?,
    onOpenSettings: () -> Unit,
) {
    val session by model.session.collectAsState()
    val settings by model.settings.collectAsState()
    val git by model.gitCheck.collectAsState()
    val identity by model.identity.collectAsState()
    val busy by model.busy.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
        (git as? Loadable.Failed)?.let { GitProblem(it.error, model, onOpenSettings) }
        if (!session.firstRunDone) {
            FirstRunChecks(model, git, identity, settings.cloneDirectory)
        } else if (identity.valueOrNull?.complete == false) {
            Banner(Severity.Warning, "Git identity is not set", message = IDENTITY_MISSING) {
                LinkButton(OPEN_SETTINGS, onOpenSettings)
            }
        }
        if (settings.showTips) Tip(model)
        unlisted?.let { UnlistedFailure(it.error, model) }
        busy?.let { WaitLine(it) }
    }
}

@Composable
private fun GitProblem(
    error: UserError,
    model: PickerModel,
    onOpenSettings: () -> Unit,
) {
    Banner(Severity.Error, error.title, message = error.advice) {
        LinkButton(OPEN_SETTINGS, onOpenSettings)
        LinkButton("Check again", { model.checkGit() })
    }
}

@Composable
private fun Tip(model: PickerModel) {
    val palette = KeyAction.CommandPalette.shortcut
    Banner(
        Severity.Info,
        "Tip",
        message = "Press ${palette.label()} on any screen to find a command by name.",
    ) { LinkButton("Don't show again", { model.setShowTips(false) }) }
}

@Composable
private fun UnlistedFailure(
    error: UserError,
    model: PickerModel,
) {
    Banner(Severity.Error, error.title, message = error.advice) { LinkButton("Dismiss", model::dismissFailure) }
    TechnicalDetail(error.detail)
}

/** The optional first-run checks. Each one states its result in words, never by colour alone. */
@Composable
private fun FirstRunChecks(
    model: PickerModel,
    git: Loadable<GitVersion>,
    identity: Loadable<Identity>,
    cloneDirectory: String?,
) {
    val ready = git is Loadable.Ready && identity.valueOrNull?.complete == true
    Column(
        Modifier
            .fillMaxWidth()
            .border(Dimens.Border, keelColors.border, RoundedCornerShape(Dimens.Corner))
            .padding(Dimens.SpaceMd),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
    ) {
        Text("First-run checks", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
        CheckLine("Git", gitCheckText(git))
        IdentityCheck(model, identity)
        Row(
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CheckLine("Default clone location", cloneDirectory ?: "Not set; clones go to your home folder")
            SecondaryButton("Choose…", { model.ask(PickerDialog.CloneLocation) })
        }
        // Nothing here is required: the checks can be left for later and reached again from Settings.
        PrimaryButton(if (ready) "Done" else "Skip", { model.finishFirstRun() })
    }
}

@Composable
private fun CheckLine(
    name: String,
    status: String,
) {
    Text("$name: $status", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

@Composable
private fun IdentityCheck(
    model: PickerModel,
    identity: Loadable<Identity>,
) {
    val current = identity.valueOrNull
    when {
        identity is Loadable.Loading -> CheckLine("Git identity", "Checking")
        identity is Loadable.Failed -> CheckLine("Git identity", "${Severity.Error.label}, ${identity.error.title}")
        current?.complete == true -> CheckLine("Git identity", "$OK, ${current.name} <${current.email}>")
        else -> IdentityForm(model, current)
    }
}

@Composable
private fun IdentityForm(
    model: PickerModel,
    current: Identity?,
) {
    val problem by model.identityError.collectAsState()
    var name by remember { mutableStateOf(current?.name.orEmpty()) }
    var email by remember { mutableStateOf(current?.email.orEmpty()) }
    val save: () -> Unit = { model.saveIdentity(name, email) }
    CheckLine("Git identity", "Not set. $IDENTITY_MISSING")
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm), verticalAlignment = Alignment.CenterVertically) {
        KeelTextField(name, { name = it }, "Your name", Modifier.width(Dimens.FieldMinWidth), onSubmit = save)
        KeelTextField(
            email,
            { email = it },
            "Your email",
            Modifier.width(Dimens.FieldMinWidth),
            error = problem,
            onSubmit = save,
        )
        SecondaryButton("Save identity", save)
    }
}

@Composable
private fun RepositoryRow(
    entry: RepositoryEntry,
    selected: Boolean,
    model: PickerModel,
) {
    val desktop = LocalDesktop.current
    val opened = entry.lastOpened?.let { "last opened ${TimeText.relative(it)}" } ?: "never opened"
    val pinned = "pinned".takeIf { entry.pinned }
    val missing = "missing".takeIf { entry.missing }
    val description = listOfNotNull(entry.name, entry.path, opened, pinned, missing).joinToString(", ")
    ContextMenuArea(
        items = {
            listOfNotNull(
                ContextMenuItem(OPEN) { model.open(entry.path) },
                ContextMenuItem(OPEN_IN_NEW_WINDOW) { model.open(entry.path, newWindow = true) },
                ContextMenuItem(pinLabel(entry)) { model.togglePin(entry) },
                ContextMenuItem(REVEAL) { desktop.reveal(Path.of(entry.path)) }.takeUnless { entry.missing },
                ContextMenuItem(LOCATE) { model.ask(PickerDialog.Locate(entry)) },
                ContextMenuItem(REMOVE) { model.ask(PickerDialog.Forget(entry)) },
            )
        },
    ) {
        ListRow(selected, description, { model.select(entry.path) }, onDoubleClick = { model.open(entry.path) }) {
            Text(entry.name, maxLines = 1)
            Muted(entry.path, Modifier.weight(1f), maxLines = 1)
            Muted(opened, maxLines = 1)
            if (entry.pinned) Badge("Pinned")
            if (entry.missing) Badge("Missing", tone = keelColors.warning)
        }
    }
}

private fun pinLabel(entry: RepositoryEntry): String = if (entry.pinned) "Unpin" else "Pin"

/** A failure to open or relocate, shown on the row it belongs to so the rest of the list stays usable. */
@Composable
private fun RowFailure(
    entry: RepositoryEntry,
    error: UserError,
    model: PickerModel,
) {
    Column(Modifier.padding(horizontal = Dimens.SpaceMd), verticalArrangement = Arrangement.spacedBy(Dimens.SpaceXs)) {
        Banner(Severity.Error, error.title, message = error.advice) {
            LinkButton(LOCATE, { model.ask(PickerDialog.Locate(entry)) })
            LinkButton(REMOVE, { model.ask(PickerDialog.Forget(entry)) })
            LinkButton("Dismiss", model::dismissFailure)
        }
        TechnicalDetail(error.detail)
    }
}

/** What is known about the selected repository, and every row action for keyboard users. */
@Composable
private fun SelectedDetail(model: PickerModel) {
    val rows by model.rows.collectAsState()
    val selected by model.selected.collectAsState()
    val detail by model.detail.collectAsState()
    val entry = rows.firstOrNull { it.path == selected } ?: return
    val desktop = LocalDesktop.current
    Box(Modifier.width(Dimens.Border).fillMaxHeight().background(keelColors.border))
    Column(
        Modifier.width(Dimens.DetailPaneWidth).fillMaxHeight().verticalScroll(rememberScrollState()).padding(
            start = Dimens.SpaceMd,
        ),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
    ) {
        Text(entry.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        Muted(entry.path)
        stateLine(entry, detail.takeIf { it?.path == entry.path })?.let { Text(it) }
        Muted(entry.lastOpened?.let { "Last opened ${TimeText.absolute(it)}" } ?: "Never opened")
        PrimaryButton(OPEN, { model.open(entry.path) }, shortcut = KeyAction.OpenSelectedRepository.shortcut)
        SecondaryButton(OPEN_IN_NEW_WINDOW, { model.open(entry.path, newWindow = true) })
        SecondaryButton(pinLabel(entry), { model.togglePin(entry) }, shortcut = KeyAction.PinRepository.shortcut)
        SecondaryButton(REVEAL, { desktop.reveal(Path.of(entry.path)) }, enabled = !entry.missing)
        SecondaryButton(LOCATE, { model.ask(PickerDialog.Locate(entry)) })
        SecondaryButton(REMOVE, { model.ask(PickerDialog.Forget(entry)) })
    }
}

/** Null while the branch is still being read or cannot be read; opening the repository reports why. */
private fun stateLine(
    entry: RepositoryEntry,
    detail: RepositoryDetail?,
): String? =
    when {
        entry.missing -> "Missing: the folder is no longer at this path."
        detail == null -> null
        else -> "${detail.branch ?: "Detached HEAD"}, ${if (detail.dirty) "uncommitted changes" else "no changes"}"
    }

@Composable
private fun CloneDialog(model: PickerModel) {
    val status by model.form.collectAsState()
    var url by remember { mutableStateOf("") }
    var parent by remember { mutableStateOf(model.defaultCloneParent()) }
    // Null while the folder name follows the URL, as `git clone` itself would name it.
    var chosenName by remember { mutableStateOf<String?>(null) }
    val name = chosenName ?: PickerModel.repositoryNameFrom(url)
    val destination = if (name.isBlank()) "" else parent.trimEnd(File.separatorChar) + File.separator + name.trim()
    val problem = remember(url, destination) { PickerModel.cloneProblem(url, destination) }
    val focus = remember { FocusRequester() }
    val start: () -> Unit = { if (problem == null && !status.running) model.clone(url, destination) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    KeelDialog(
        KeyAction.CloneRepository.title,
        model::dismiss,
        wide = true,
        buttons = {
            if (status.running) SecondaryButton("Cancel clone", model::cancelClone)
            SecondaryButton("Close", model::dismiss)
            PrimaryButton("Clone", start, enabled = problem == null && !status.running)
        },
    ) {
        KeelTextField(
            url,
            { url = it },
            "Repository URL",
            Modifier.fillMaxWidth(),
            enabled = !status.running,
            focusRequester = focus,
            onSubmit = start,
        )
        FolderField(parent, { parent = it }, "Parent folder", enabled = !status.running)
        KeelTextField(
            name,
            { chosenName = it },
            "Folder name",
            Modifier.fillMaxWidth(),
            error = problem.takeIf { url.isNotBlank() },
            enabled = !status.running,
            onSubmit = start,
        )
        if (destination.isNotEmpty()) Muted("Clones into $destination")
        FormOutcome(status)
    }
}

@Composable
private fun CreateDialog(model: PickerModel) {
    val status by model.form.collectAsState()
    var path by remember { mutableStateOf("") }
    val problem = remember(path) { PickerModel.createProblem(path) }
    val start: () -> Unit = { if (problem == null && !status.running) model.create(path) }
    KeelDialog(
        KeyAction.CreateRepository.title,
        model::dismiss,
        wide = true,
        buttons = {
            SecondaryButton("Cancel", model::dismiss)
            PrimaryButton("Create", start, enabled = problem == null && !status.running)
        },
    ) {
        FolderField(
            path,
            { path = it },
            "Folder for the new repository",
            enabled = !status.running,
            error = problem.takeIf { path.isNotBlank() },
            onSubmit = start,
        )
        Muted("The folder is created if it does not exist. Files already in it are left as they are.")
        FormOutcome(status)
    }
}

/** A folder path that can be typed or chosen with the native folder picker. */
@Composable
private fun FolderField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    enabled: Boolean,
    error: String? = null,
    onSubmit: (() -> Unit)? = null,
) {
    val desktop = LocalDesktop.current
    val scope = rememberCoroutineScope()
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm), verticalAlignment = Alignment.CenterVertically) {
        KeelTextField(
            value,
            onValueChange,
            label,
            Modifier.weight(1f),
            error = error,
            enabled = enabled,
            onSubmit = onSubmit,
        )
        SecondaryButton(
            "Browse…",
            { scope.launch { desktop.pickFolder(label)?.let { onValueChange(it.toString()) } } },
            enabled = enabled,
        )
    }
}

/** Progress while Git works, then the failure if there was one. */
@Composable
private fun FormOutcome(status: FormStatus) {
    if (status.running) {
        WaitLine(status.progress)
    } else if (status.progress.isNotEmpty()) {
        Muted(status.progress, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
    status.error?.let { error ->
        Banner(Severity.Error, error.title, message = error.advice)
        TechnicalDetail(error.detail)
    }
}
