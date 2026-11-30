package keel.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.waitUntilAtLeastOneExists
import keel.core.AppModel
import keel.core.KeyAction
import keel.core.Keys
import keel.core.PickerDialog
import keel.core.PickerModel
import keel.core.Severity
import keel.core.Shortcut
import keel.core.testing.testApp
import keel.git.Identity
import keel.git.testing.TempRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PickerScreenTest {
    private class Screen(
        val model: PickerModel,
        val keys: KeyDispatcher,
        val desktop: RecordingDesktop,
    ) {
        var settingsOpened = 0
    }

    private fun ComposeUiTest.show(
        app: AppModel,
        firstRunDone: Boolean = true,
    ): Screen {
        app.context.session.update { it.copy(firstRunDone = firstRunDone) }
        val screen = Screen(PickerModel(app), KeyDispatcher(), RecordingDesktop())
        setKeelContent(screen.keys) {
            CompositionLocalProvider(LocalDesktop provides screen.desktop) {
                PickerScreen(screen.model, onOpenSettings = { screen.settingsOpened++ })
                PickerDialogs(screen.model)
            }
        }
        return screen
    }

    private fun ComposeUiTest.press(
        screen: Screen,
        action: KeyAction,
    ) = runOnIdle { assertTrue(screen.keys.dispatch(action.shortcut), "${action.title} was not handled") }

    private fun AppModel.remember(vararg paths: Path) = paths.forEach { context.recents.touch(it.toString()) }

    private fun TempRepo.folder(name: String): Path = Files.createDirectories(sandbox.resolve(name))

    private fun row(name: String) = hasContentDescription("$name, ", substring = true)

    @Test
    fun theWelcomeScreenShowsTheFirstRunChecksUntilTheyAreDone() =
        appModelUiTest { app, _ ->
            val screen = show(app, firstRunDone = false)

            awaitText("First-run checks")
            awaitText("Git: OK", substring = true)
            awaitText("Git identity: OK, ${TempRepo.USER_NAME} <${TempRepo.USER_EMAIL}>")
            awaitText("No repositories yet")
            onNodeWithText("Search repositories").assertDoesNotExist()
            onNodeWithText("Done").performClick()

            await { screen.model.session.value.firstRunDone }
            awaitText("Search repositories")
            onNodeWithText("First-run checks").assertDoesNotExist()
        }

    @Test
    fun aMissingIdentityCanBeSetFromTheWelcomeScreen() =
        appModelUiTest { app, repo ->
            repo.git("config", "--global", "--unset", "user.email")
            val screen = show(app, firstRunDone = false)

            awaitText("Your email")
            onNodeWithText("Skip").assertExists()
            onNodeWithText("Your email").performTextInput("not an email")
            onNodeWithText("Save identity").performClick()
            awaitText("Error: This does not look like an email address.")

            onNodeWithText("Your email").performTextReplacement("new@example.com")
            onNodeWithText("Save identity").performClick()

            awaitText("Git identity: OK, ${TempRepo.USER_NAME} <new@example.com>")
            assertEquals(Identity(TempRepo.USER_NAME, "new@example.com"), screen.model.identity.value.valueOrNull)
        }

    @Test
    fun theDefaultCloneLocationIsChosenWithTheFolderPicker() =
        appModelUiTest { app, repo ->
            val screen = show(app, firstRunDone = false)
            screen.desktop.folder = repo.sandbox

            awaitText("Choose…")
            onNodeWithText("Choose…").performClick()

            await { app.context.settings.current.cloneDirectory == repo.sandbox.toString() }
            awaitText("Default clone location: ${repo.sandbox}")
            assertEquals(listOf(PickerDialog.CloneLocation.title), screen.desktop.asked)
        }

    @Test
    fun tipsCanBeTurnedOffAndTheSettingsLinkOpensSettings() =
        appModelUiTest { app, _ ->
            val screen = show(app)

            awaitText("${Severity.Info.label}: Tip")
            onNodeWithText("Don't show again").performClick()
            await { !app.context.settings.current.showTips }
            onNodeWithText("${Severity.Info.label}: Tip").assertDoesNotExist()

            onNodeWithText("Settings").performClick()
            assertEquals(1, screen.settingsOpened)
        }

    @Test
    fun openAsksTheSystemForAFolderAndOpensIt() =
        appModelUiTest { app, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val screen = show(app)
            screen.desktop.folder = repo.root

            onNodeWithText(KeyAction.OpenRepository.title).performClick()

            await { app.workspaces.value.map { it.repository.root } == listOf(repo.root) }
            assertEquals(listOf(PickerDialog.OpenFolder.title), screen.desktop.asked)
            awaitText("Recent (1)")
        }

    @Test
    fun aRepositoryInTheListOpensOnDoubleClick() =
        appModelUiTest { app, repo ->
            repo.commit("first", "a.txt" to "one\n")
            app.remember(repo.root)
            show(app)

            waitUntilAtLeastOneExists(row(repo.repository.name), UI_WAIT.inWholeMilliseconds)
            awaitText("${TempRepo.DEFAULT_BRANCH}, no changes")
            onNode(row(repo.repository.name)).performMouseInput { doubleClick() }

            await { app.workspaces.value.size == 1 }
        }

    @Test
    fun theKeyboardStepsThroughRowsPinsAndOpens() =
        appModelUiTest { app, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val other = repo.folder("other")
            app.remember(other, repo.root)
            val screen = show(app)
            awaitText("Recent (2)")
            assertEquals(repo.root.toString(), screen.model.selected.value)

            press(screen, KeyAction.NextRepository)
            assertEquals(other.toString(), screen.model.selected.value)
            press(screen, KeyAction.PinRepository)
            awaitText("Pinned (1)")
            awaitText("Unpin")

            press(screen, KeyAction.NextRepository)
            assertEquals(repo.root.toString(), screen.model.selected.value)
            press(screen, KeyAction.OpenSelectedRepository)
            await { app.workspaces.value.size == 1 }
        }

    @Test
    fun searchNarrowsTheListAndSaysHowManyAreLeft() =
        appModelUiTest { app, repo ->
            app.remember(repo.folder("alpha"), repo.folder("beta"))
            val screen = show(app)
            awaitText("2 repositories")

            press(screen, KeyAction.Find)
            onNodeWithText("Search repositories").performTextInput("alp")

            awaitText("1 repository")
            onNode(row("beta")).assertDoesNotExist()
            onNodeWithText("Search repositories").performTextReplacement("nothing like it")
            awaitText("No repositories match")
        }

    @Test
    fun removingARepositoryAsksFirstAndLeavesTheFolder() =
        appModelUiTest { app, repo ->
            val kept = repo.folder("kept")
            app.remember(kept)
            val screen = show(app)
            val rows = screen.model.rows
            awaitText("Remove from list")

            onNodeWithText("Remove from list").performClick()
            awaitText("Remove kept from the list?")
            assertEquals(1, rows.value.size)
            onNodeWithText("Remove").performClick()

            await { rows.value.isEmpty() }
            awaitText("No repositories yet")
            assertTrue(Files.isDirectory(kept))
        }

    @Test
    fun aMissingFolderIsMarkedInWordsAndItsFailureStaysOnTheRow() =
        appModelUiTest { app, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val gone = repo.sandbox.resolve("gone")
            app.remember(gone)
            val screen = show(app)
            val rows = screen.model.rows
            screen.desktop.folder = repo.root

            awaitText("Missing")
            awaitText("Missing: the folder is no longer at this path.")
            onNodeWithText("Reveal in file manager").assertIsNotEnabled()
            press(screen, KeyAction.OpenSelectedRepository)
            await { screen.model.failure.value != null }
            val failure = assertNotNull(screen.model.failure.value)
            assertEquals(gone.toString(), failure.path)
            awaitText("${Severity.Error.label}: ${failure.error.title}")

            onAllNodesWithText("Locate…").assertCountEquals(2)
            onAllNodesWithText("Locate…")[0].performClick()

            await { rows.value.map { it.path } == listOf(repo.root.toString()) }
            assertEquals(listOf("Locate gone"), screen.desktop.asked)
            onNodeWithText("${Severity.Error.label}: ${failure.error.title}").assertDoesNotExist()
        }

    @Test
    fun theContextMenuActsOnTheRowThatWasClicked() =
        appModelUiTest { app, repo ->
            val first = repo.folder("first")
            val second = repo.folder("second")
            app.remember(first, second)
            val screen = show(app)
            awaitText("Recent (2)")
            assertEquals(second.toString(), screen.model.selected.value)
            onAllNodesWithText("Reveal in file manager").assertCountEquals(1)

            onNode(row("first")).performMouseInput { rightClick() }
            awaitText("Open in new window")
            onAllNodesWithText("Reveal in file manager").assertCountEquals(2)
            onAllNodesWithText("Reveal in file manager")[1].performClick()

            assertEquals(listOf(first), screen.desktop.revealed)
        }

    @Test
    fun cloneCopiesTheRepositoryIntoTheDefaultLocationAndOpensIt() =
        appModelUiTest { app, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val clones = repo.folder("clones")
            app.context.settings.update { it.copy(cloneDirectory = clones.toString()) }
            val screen = show(app)
            val target = clones.resolve(repo.repository.name)

            press(screen, KeyAction.CloneRepository)
            awaitText("Repository URL")
            onNodeWithText("Clone").assertIsNotEnabled()
            onNodeWithText("Repository URL").performTextInput(repo.root.toString())
            awaitText("Clones into $target")
            onNodeWithText("Clone").performClick()

            await { app.workspaces.value.map { it.repository.root } == listOf(target) }
            await { screen.model.dialog.value == null }
            assertEquals("one\n", Files.readString(target.resolve("a.txt")))
        }

    @Test
    fun aCloneThatFailsKeepsTheDialogAndSaysWhy() =
        appModelUiTest { app, repo ->
            app.context.settings.update { it.copy(cloneDirectory = repo.folder("clones").toString()) }
            val screen = show(app)

            onNodeWithText(KeyAction.CloneRepository.title).performClick()
            awaitText("Repository URL")
            onNodeWithText("Repository URL").performTextInput(repo.sandbox.resolve("no-such-repository").toString())
            onNodeWithText("Clone").performClick()

            await { screen.model.form.value.error != null }
            awaitText("${Severity.Error.label}: ${screen.model.form.value.error?.title}")
            assertEquals(PickerDialog.Clone, screen.model.dialog.value)
            onNodeWithText("Close").performClick()
            await { screen.model.dialog.value == null }
        }

    @Test
    fun createMakesARepositoryInTheChosenFolder() =
        appModelUiTest { app, repo ->
            val screen = show(app)
            val target = repo.sandbox.resolve("fresh")
            screen.desktop.folder = target

            press(screen, KeyAction.CreateRepository)
            awaitText("Folder for the new repository")
            onNodeWithText("Create").assertIsNotEnabled()
            onNodeWithText("Browse…").performClick()
            awaitText("Create")
            await { runCatching { onNodeWithText("Create").assertIsNotEnabled() }.isFailure }
            onNodeWithText("Create").performClick()

            await { app.workspaces.value.size == 1 }
            assertTrue(Files.isDirectory(target.resolve(".git")))
        }

    @Test
    fun shortcutsAreOffWhileTypingExceptTheOnesWithAModifier() =
        appModelUiTest { app, repo ->
            app.remember(repo.folder("alpha"))
            val screen = show(app)
            awaitText("Recent (1)")

            onNodeWithText("Search repositories").performClick()
            await { screen.keys.typing }

            runOnIdle { assertFalse(screen.keys.dispatch(Shortcut(Keys.ENTER))) }
            assertEquals(0, app.workspaces.value.size)
            assertFalse(runOnIdle { screen.keys.dispatch(KeyAction.Dismiss.shortcut) }, "the only window stays open")
        }
}
