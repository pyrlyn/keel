package keel.core

import keel.core.testing.workspaceTest
import keel.git.DiffTarget
import keel.git.GitErrorKind
import keel.git.Stash
import keel.git.StashRequest
import keel.git.testing.TempRepo
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StashModelTest {
    private fun TempRepo.stashCount(): Int = git("stash", "list").lines().count { it.isNotBlank() }

    /** Stashes a change to a.txt under [message], leaving the tree clean. */
    private fun TempRepo.stash(
        message: String,
        text: String = "$message\n",
    ) {
        write("a.txt", text)
        git("stash", "push", "--message", message)
    }

    private fun StashModel.list(): List<Stash> = stashes.value.valueOrNull.orEmpty()

    private suspend fun loaded(workspace: Workspace): StashModel = StashModel(workspace).also { it.load().join() }

    @Test
    fun listsTheStashesAndPreviewsTheNewest() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stash("older")
            repo.stash("newer")
            val model = StashModel(workspace)
            assertIs<Loadable.Loading>(model.stashes.value)

            model.load().join()

            assertEquals(listOf("newer", "older"), model.list().map { it.message })
            val selected = assertNotNull(model.selected.value)
            assertEquals("stash@{0}", selected.ref)
            assertEquals(TempRepo.DEFAULT_BRANCH, selected.branch)
            assertEquals("stash@{0}: newer", selected.label)
            assertEquals(
                listOf("a.txt"),
                model.files.value.valueOrNull
                    ?.map { it.path },
            )
            assertEquals(DiffTarget.Stash("stash@{0}"), model.diff.target.value)
            assertIs<DiffState.Loaded>(model.diff.state.value)
        }

    @Test
    fun withNoStashesCreateIsOfferedOnlyForADirtyTree() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val model = loaded(workspace)

            assertEquals(Loadable.Ready(emptyList()), model.stashes.value)
            assertNull(model.selected.value)
            assertEquals(StashModel.NOTHING_TO_STASH, model.createAvailability().reason)
            model.askCreate()
            assertNull(model.dialog.value)

            repo.write("a.txt", "two\n")
            workspace.refresh()
            assertTrue(model.createAvailability().enabled)
            model.askCreate()
            assertEquals(StashDialog.Create, model.dialog.value)
            model.dismissDialog()
            assertNull(model.dialog.value)
        }

    @Test
    fun createsAStashWithItsMessageAndUntrackedFiles() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.write("a.txt", "two\n")
            repo.write("new.txt", "new\n")
            val model = loaded(workspace)
            model.askCreate()

            assertNotNull(model.create(StashRequest("work in progress", includeUntracked = true))).join()
            model.load().join()

            assertNull(model.dialog.value)
            assertEquals("", repo.git("status", "--porcelain").trim())
            assertEquals(listOf("work in progress"), model.list().map { it.message })
            assertEquals(
                setOf("a.txt", "new.txt"),
                model.files.value.valueOrNull
                    ?.map { it.path }
                    ?.toSet(),
            )
            assertEquals(
                "Stashed your changes",
                workspace.notifier.history.value
                    .single()
                    .title,
            )
        }

    @Test
    fun stashingIgnoredFilesIsConfirmedFirst() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n", ".gitignore" to "build/\n")
            repo.write("a.txt", "two\n")
            repo.write("build/out.bin", "output\n")
            val model = loaded(workspace)
            val request = StashRequest("everything", includeIgnored = true)

            assertNull(model.create(request))
            assertEquals(StashDialog.ConfirmIgnored(request), model.dialog.value)
            assertEquals(0, repo.stashCount())

            assertNotNull(model.confirm()).join()

            assertNull(model.dialog.value)
            assertEquals(1, repo.stashCount())
            assertFalse(Files.exists(repo.root.resolve("build/out.bin")))
        }

    @Test
    fun applyRestoresTheChangesAndKeepsTheStash() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stash("kept")
            val model = loaded(workspace)

            model.apply(model.list().single()).join()

            assertEquals("kept\n", repo.read("a.txt"))
            assertEquals(1, repo.stashCount())
            assertNull(model.conflictNote())
            assertEquals(
                "Applied stash@{0}",
                workspace.notifier.history.value
                    .single()
                    .title,
            )
        }

    @Test
    fun popIsConfirmedAndRemovesTheStash() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stash("popped")
            val model = loaded(workspace)
            val stash = model.list().single()

            model.askPop(stash)
            assertEquals(StashDialog.Pop(stash), model.dialog.value)
            assertEquals("one\n", repo.read("a.txt"))

            assertNotNull(model.confirm()).join()
            model.load().join()

            assertEquals("popped\n", repo.read("a.txt"))
            assertTrue(model.list().isEmpty())
            assertNull(model.selected.value)
            assertNull(model.diff.target.value)
        }

    @Test
    fun dropIsConfirmedAndCanBeCancelled() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stash("older")
            repo.stash("newer")
            val model = loaded(workspace)
            val newest = model.list().first()

            model.askDrop(newest)
            assertEquals(StashDialog.Drop(newest), model.dialog.value)
            model.dismissDialog()
            assertNull(model.confirm())
            assertEquals(2, repo.stashCount())

            model.askDrop(newest)
            assertNotNull(model.confirm()).join()
            model.load().join()

            assertEquals(listOf("older"), model.list().map { it.message })
            assertEquals("older", model.selected.value?.message)
            assertEquals("one\n", repo.read("a.txt"))
        }

    @Test
    fun createsABranchFromAStash() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stash("for a branch")
            val model = loaded(workspace)
            val stash = model.list().single()

            model.askBranch(stash)
            assertEquals(StashDialog.Branch(stash), model.dialog.value)
            assertNull(model.confirm())
            assertNotNull(model.branchProblem(" "))
            assertNotNull(model.branchProblem("no spaces allowed"))
            assertNull(model.branchProblem("from-stash"))

            model.branch(stash, " from-stash ").join()

            assertNull(model.dialog.value)
            assertEquals("from-stash", repo.git("branch", "--show-current").trim())
            assertEquals("for a branch\n", repo.read("a.txt"))
            assertEquals(0, repo.stashCount())
        }

    @Test
    fun aConflictingApplyHandsOffToTheResolver() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stash("stashed")
            repo.commit("moved on", "a.txt" to "committed\n")
            val model = loaded(workspace)
            assertNull(model.conflictNote())

            model.apply(model.list().single()).join()

            assertEquals("Applying stash@{0} left conflicts.", model.conflictNote())
            assertEquals(1, repo.stashCount())
            val notice =
                workspace.notifier.history.value
                    .single()
            assertEquals(Severity.Error, notice.severity)
            assertTrue(notice.actions.any { it.label == Workspace.OPEN_RESOLVER })

            model.openResolver()
            assertEquals(Destination.Operation(), workspace.destination.value)

            // Another window of the same repository knows the conflicts, but not which stash caused them.
            assertEquals(StashModel.CONFLICTS_IN_TREE, loaded(workspace).conflictNote())
            assertEquals(StashModel.CONFLICTS_BLOCK_STASH, model.createAvailability().reason)
        }

    @Test
    fun applyingOntoLocalChangesOffersToStashOrCommitFirst() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stash("stashed")
            repo.write("a.txt", "in the way\n")
            val model = loaded(workspace)

            model.apply(model.list().single()).join()

            assertEquals("in the way\n", repo.read("a.txt"))
            val notice =
                workspace.notifier.history.value
                    .single()
            assertEquals(Severity.Error, notice.severity)
            assertTrue(notice.title.startsWith("Apply stash@{0} failed"))
            assertNull(model.conflictNote())

            notice.actions.first { it.label == StashModel.STASH_FIRST }.run()
            assertEquals(StashDialog.Create, model.dialog.value)
            workspace.navigate(Destination.Stash)
            notice.actions.first { it.label == StashModel.COMMIT_FIRST }.run()
            assertEquals(Destination.Changes, workspace.destination.value)
        }

    @Test
    fun movesThroughTheListAndStopsAtItsEnds() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stash("older")
            repo.stash("newer")
            val model = loaded(workspace)

            assertFalse(model.previous())
            assertTrue(model.next())
            assertEquals("older", model.selected.value?.message)
            assertFalse(model.next())
            assertTrue(model.previous())
            assertEquals("newer", model.selected.value?.message)
        }

    @Test
    fun theSelectionFollowsItsStashWhenIndexesShift() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stash("older")
            val model = loaded(workspace)
            val hash = assertNotNull(model.selected.value).hash

            repo.stash("newer")
            model.load().join()

            val selected = assertNotNull(model.selected.value)
            assertEquals(hash, selected.hash)
            assertEquals("stash@{1}", selected.ref)
            assertEquals(DiffTarget.Stash("stash@{1}"), model.diff.target.value)

            model.select(null).join()
            assertNull(model.selected.value)
            assertEquals(Loadable.Ready(emptyList()), model.files.value)
        }

    @Test
    fun aFailedReloadKeepsTheListAndAFailedFirstLoadIsAnError() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stash("kept on screen")
            val model = loaded(workspace)
            Files.move(repo.root.resolve(".git"), repo.root.resolve("git-away"))

            model.load().join()

            assertEquals(listOf("kept on screen"), model.list().map { it.message })
            val notice =
                workspace.notifier.history.value
                    .single()
            assertEquals(Severity.Error, notice.severity)

            val fresh = loaded(workspace)
            val failed = assertIs<Loadable.Failed>(fresh.stashes.value)
            assertEquals(GitErrorKind.NotARepository, failed.error.kind)
        }

    @Test
    fun commandsNeedSomethingToActOn() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val model = loaded(workspace)
            val commands = stashCommands(model).associateBy { it.id }

            assertEquals(StashModel.NOTHING_TO_STASH, commands.getValue("stash.create").availability().reason)
            assertEquals(KeyAction.CreateStash, commands.getValue("stash.create").action)
            listOf("stash.apply", "stash.pop", "stash.drop").forEach { id ->
                assertFalse(commands.getValue(id).availability().enabled, id)
                assertNull(commands.getValue(id).context(), id)
            }

            repo.stash("selected")
            repo.write("a.txt", "dirty\n")
            workspace.refresh()
            model.load().join()

            commands.getValue("stash.create").run()
            assertEquals(StashDialog.Create, model.dialog.value)
            assertEquals("stash@{0}: selected", commands.getValue("stash.drop").context())
            commands.getValue("stash.drop").run()
            assertIs<StashDialog.Drop>(model.dialog.value)
            commands.getValue("stash.pop").run()
            assertIs<StashDialog.Pop>(model.dialog.value)
            model.dismissDialog()
            assertTrue(commands.getValue("stash.apply").availability().enabled)
        }
}
