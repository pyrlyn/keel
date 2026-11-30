package keel.core

import keel.core.testing.workspaceTest
import keel.git.Branch
import keel.git.OperationKind
import keel.git.testing.TempRepo
import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BranchesModelTest {
    @Test
    fun loadGroupsCurrentLocalAndRemoteBranches() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.git("branch", "feature")
            repo.addBareRemote()
            repo.git("push", "--set-upstream", "origin", "main")
            val model = BranchesModel(workspace)
            assertIs<Loadable.Loading>(model.branches.value)

            model.load().join()

            val groups = model.groups.value
            assertEquals("main", groups.current?.name)
            assertEquals(listOf("feature"), groups.local.map { it.name })
            assertEquals(listOf("origin/main"), groups.remote.map { it.name })
            assertEquals("main", model.selected.value?.name)
            assertEquals("origin/main", groups.current?.upstream)
            assertEquals("up to date", groups.current?.divergence)
        }

    @Test
    fun aRepositoryWithoutCommitsHasNoBranchesAndNoError() =
        workspaceTest { workspace, _ ->
            val model = BranchesModel(workspace)

            model.load().join()

            assertEquals(emptyList(), model.branches.value.valueOrNull)
            assertEquals(BranchGroups(), model.groups.value)
            assertNull(model.refreshError.value)
        }

    @Test
    fun searchAndFiltersNarrowTheList() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.git("branch", "merged-topic")
            repo.git("checkout", "-b", "open-topic")
            repo.commit("more", "b.txt" to "two\n")
            repo.git("checkout", "main")
            repo.addBareRemote()
            repo.git("push", "origin", "main")
            val model = BranchesModel(workspace) { Instant.parse(LONG_AFTER) }
            model.load().join()

            model.setQuery("OPEN")
            assertEquals(
                listOf("open-topic"),
                model.groups.value.all
                    .map { it.name },
            )

            model.setQuery("")
            model.toggleFilter(BranchFilter.LocalOnly)
            assertTrue(
                model.groups.value.remote
                    .isEmpty(),
            )
            assertEquals(
                listOf("merged-topic", "open-topic"),
                model.groups.value.local
                    .map { it.name },
            )

            model.toggleFilter(BranchFilter.Merged)
            assertEquals(
                listOf("merged-topic"),
                model.groups.value.all
                    .map { it.name },
            )
            assertTrue(model.isMerged(model.branch("merged-topic")))
            assertFalse(model.isMerged(model.branch("open-topic")))

            model.toggleFilter(BranchFilter.Merged)
            model.toggleFilter(BranchFilter.LocalOnly)
            model.toggleFilter(BranchFilter.Stale)
            assertEquals(setOf(BranchFilter.Stale), model.filters.value)
            assertEquals(4, model.groups.value.all.size)
        }

    @Test
    fun aBranchIsStaleOnlyAfterTheThreshold() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val model = BranchesModel(workspace) { Instant.parse(SOON_AFTER) }
            model.load().join()

            assertFalse(model.isStale(model.branch("main")))
            model.toggleFilter(BranchFilter.Stale)
            assertTrue(
                model.groups.value.all
                    .isEmpty(),
            )
            // The selection does not depend on the filters: the detail pane keeps its branch.
            assertEquals("main", model.selected.value?.name)
        }

    @Test
    fun aFailedRefreshKeepsTheListAndAFailedFirstLoadShowsTheError() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val model = BranchesModel(workspace)
            model.load().join()
            Files.move(repo.root.resolve(".git"), repo.root.resolve("git-moved-away"))

            model.load().join()

            assertNotNull(model.refreshError.value)
            assertEquals(
                listOf("main"),
                model.branches.value.valueOrNull
                    ?.map { it.name },
            )

            val fresh = BranchesModel(workspace)
            fresh.load().join()
            assertIs<Loadable.Failed>(fresh.branches.value)
        }

    @Test
    fun checkoutSwitchesToALocalBranch() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.git("branch", "feature")
            val model = BranchesModel(workspace)
            model.load().join()

            model.checkout(model.branch("feature")).join()

            assertEquals("feature", repo.currentBranch())
            assertEquals("Switched to feature", workspace.lastNotice().title)
            assertNull(model.dialog.value)
        }

    @Test
    fun checkoutBlockedByLocalChangesOffersToStash() =
        workspaceTest { workspace, repo ->
            repo.diverging()
            repo.write("a.txt", "one\ntwo\nthree\nfour\nMINE\n")
            val model = BranchesModel(workspace)
            model.load().join()
            val feature = model.branch("feature")

            model.checkout(feature).join()

            assertEquals(BranchesDialog.DirtyCheckout(feature), model.dialog.value)
            assertEquals("main", repo.currentBranch())
            assertTrue(
                workspace.notifier.history.value
                    .none { it.severity == Severity.Error },
            )

            model.checkoutWithStash(feature, bring = false).join()

            assertNull(model.dialog.value)
            assertEquals("feature", repo.currentBranch())
            assertEquals("THEIRS\ntwo\nthree\nfour\nfive\n", repo.read("a.txt"))
            assertEquals(
                1,
                repo
                    .git("stash", "list")
                    .trim()
                    .lines()
                    .size,
            )
            assertEquals("Switched to feature; your changes are stashed", workspace.lastNotice().title)
        }

    @Test
    fun checkoutCanBringLocalChangesAlong() =
        workspaceTest { workspace, repo ->
            repo.diverging()
            repo.write("a.txt", "one\ntwo\nthree\nfour\nMINE\n")
            val model = BranchesModel(workspace)
            model.load().join()

            model.checkoutWithStash(model.branch("feature"), bring = true).join()

            assertEquals("feature", repo.currentBranch())
            assertEquals("THEIRS\ntwo\nthree\nfour\nMINE\n", repo.read("a.txt"))
            assertEquals("", repo.git("stash", "list").trim())
            assertEquals("Switched to feature with your changes", workspace.lastNotice().title)
        }

    @Test
    fun checkingOutARemoteBranchCreatesATrackingBranch() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.addBareRemote()
            repo.git("branch", "topic")
            repo.git("push", "origin", "topic")
            repo.git("branch", "-D", "topic")
            val model = BranchesModel(workspace)
            model.load().join()
            val remote = model.branch("origin/topic")

            model.checkout(remote).join()

            assertEquals(BranchesDialog.CheckoutRemote(remote), model.dialog.value)
            assertEquals("main", repo.currentBranch())

            model.checkoutTracking(remote, "topic").join()
            model.load().join()

            assertNull(model.dialog.value)
            assertEquals("topic", repo.currentBranch())
            assertEquals("origin/topic", model.branch("topic").upstream)
        }

    @Test
    fun createValidatesTheNameAndTheStartPoint() =
        workspaceTest { workspace, repo ->
            val first = repo.commit("first", "a.txt" to "one\n")
            repo.commit("second", "a.txt" to "two\n")
            val model = BranchesModel(workspace)
            model.load().join()

            assertNotNull(model.nameError("bad name"))
            assertEquals("A branch named \"main\" already exists.", model.nameError(" main "))
            assertNull(model.nameError("topic"))
            assertEquals("No commit found for \"nowhere\".", model.startPointError("nowhere"))
            assertNull(model.startPointError(""))
            assertNull(model.startPointError(first))

            model.askCreate()
            assertEquals(BranchesDialog.Create(), model.dialog.value)
            model.create(" topic ", first, checkout = false).join()

            assertNull(model.dialog.value)
            assertEquals("main", repo.currentBranch())
            assertEquals(first, repo.git("rev-parse", "topic").trim())
            assertEquals("Created branch topic", workspace.lastNotice().title)

            model.create("next").join()
            assertEquals("next", repo.currentBranch())
        }

    @Test
    fun renameCanMoveTheUpstreamToo() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val remote = repo.addBareRemote()
            repo.git("branch", "feature")
            repo.git("branch", "plain")
            repo.git("push", "--set-upstream", "origin", "feature")
            val model = BranchesModel(workspace)
            model.load().join()

            model.askRename(model.branch("plain"))
            assertIs<BranchesDialog.Rename>(model.dialog.value)
            model.rename(model.branch("plain"), "simple").join()
            model.rename(model.branch("feature"), "renamed", updateUpstream = true).join()
            model.load().join()

            assertEquals(
                listOf("renamed", "simple"),
                model.groups.value.local
                    .map { it.name },
            )
            assertEquals("origin/renamed", model.branch("renamed").upstream)
            assertTrue("renamed" in repo.git("ls-remote", "--heads", remote.toString()))
            assertEquals("Renamed feature to renamed", workspace.lastNotice().title)
        }

    @Test
    fun deletingAnUnmergedBranchNeedsTheStrongerConfirmation() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.git("branch", "merged-topic")
            repo.git("checkout", "-b", "open-topic")
            repo.commit("more", "b.txt" to "two\n")
            repo.git("checkout", "main")
            val model = BranchesModel(workspace)
            model.load().join()
            val open = model.branch("open-topic")

            model.askDelete(model.branch("merged-topic"))
            assertEquals(BranchesDialog.Delete(model.branch("merged-topic"), merged = true), model.dialog.value)
            model.delete(model.branch("merged-topic")).join()
            assertEquals("Deleted branch merged-topic", workspace.lastNotice().title)

            model.askDelete(open)
            assertEquals(BranchesDialog.Delete(open, merged = false), model.dialog.value)
            model.delete(open).join()
            assertEquals(Severity.Error, workspace.lastNotice().severity)
            assertTrue("open-topic" in repo.git("branch", "--list"))

            model.delete(open, force = true).join()
            model.load().join()

            assertEquals(
                listOf("main"),
                model.groups.value.all
                    .map { it.name },
            )
        }

    @Test
    fun theCurrentBranchCannotBeDeleted() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val model = BranchesModel(workspace)
            model.load().join()

            model.askDelete(model.branch("main"))

            assertNull(model.dialog.value)
            assertEquals(Severity.Warning, workspace.lastNotice().severity)
            assertEquals(BranchesModel.IS_CURRENT, workspace.lastNotice().message)
            assertFalse(model.otherBranchAvailability(model.branch("main")).enabled)
        }

    @Test
    fun deletingARemoteBranchIsConfirmedAndRemovesItOnTheRemote() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val remote = repo.addBareRemote()
            repo.git("branch", "topic")
            repo.git("push", "origin", "main", "topic")
            val model = BranchesModel(workspace)
            model.load().join()
            val branch = model.branch("origin/topic")

            model.askDelete(branch)
            assertEquals(BranchesDialog.DeleteRemote(branch), model.dialog.value)
            assertTrue("topic" in repo.git("ls-remote", "--heads", remote.toString()))

            model.deleteRemote(branch).join()
            model.load().join()

            assertFalse("topic" in repo.git("ls-remote", "--heads", remote.toString()))
            assertEquals(
                listOf("origin/main"),
                model.groups.value.remote
                    .map { it.name },
            )
            assertTrue("topic" in repo.git("branch", "--list"))
        }

    @Test
    fun upstreamCanBeSetAndUnset() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.addBareRemote()
            repo.git("push", "origin", "main")
            repo.git("branch", "feature")
            val model = BranchesModel(workspace)
            model.load().join()

            model.askSetUpstream(model.branch("feature"))
            val dialog = assertIs<BranchesDialog.SetUpstream>(model.dialog.value)
            assertEquals(listOf("origin/main"), dialog.candidates.map { it.name })

            model.setUpstream(model.branch("feature"), "origin/main").join()
            model.load().join()
            assertEquals("origin/main", model.branch("feature").upstream)
            assertEquals("feature now tracks origin/main", workspace.lastNotice().title)

            model.setUpstream(model.branch("feature"), null).join()
            model.load().join()
            assertNull(model.branch("feature").upstream)
        }

    @Test
    fun publishNeedsARemoteAndThenTracksIt() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val model = BranchesModel(workspace)
            model.load().join()

            model.askPublish(model.branch("main"))

            assertNull(model.dialog.value)
            val warning = workspace.lastNotice()
            assertEquals(Severity.Warning, warning.severity)
            warning.actions.single { it.label == BranchesModel.OPEN_REMOTES }.run()
            assertEquals(Destination.Remotes, workspace.destination.value)

            val remote = repo.addBareRemote()
            model.load().join()
            model.askPublish(model.branch("main"))
            val dialog = assertIs<BranchesDialog.Publish>(model.dialog.value)
            assertEquals(listOf("origin"), dialog.remotes.map { it.name })

            model.publish(model.branch("main"), "origin").join()
            model.load().join()

            assertEquals("origin/main", model.branch("main").upstream)
            assertTrue("main" in repo.git("ls-remote", "--heads", remote.toString()))
            assertEquals("Published main to origin", workspace.lastNotice().title)
        }

    @Test
    fun mergeAndRebaseOpenTheOperationSetup() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.git("branch", "feature")
            val model = BranchesModel(workspace)
            model.load().join()

            model.combine(OperationKind.Merge, model.branch("main"))
            assertEquals(Destination.Changes, workspace.destination.value)

            model.combine(OperationKind.Merge, model.branch("feature"))
            assertEquals(Destination.Operation(OperationKind.Merge, "feature"), workspace.destination.value)

            model.combine(OperationKind.Rebase, model.branch("feature"))
            assertEquals(Destination.Operation(OperationKind.Rebase, "feature"), workspace.destination.value)
        }

    @Test
    fun commandsOfferEveryBranchAndRefuseTheCurrentOne() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.git("branch", "feature")
            val model = BranchesModel(workspace)
            assertTrue(branchCommands(model).none { it.category == CommandCategory.Branches })
            model.load().join()

            val commands = branchCommands(model)
            val current = commands.single { it.title == "Switch to main" }
            val other = commands.single { it.title == "Switch to feature" }

            assertEquals(CommandCategory.Branches, other.category)
            assertEquals(Availability.disabled("This is the current branch."), current.availability())
            assertTrue(other.availability().enabled)
            assertEquals(KeyAction.CreateBranch, commands.single { it.id == "branches.create" }.action)

            other.run()
            testScheduler.runCurrent()
            workspace.attempt(Task("wait for the switch")) {}
            assertEquals("feature", repo.currentBranch())

            commands.single { it.id == "branches.rename" }.run()
            assertIs<BranchesDialog.Rename>(model.dialog.value)
        }
}

private const val SOON_AFTER = "2024-01-02T00:00:00Z"
private const val LONG_AFTER = "2025-01-01T00:00:00Z"

private fun BranchesModel.branch(name: String): Branch =
    branches.value.valueOrNull
        .orEmpty()
        .first { it.name == name }

private fun Workspace.lastNotice(): Notice = notifier.history.value.first()

private fun TempRepo.currentBranch(): String = git("branch", "--show-current").trim()

/** `main` and `feature` change the first line of the same file differently; the last line is free. */
private fun TempRepo.diverging() {
    commit("first", "a.txt" to "one\ntwo\nthree\nfour\nfive\n")
    git("checkout", "-b", "feature")
    commit("theirs", "a.txt" to "THEIRS\ntwo\nthree\nfour\nfive\n")
    git("checkout", "main")
}
