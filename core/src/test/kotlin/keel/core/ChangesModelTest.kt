package keel.core

import keel.core.testing.workspaceTest
import keel.git.ChangeArea
import keel.git.DiffTarget
import keel.git.FileChange
import keel.git.testing.TempRepo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChangesModelTest {
    /** One committed file changed in the tree, one change staged, one file untracked. */
    private fun TempRepo.mixedChanges() {
        commit("first", "a.txt" to "one\n", "b.txt" to "one\n")
        write("a.txt", "two\n")
        write("b.txt", "two\n")
        git("add", "b.txt")
        write("c.txt", "new\n")
    }

    /** Leaves a.txt conflicted in the middle of a merge. */
    private fun TempRepo.conflict() {
        commit("first", "a.txt" to "one\n")
        git("switch", "--create", "topic")
        commit("theirs", "a.txt" to "theirs\n")
        git("switch", TempRepo.DEFAULT_BRANCH)
        commit("ours", "a.txt" to "ours\n")
        runCatching { git("merge", "topic") }
    }

    private fun ChangesModel.row(
        path: String,
        area: ChangeArea,
    ): FileChange = visible().first { it.path == path && it.area == area }

    private fun TempRepo.staged(): List<String> =
        git("diff", "--cached", "--name-only").lines().filter { it.isNotBlank() }

    @Test
    fun loadListsTheChangesAndShowsTheFirstOnesDiff() =
        workspaceTest { workspace, repo ->
            repo.mixedChanges()
            val model = ChangesModel(workspace)
            assertIs<Loadable.Loading>(model.status.value)

            model.load().join()

            assertEquals(setOf("a.txt", "b.txt", "c.txt"), model.visible().map { it.path }.toSet())
            val first = model.visible().first()
            assertEquals(first, model.selected.value)
            assertNotNull(model.diff.target.value)
            assertEquals(
                TempRepo.USER_EMAIL,
                model.commit.identity.value
                    ?.email,
            )
        }

    @Test
    fun aCleanTreeHasNothingToShow() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val model = ChangesModel(workspace)

            model.load().join()

            assertEquals(
                true,
                model.status.value.valueOrNull
                    ?.clean,
            )
            assertTrue(model.visible().isEmpty())
            assertNull(model.selected.value)
            assertNull(model.diff.target.value)
        }

    @Test
    fun aBrokenRepositoryIsAFailedStatus() =
        workspaceTest { workspace, repo ->
            repo.root
                .resolve(".git")
                .toFile()
                .deleteRecursively()
            val model = ChangesModel(workspace)

            model.load().join()

            assertIs<Loadable.Failed>(model.status.value)
            assertTrue(model.visible().isEmpty())
        }

    @Test
    fun filtersByAreaAndByPath() =
        workspaceTest { workspace, repo ->
            repo.mixedChanges()
            val model = ChangesModel(workspace)
            model.load().join()

            model.setFilter(ChangeFilter.Staged)
            assertEquals(listOf("b.txt"), model.visible().map { it.path })
            model.setFilter(ChangeFilter.Unstaged)
            assertEquals(setOf("a.txt", "c.txt"), model.visible().map { it.path }.toSet())
            model.setFilter(ChangeFilter.Conflicted)
            assertTrue(model.visible().isEmpty())

            model.setFilter(ChangeFilter.All)
            model.setQuery("C.T")
            assertEquals(listOf("c.txt"), model.visible().map { it.path })
        }

    @Test
    fun aSelectionTheFilterHidesMovesToAListedRow() =
        workspaceTest { workspace, repo ->
            repo.mixedChanges()
            val model = ChangesModel(workspace)
            model.load().join()
            model.select(model.row("a.txt", ChangeArea.Unstaged)).join()

            model.setFilter(ChangeFilter.Staged)

            assertEquals(model.row("b.txt", ChangeArea.Staged), model.selected.value)
            model.setFilter(ChangeFilter.Conflicted)
            assertNull(model.selected.value)
        }

    @Test
    fun selectingARowShowsTheMatchingDiff() =
        workspaceTest { workspace, repo ->
            repo.mixedChanges()
            val model = ChangesModel(workspace)
            model.load().join()

            model.select(model.row("a.txt", ChangeArea.Unstaged)).join()
            assertEquals(DiffTarget.Worktree("a.txt"), model.diff.target.value)
            model.select(model.row("b.txt", ChangeArea.Staged)).join()
            assertEquals(DiffTarget.Index("b.txt"), model.diff.target.value)
            model.select(model.row("c.txt", ChangeArea.Untracked)).join()
            assertEquals(DiffTarget.Untracked("c.txt"), model.diff.target.value)
            model.select(null).join()
            assertNull(model.diff.target.value)
        }

    @Test
    fun movesThroughTheListAndStopsAtItsEnds() =
        workspaceTest { workspace, repo ->
            repo.mixedChanges()
            val model = ChangesModel(workspace)
            model.load().join()
            val rows = model.visible()
            assertEquals(rows.first(), model.selected.value)

            assertFalse(model.previous())
            assertTrue(model.next())
            assertEquals(rows[1], model.selected.value)
            assertTrue(model.next())
            assertFalse(model.next())
            assertEquals(rows.last(), model.selected.value)
            assertTrue(model.previous())
            assertEquals(rows[1], model.selected.value)
        }

    @Test
    fun stagingTheSelectedFileKeepsTheSelectionOnIt() =
        workspaceTest { workspace, repo ->
            repo.mixedChanges()
            val model = ChangesModel(workspace)
            model.load().join()
            model.select(model.row("a.txt", ChangeArea.Unstaged)).join()

            assertNotNull(model.stageSelected()).join()
            model.load().join()

            assertEquals(listOf("a.txt", "b.txt"), repo.staged())
            assertEquals(model.row("a.txt", ChangeArea.Staged), model.selected.value)
            assertEquals(DiffTarget.Index("a.txt"), model.diff.target.value)
            assertNull(model.stageSelected())
        }

    @Test
    fun unstagingMovesTheFileBack() =
        workspaceTest { workspace, repo ->
            repo.mixedChanges()
            val model = ChangesModel(workspace)
            model.load().join()
            model.select(model.row("b.txt", ChangeArea.Staged)).join()

            assertNotNull(model.unstageSelected()).join()
            model.load().join()

            assertTrue(repo.staged().isEmpty())
            assertEquals(model.row("b.txt", ChangeArea.Unstaged), model.selected.value)
            assertNull(model.unstageSelected())
        }

    @Test
    fun stagesAndUnstagesEverything() =
        workspaceTest { workspace, repo ->
            repo.mixedChanges()
            val model = ChangesModel(workspace)
            model.load().join()

            model.stageAll().join()
            assertEquals(listOf("a.txt", "b.txt", "c.txt"), repo.staged())

            assertNotNull(model.unstageAll()).join()
            assertTrue(repo.staged().isEmpty())
            assertNull(model.unstageAll())
        }

    @Test
    fun stageAllNeverMarksAConflictAsResolved() =
        workspaceTest { workspace, repo ->
            repo.conflict()
            repo.write("new.txt", "new\n")
            val model = ChangesModel(workspace)
            model.load().join()
            val conflicted = model.row("a.txt", ChangeArea.Conflicted)
            assertFalse(model.canStage(conflicted))
            assertFalse(model.canDiscard(conflicted))
            assertNull(model.stage(listOf(conflicted)))

            model.stageAll().join()

            val status = assertNotNull(workspace.status.value.valueOrNull)
            assertTrue(status.hasConflicts)
            assertEquals(listOf("new.txt"), status.inArea(ChangeArea.Staged).map { it.path })
            model.setFilter(ChangeFilter.Conflicted)
            assertEquals(listOf("a.txt"), model.visible().map { it.path })
        }

    @Test
    fun discardingAFileIsConfirmedFirst() =
        workspaceTest { workspace, repo ->
            repo.mixedChanges()
            val model = ChangesModel(workspace)
            model.load().join()
            model.select(model.row("a.txt", ChangeArea.Unstaged)).join()

            model.askDiscardSelected()
            val asked = assertIs<ChangesDialog.DiscardFiles>(model.dialog.value)
            assertEquals(listOf("a.txt"), asked.changes.map { it.path })
            assertEquals("two\n", repo.read("a.txt"))

            model.dismissDialog()
            assertNull(model.dialog.value)
            assertNull(model.confirmDiscard())
            assertEquals("two\n", repo.read("a.txt"))

            model.askDiscardSelected()
            assertNotNull(model.confirmDiscard()).join()
            assertEquals("one\n", repo.read("a.txt"))
            assertNull(model.dialog.value)
        }

    @Test
    fun discardingAnUntrackedFileDeletesItAndSelectsItsNeighbour() =
        workspaceTest { workspace, repo ->
            repo.mixedChanges()
            val model = ChangesModel(workspace)
            model.load().join()
            val untracked = model.row("c.txt", ChangeArea.Untracked)
            model.select(untracked).join()
            val index = model.visible().indexOf(untracked)

            model.askDiscard(listOf(untracked))
            assertNotNull(model.confirmDiscard()).join()
            model.load().join()

            assertFalse(
                repo.root
                    .resolve("c.txt")
                    .toFile()
                    .exists(),
            )
            val rows = model.visible()
            assertEquals(rows[index.coerceAtMost(rows.lastIndex)], model.selected.value)
        }

    @Test
    fun aStagedChangeIsNotOfferedForDiscard() =
        workspaceTest { workspace, repo ->
            repo.mixedChanges()
            val model = ChangesModel(workspace)
            model.load().join()

            model.askDiscard(listOf(model.row("b.txt", ChangeArea.Staged)))

            assertNull(model.dialog.value)
        }

    @Test
    fun discardingTheSelectedHunkIsConfirmedFirst() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.write("a.txt", "two\n")
            val model = ChangesModel(workspace)
            model.load().join()

            model.askDiscardSelection()
            assertEquals(ChangesDialog.DiscardSelection, model.dialog.value)
            assertEquals("two\n", repo.read("a.txt"))

            assertNotNull(model.confirmDiscard()).join()
            assertEquals("one\n", repo.read("a.txt"))
        }

    @Test
    fun theEmptyStateShortcutsLeadToHistoryAndPull() =
        workspaceTest { workspace, _ ->
            var pulled = 0
            val wired = ChangesModel(workspace, onPull = { pulled++ })
            wired.pull()
            assertEquals(1, pulled)
            assertEquals(Destination.Changes, workspace.destination.value)

            val plain = ChangesModel(workspace)
            plain.pull()
            assertEquals(Destination.Remotes, workspace.destination.value)
            plain.openHistory()
            assertEquals(Destination.History(), workspace.destination.value)
            plain.openResolver()
            assertEquals(Destination.Operation(), workspace.destination.value)
            plain.blame("a.txt")
            assertEquals(Destination.Blame("a.txt"), workspace.destination.value)
        }

    @Test
    fun commandsExplainWhyTheyAreUnavailable() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val model = ChangesModel(workspace)
            model.load().join()
            val commands = changesCommands(model).associateBy { it.id }

            listOf("changes.stageAll", "changes.unstageAll", "changes.stage", "changes.unstage", "changes.discard")
                .forEach { id ->
                    val availability = commands.getValue(id).availability()
                    assertFalse(availability.enabled, id)
                    assertFalse(availability.reason.isNullOrBlank(), id)
                }
            assertEquals(CommitModel.EMPTY_SUBJECT, commands.getValue("commit.commit").availability().reason)
            assertTrue(commands.getValue("commit.amend").availability().enabled)
        }

    @Test
    fun commandsActOnTheSelectedFile() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.write("a.txt", "two\n")
            val model = ChangesModel(workspace)
            model.load().join()
            val commands = changesCommands(model).associateBy { it.id }
            val stage = commands.getValue("changes.stage")
            assertTrue(stage.availability().enabled)
            assertEquals("a.txt", stage.context())
            assertEquals(KeyAction.Stage, stage.action)

            commands.getValue("changes.discard").run()
            assertIs<ChangesDialog.DiscardFiles>(model.dialog.value)
            model.dismissDialog()

            stage.run()
            // Starts the staging, which takes the workspace's lock; the next attempt then queues behind it.
            testScheduler.runCurrent()
            workspace.attempt(Task("wait for staging")) {}
            assertEquals(listOf("a.txt"), repo.staged())
        }

    @Test
    fun theCommitCommandShowsTheComposer() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val model = ChangesModel(workspace)
            model.load().join()
            workspace.navigate(Destination.History())

            changesCommands(model).first { it.id == "commit.commit" }.run()

            assertEquals(Destination.Changes, workspace.destination.value)
            assertEquals(
                CommitModel.EMPTY_SUBJECT,
                model.commit.error.value
                    ?.title,
            )
        }
}
