package keel.ui

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.waitUntilDoesNotExist
import keel.core.AppModel
import keel.core.Destination
import keel.core.KeyAction
import keel.core.Overlay
import keel.core.PickerModel
import keel.core.SettingsModel
import keel.core.SettingsSection
import keel.core.Severity
import keel.core.Workspace
import keel.core.WorkspaceModels
import keel.git.testing.TempRepo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class WindowsTest {
    private class Window(
        val models: WorkspaceModels,
        val keys: KeyDispatcher,
    ) {
        fun press(action: KeyAction): Boolean = keys.dispatch(action.shortcut)
    }

    /** A workspace window over [repo], shown the way the application shows it. */
    private fun ComposeUiTest.show(
        app: AppModel,
        repo: TempRepo,
        active: Boolean = true,
    ): Window {
        repo.commit("first", "a.txt" to "one\n")
        val models = WorkspaceModels(app, Workspace(repo.repository, app.context), PickerModel(app))
        val keys = KeyDispatcher()
        setKeelContent(keys) { WorkspaceContent(models, active = active) }
        models.workspace.refreshAsync()
        await { models.workspace.status.value.valueOrNull != null }
        return Window(models, keys)
    }

    private fun ComposeUiTest.awaitGone(text: String) =
        waitUntilDoesNotExist(hasText(text, substring = true), UI_WAIT.inWholeMilliseconds)

    @Test
    fun theDestinationDecidesWhichScreenIsShown() =
        appModelUiTest { app, repo ->
            val window = show(app, repo)

            runOnIdle { window.models.workspace.navigate(Destination.Settings) }
            awaitText(SettingsSection.Identity.label)

            runOnIdle { window.models.workspace.navigate(Destination.Changes) }
            awaitGone(SettingsSection.Identity.label)
        }

    @Test
    fun aShortcutThatWorksEverywhereReachesItsCommand() =
        appModelUiTest { app, repo ->
            val window = show(app, repo)

            assertTrue(runOnIdle { window.press(KeyAction.OpenSettings) })

            awaitText(SettingsSection.Identity.label)
            assertEquals(Destination.Settings, window.models.workspace.destination.value)
        }

    @Test
    fun thePaletteOpensOverTheScreenAndTakesTheKeyboard() =
        appModelUiTest { app, repo ->
            val window = show(app, repo)

            runOnIdle { window.press(KeyAction.CommandPalette) }

            awaitText(PALETTE_HINT)
            // While it is open the window's shortcuts are off: the palette owns the keys.
            assertEquals(false, runOnIdle { window.press(KeyAction.ShowHistory) })
            runOnIdle { window.models.closeOverlay() }
            awaitGone(PALETTE_HINT)
        }

    @Test
    fun theBranchSwitcherListsTheBranches() =
        appModelUiTest { app, repo ->
            val window = show(app, repo)
            repo.git("branch", "feature/login")

            runOnIdle { window.press(KeyAction.BranchSwitcher) }

            awaitText(SWITCHER_HINT)
            awaitText("Switch to feature/login")
            assertEquals(Overlay.BranchSwitcher, window.models.overlay.value)
        }

    @Test
    fun aDialogIsShownOnWhicheverScreenAskedForIt() =
        appModelUiTest { app, repo ->
            val window = show(app, repo)
            repo.write("a.txt", "changed\n")
            window.models.workspace.refreshAsync()
            await {
                window.models.stash
                    .createAvailability()
                    .enabled
            }
            runOnIdle { window.models.workspace.navigate(Destination.Settings) }

            runOnIdle { window.press(KeyAction.CreateStash) }

            awaitText("Stash changes")
        }

    @Test
    fun theActivityListOpensBesideTheScreenAndEscapeClosesIt() =
        appModelUiTest { app, repo ->
            val window = show(app, repo)

            runOnIdle { window.press(KeyAction.ActivityHistory) }
            awaitText(NO_ACTIVITY)

            runOnIdle { window.press(KeyAction.Dismiss) }
            awaitGone(NO_ACTIVITY)
        }

    @Test
    fun notificationsAreShownInTheWindowThatHasTheFocus() =
        appModelUiTest { app, repo ->
            val window = show(app, repo)
            val notifier = window.models.workspace.notifier

            runOnIdle { notifier.warning("Push was rejected") }

            awaitText("${Severity.Warning.label}: Push was rejected")
            runOnIdle { window.press(KeyAction.Dismiss) }
            awaitGone("Push was rejected")
        }

    @Test
    fun aWindowInTheBackgroundKeepsNotificationsToItsActivityList() =
        appModelUiTest { app, repo ->
            val window = show(app, repo, active = false)
            val notifier = window.models.workspace.notifier

            runOnIdle { notifier.warning("Push was rejected") }
            waitForIdle()

            onNodeWithText("Push was rejected", substring = true).assertDoesNotExist()
            runOnIdle { window.models.toggleActivity() }
            awaitText("Push was rejected", substring = true)
        }

    @Test
    fun thePickerWindowReachesSettingsAndComesBack() =
        appModelUiTest { app, _ ->
            val keys = KeyDispatcher()
            setKeelContent(keys) { PickerContent(PickerModel(app), SettingsModel(app, null)) }
            awaitText(KeyAction.CloneRepository.title, substring = true)

            runOnIdle { keys.dispatch(KeyAction.OpenSettings.shortcut) }
            awaitText(BACK_TO_REPOSITORIES)
            awaitText(SettingsSection.Appearance.label)

            onNode(hasContentDescription(BACK_TO_REPOSITORIES).or(hasText(BACK_TO_REPOSITORIES))).performClick()
            awaitGone(BACK_TO_REPOSITORIES)
            assertNull(app.workspaces.value.firstOrNull())
        }
}
