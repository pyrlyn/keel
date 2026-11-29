package keel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.waitUntilAtLeastOneExists
import keel.core.AppModel
import keel.core.Workspace
import keel.core.testing.testApp
import keel.core.testing.testWorkspace
import keel.git.testing.TempRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Every step of a screen test spawns a real `git`, so the limits are generous. */
internal val UI_TEST_TIMEOUT = 3.minutes
internal val UI_WAIT = 30.seconds

/**
 * Runs a screen test against a workspace over a fresh repository.
 *
 * The workspace gets a real scope rather than the test scheduler: its work happens in `git`
 * processes, which virtual time cannot skip, so the test waits for results with [awaitText].
 */
@OptIn(ExperimentalTestApi::class)
internal fun workspaceUiTest(block: suspend ComposeUiTest.(workspace: Workspace, repo: TempRepo) -> Unit) =
    runComposeUiTest(testTimeout = UI_TEST_TIMEOUT) {
        TempRepo.create().use { repo ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                block(testWorkspace(scope, repo), repo)
            } finally {
                scope.cancel()
            }
        }
    }

/** Shows [content] the way the application does, with a clipboard that stays inside the test. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.setKeelContent(
    keys: KeyDispatcher = KeyDispatcher(),
    copied: MutableList<String> = mutableListOf(),
    content: @Composable () -> Unit,
) = setContent {
    CompositionLocalProvider(LocalKeys provides keys, LocalCopyText provides { copied += it }) {
        KeelTheme(content = content)
    }
}

@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.awaitText(
    text: String,
    substring: Boolean = false,
) = waitUntilAtLeastOneExists(hasText(text, substring = substring), UI_WAIT.inWholeMilliseconds)

/** Waits for something outside the UI, such as the repository reaching a state. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.await(condition: () -> Boolean) =
    waitUntil(timeoutMillis = UI_WAIT.inWholeMilliseconds, condition = condition)

/**
 * Runs a screen test against the application model over a fresh repository, for the screens that are
 * shown with no workspace. The scope is a real one for the reason given on [workspaceUiTest].
 */
@OptIn(ExperimentalTestApi::class)
internal fun appModelUiTest(block: suspend ComposeUiTest.(app: AppModel, repo: TempRepo) -> Unit) =
    runComposeUiTest(testTimeout = UI_TEST_TIMEOUT) {
        TempRepo.create().use { repo ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                block(testApp(scope, repo), repo)
            } finally {
                scope.cancel()
            }
        }
    }

/** Stands in for the operating system: answers the folder picker with [folder] and records the rest. */
internal class RecordingDesktop(
    var folder: Path? = null,
) : DesktopActions {
    val asked = mutableListOf<String>()
    val revealed = mutableListOf<Path>()
    val browsed = mutableListOf<String>()

    override suspend fun pickFolder(title: String): Path? {
        asked += title
        return folder
    }

    override fun reveal(path: Path) {
        // `+=` would add the path's segments one by one: a Path is an Iterable of Paths.
        revealed.add(path)
    }

    override fun open(
        path: Path,
        editor: String?,
    ) = Unit

    override fun browse(url: String) {
        browsed += url
    }
}

/** The text field with [label]; found by its label as a user would. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.field(label: String) = onNode(hasSetTextAction() and hasText(label))

/** Forms and actions wait for Git's answer before they can be confirmed. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.awaitEnabled(text: String) =
    await { onAllNodes(hasText(text) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }

/** Focus arrives a frame after the dialog or the key press that moves it. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.awaitFocused(text: String) =
    await { onAllNodes(hasText(text) and isFocused()).fetchSemanticsNodes().isNotEmpty() }
