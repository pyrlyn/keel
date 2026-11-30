package keel.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import keel.core.Destination
import keel.core.KeyAction
import keel.core.KeyContext
import keel.core.Notifier
import keel.core.Overlay
import keel.core.PickerModel
import keel.core.SettingsModel
import keel.core.WorkspaceModels

const val SWITCHER_HINT = "Type a branch name"
const val BACK_TO_REPOSITORIES = "Back to repositories"

/**
 * Everything inside one workspace window: the chrome, the screen the destination names, every dialog,
 * the palette, the notifications and the activity list.
 *
 * [active] is false while another window has the focus. Notifications belong to the application, not
 * to a window, so only the window in front shows them.
 */
@Composable
fun WorkspaceContent(
    models: WorkspaceModels,
    modifier: Modifier = Modifier,
    active: Boolean = true,
) {
    val workspace = models.workspace
    val destination by workspace.destination.collectAsState()
    val lastFetched by models.sync.lastFetched.collectAsState()
    val activityOpen by models.activityOpen.collectAsState()
    LaunchedEffect(destination) { models.show(destination) }
    // The chrome shows when the repository was last fetched, on every screen.
    ReloadOnChange(workspace) { models.sync.load() }
    // Registered before the screens, which are therefore asked first: Escape closes a screen's own
    // panel before it dismisses a notification.
    KeyHandler(KeyContext.Global) { action -> models.run(action) }
    WorkspaceShell(
        workspace = workspace,
        sync =
            SyncControls(
                lastFetched = lastFetched,
                fetch = { models.sync.fetch() },
                pull = { models.sync.pull() },
                push = { models.sync.push() },
            ),
        actions =
            ShellActions(
                openPicker = models.app::showPicker,
                switchBranch = { models.open(Overlay.BranchSwitcher) },
                openPalette = { models.open(Overlay.Palette) },
                showActivity = models::toggleActivity,
            ),
        modifier = modifier,
    ) {
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxSize()) {
                DestinationScreen(models, destination)
                Toasts(workspace.notifier, active, models::toggleActivity)
            }
            if (activityOpen) ActivityDrawer(workspace.notifier, onClose = models::closeActivity)
        }
    }
    WorkspaceDialogs(models)
}

@Composable
private fun DestinationScreen(
    models: WorkspaceModels,
    destination: Destination,
) {
    val fill = Modifier.fillMaxSize()
    when (destination) {
        Destination.Changes -> ChangesScreen(models.changes, fill)
        is Destination.History -> HistoryScreen(models.history, fill)
        Destination.Branches -> BranchesScreen(models.branches, fill)
        Destination.Stash -> StashScreen(models.stash, fill)
        Destination.Remotes -> RemotesScreen(models.sync, fill)
        Destination.Tags -> TagsScreen(models.tags, fill)
        Destination.Settings -> SettingsScreen(models.settings, fill)
        is Destination.Operation -> OperationScreen(models.operation, fill)
        is Destination.Blame -> BlameScreen(models.blame, fill)
    }
}

/**
 * Every dialog of the window, mounted once. A dialog can be asked for from another screen than its
 * own (a tag created from History, a stash from the palette), so none of them lives inside a screen.
 */
@Composable
private fun WorkspaceDialogs(models: WorkspaceModels) {
    ChangesDialogs(models.changes)
    HistoryDialogs(models.history)
    BlameDialogs(models.blame)
    BranchesDialogs(models.branches)
    OperationDialogs(models.operation)
    StashDialogs(models.stash)
    SyncDialogs(models.sync)
    TagsDialogs(models.tags)
    val overlay by models.overlay.collectAsState()
    val busy by models.workspace.busy.collectAsState()
    when (val shown = overlay) {
        null -> {}

        Overlay.Palette -> {
            PaletteDialog(models.paletteOf(shown), models::closeOverlay, busy = busy)
        }

        Overlay.BranchSwitcher -> {
            PaletteDialog(
                models.paletteOf(shown),
                models::closeOverlay,
                title = KeyAction.BranchSwitcher.title,
                hint = SWITCHER_HINT,
                busy = busy,
            )
        }
    }
}

@Composable
private fun Toasts(
    notifier: Notifier,
    active: Boolean,
    onShowActivity: () -> Unit,
) {
    if (!active) return
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomEnd) { ToastHost(notifier, onShowActivity) }
}

/**
 * The window shown while no repository is chosen: the welcome and repository picker, with Settings one
 * step away because there is no workspace to open them in.
 */
@Composable
fun PickerContent(
    picker: PickerModel,
    settings: SettingsModel,
    modifier: Modifier = Modifier,
    active: Boolean = true,
) {
    var showSettings by remember { mutableStateOf(false) }
    var showActivity by remember { mutableStateOf(false) }
    val notifier = picker.app.context.notifier
    // Registered before the picker, which is asked first and closes itself on Escape over an open
    // repository; what it leaves is handled here.
    KeyHandler(KeyContext.Global) { action ->
        when (action) {
            KeyAction.OpenSettings -> {
                showSettings = true
                true
            }

            KeyAction.ActivityHistory -> {
                showActivity = !showActivity
                true
            }

            KeyAction.Dismiss -> {
                val closed = showActivity || showSettings
                if (showActivity) showActivity = false else showSettings = false
                closed || notifier.dismissTop()
            }

            else -> {
                false
            }
        }
    }
    Row(modifier.fillMaxSize().background(keelColors.background)) {
        Box(Modifier.weight(1f).fillMaxSize()) {
            if (showSettings) {
                Column(Modifier.fillMaxSize()) {
                    Toolbar { LinkButton(BACK_TO_REPOSITORIES, { showSettings = false }) }
                    SettingsScreen(settings, Modifier.weight(1f))
                }
            } else {
                PickerScreen(picker, Modifier.fillMaxSize(), onOpenSettings = { showSettings = true })
            }
            Toasts(notifier, active) { showActivity = true }
        }
        if (showActivity) ActivityDrawer(notifier, onClose = { showActivity = false })
    }
    PickerDialogs(picker)
}
