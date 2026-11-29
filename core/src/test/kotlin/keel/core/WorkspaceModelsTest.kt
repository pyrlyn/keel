package keel.core

import keel.core.testing.REPOSITORY_TEST_TIMEOUT
import keel.core.testing.testApp
import keel.git.OperationKind
import keel.git.testing.TempRepo
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorkspaceModelsTest {
    private fun modelsTest(block: suspend TestScope.(models: WorkspaceModels, repo: TempRepo) -> Unit) =
        runTest(timeout = REPOSITORY_TEST_TIMEOUT) {
            TempRepo.create().use { repo ->
                repo.commit("first", "a.txt" to "one\n")
                val app = testApp(backgroundScope, repo)
                val workspace = Workspace(repo.repository, app.context, backgroundScope)
                workspace.refresh()
                block(WorkspaceModels(app, workspace, PickerModel(app)), repo)
            }
        }

    @Test
    fun everyScreenContributesCommandsAndNoTwoShareAnId() =
        modelsTest { models, _ ->
            val ids = models.commands().map { it.id }

            assertEquals(ids.distinct(), ids)
            val expected =
                listOf(
                    "show.changes",
                    "show.settings",
                    "view.refresh",
                    "changes.stageAll",
                    "sync.fetch",
                    "branches.create",
                    "operation.merge",
                    "stash.create",
                    "history.filters",
                    "tags.create",
                    "repository.open",
                )
            assertEquals(emptyList(), expected - ids.toSet())
        }

    @Test
    fun noShortcutThatWorksEverywhereIsBoundToTwoCommands() =
        modelsTest { models, _ ->
            val bound = models.commands().mapNotNull { it.action }.filter { it.context == KeyContext.Global }

            assertEquals(bound.distinct(), bound)
        }

    @Test
    fun aNavigationShortcutChangesTheDestination() =
        modelsTest { models, _ ->
            assertTrue(models.run(KeyAction.ShowHistory))
            assertEquals(Destination.History(), models.workspace.destination.value)

            assertTrue(models.run(KeyAction.OpenSettings))
            assertEquals(Destination.Settings, models.workspace.destination.value)
        }

    @Test
    fun aShortcutNobodyOffersIsLeftForAnotherHandler() =
        modelsTest { models, _ ->
            assertFalse(models.run(KeyAction.Find))
        }

    @Test
    fun thePaletteShortcutOpensThePaletteWithACleanQuery() =
        modelsTest { models, _ ->
            models.palette.setQuery("stale")

            assertTrue(models.run(KeyAction.CommandPalette))

            assertEquals(Overlay.Palette, models.overlay.value)
            assertEquals("", models.palette.query.value)
            models.closeOverlay()
            assertNull(models.overlay.value)
        }

    @Test
    fun theBranchSwitcherListsBranchesReadWhenItOpens() =
        modelsTest { models, repo ->
            repo.git("branch", "feature/login")

            models.open(Overlay.BranchSwitcher).join()

            assertEquals(Overlay.BranchSwitcher, models.overlay.value)
            val titles =
                models.switcher.items.value
                    .map { it.command.title }
            assertEquals(setOf("Switch to main", "Switch to feature/login"), titles.toSet())
        }

    @Test
    fun whatWasTypedWhileBranchesLoadedIsKept() =
        modelsTest { models, repo ->
            repo.git("branch", "feature/login")

            val opening = models.open(Overlay.Palette)
            models.palette.setQuery("login")
            opening.join()

            assertEquals("login", models.palette.query.value)
            assertTrue(
                models.palette.items.value
                    .any { it.command.title == "Switch to feature/login" },
            )
        }

    @Test
    fun aCommandThatCannotRunSaysWhyInsteadOfDoingNothing() =
        modelsTest { models, _ ->
            // Nothing is modified, so there is nothing to stash.
            assertFalse(models.stash.createAvailability().enabled)

            assertTrue(models.run(KeyAction.CreateStash))

            val notice =
                models.workspace.notifier.history.value
                    .first()
            assertEquals("Create stash is not available", notice.title)
            assertEquals(models.stash.createAvailability().reason, notice.message)
            assertNull(models.stash.dialog.value)
        }

    @Test
    fun escapeClosesTheActivityListBeforeItDismissesANotification() =
        modelsTest { models, _ ->
            val notifier = models.workspace.notifier
            notifier.warning("Push was rejected")
            models.toggleActivity()

            assertTrue(models.run(KeyAction.Dismiss))
            assertFalse(models.activityOpen.value)
            assertEquals(1, notifier.toasts.value.size)

            assertTrue(models.run(KeyAction.Dismiss))
            assertTrue(notifier.toasts.value.isEmpty())

            assertFalse(models.run(KeyAction.Dismiss))
        }

    @Test
    fun theActivityShortcutOpensAndClosesTheList() =
        modelsTest { models, _ ->
            models.run(KeyAction.ActivityHistory)
            assertTrue(models.activityOpen.value)

            models.run(KeyAction.ActivityHistory)
            assertFalse(models.activityOpen.value)
        }

    @Test
    fun commandsRunFromThePaletteAreRememberedNewestFirstWithoutRepeats() =
        modelsTest { models, _ ->
            val session = models.app.context.session

            listOf("Show History", "Show Branches", "Show History").forEach { title ->
                models.palette.setQuery(title)
                models.palette.invoke()
            }

            assertEquals(listOf("show.history", "show.branches"), session.current.recentCommands)
        }

    @Test
    fun onlySoManyRecentCommandsAreKept() =
        modelsTest { models, _ ->
            val titles = models.commands().filter { it.id.startsWith("show.") }.map { it.title }
            val session = models.app.context.session
            session.update { it.copy(recentCommands = List(PaletteModel.MAX_RECENT_COMMANDS) { "old.$it" }) }

            models.palette.setQuery(titles.first())
            models.palette.invoke()

            assertEquals(PaletteModel.MAX_RECENT_COMMANDS, session.current.recentCommands.size)
            assertEquals("show.changes", session.current.recentCommands.first())
        }

    @Test
    fun aBlameDestinationPointsTheBlameModelAtItsFile() =
        modelsTest { models, _ ->
            models.show(Destination.Blame("a.txt", "HEAD"))

            assertEquals(
                BlameTarget("a.txt", "HEAD"),
                models.blame.target.value,
            )
        }

    @Test
    fun anOperationDestinationFillsTheSetupForm() =
        modelsTest { models, repo ->
            repo.git("branch", "feature/login")

            models.show(Destination.Operation(OperationKind.Rebase, "feature/login"))

            val form =
                models.operation.form.state.value
            assertEquals(OperationKind.Rebase, form.kind)
            assertEquals("feature/login", form.ref)
        }

    @Test
    fun aHistoryDestinationSelectsItsCommit() =
        modelsTest { models, repo ->
            val head = repo.head()

            models.show(Destination.History(commit = head))
            models.history.load().join()

            assertEquals(head, models.history.selectedCommit?.hash)
        }
}
