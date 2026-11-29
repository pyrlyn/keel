package keel.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import keel.core.AppContext
import keel.core.AppModel
import keel.core.AppPaths
import keel.core.Notifier
import keel.core.PickerModel
import keel.core.SettingsModel
import keel.core.Workspace
import keel.core.WorkspaceModels
import keel.ui.KeelTheme
import keel.ui.KeyDispatcher
import keel.ui.LocalDesktop
import keel.ui.LocalKeys
import keel.ui.PickerContent
import keel.ui.WorkspaceContent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.awt.Dimension

private const val APP_NAME = "Keel"
private val PickerSize = DpSize(900.dp, 640.dp)
private val WorkspaceSize = DpSize(1280.dp, 820.dp)

/** Below this the three-pane screens stop being usable, so the window does not shrink further. */
private val MinimumSize = Dimension(900, 560)

/** What the whole application shares, built once before the first window. */
private class Keel {
    private var notifier: Notifier? = null

    // The handler is installed before the notifier exists, hence the indirection.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + AppContext.crashHandler { notifier })
    val context = AppContext(AppPaths.resolve(), scope).also { notifier = it.notifier }
    val app = AppModel(context)
    val picker = PickerModel(app)
    val pickerSettings = SettingsModel(app, null)
    val desktop =
        SystemDesktop(editor = { context.settings.current.editor }) { title, message ->
            context.notifier.warning(title, message)
        }
}

fun main() {
    val keel = Keel()
    // Settings can be opened before the picker has loaded, and they show the result of this check.
    keel.app.checkGit()
    application {
        val settings by keel.context.settings.value
            .collectAsState()
        val workspaces by keel.app.workspaces.collectAsState()
        val pickerVisible by keel.app.pickerVisible.collectAsState()
        CompositionLocalProvider(LocalDesktop provides keel.desktop) {
            KeelTheme(settings.theme, settings.fontSize) {
                if (pickerVisible) PickerWindow(keel, canHide = workspaces.isNotEmpty())
                workspaces.forEach { workspace -> key(workspace.id) { WorkspaceWindow(keel, workspace) } }
            }
        }
    }
}

@Composable
private fun ApplicationScope.PickerWindow(
    keel: Keel,
    canHide: Boolean,
) {
    val keys = remember { KeyDispatcher() }
    Window(
        // With a repository open the picker is a switcher and just goes away; alone, it is the application.
        onCloseRequest = { if (canHide) keel.app.hidePicker() else exitApplication() },
        state = rememberWindowState(size = PickerSize),
        title = APP_NAME,
        onPreviewKeyEvent = keys::dispatch,
    ) {
        KeepUsable()
        CompositionLocalProvider(LocalKeys provides keys) {
            PickerContent(keel.picker, keel.pickerSettings, active = LocalWindowInfo.current.isWindowFocused)
        }
    }
}

@Composable
private fun WorkspaceWindow(
    keel: Keel,
    workspace: Workspace,
) {
    val models = remember(workspace) { WorkspaceModels(keel.app, workspace, keel.picker) }
    val keys = remember { KeyDispatcher() }
    Window(
        onCloseRequest = { keel.app.close(workspace) },
        state = rememberWindowState(size = WorkspaceSize),
        title = "${workspace.repository.root.fileName ?: workspace.repository.root} - $APP_NAME",
        onPreviewKeyEvent = keys::dispatch,
    ) {
        KeepUsable()
        val focused = LocalWindowInfo.current.isWindowFocused
        // There is no file watcher (docs/RESEARCH.md): coming back to the window is when the files
        // may have changed under it.
        LaunchedEffect(focused) { if (focused) workspace.refresh() }
        LaunchedEffect(workspace) { keel.app.focus.collect { if (it === workspace) window.toFront() } }
        CompositionLocalProvider(LocalKeys provides keys) { WorkspaceContent(models, active = focused) }
    }
}

@Composable
private fun FrameWindowScope.KeepUsable() {
    LaunchedEffect(window) { window.minimumSize = MinimumSize }
}
