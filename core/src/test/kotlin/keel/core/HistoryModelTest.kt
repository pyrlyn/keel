package keel.core

import keel.core.testing.workspaceTest
import keel.git.DiffTarget
import keel.git.GitErrorKind
import keel.git.LOG_PAGE_SIZE
import keel.git.LogQuery
import keel.git.ResetMode
import keel.git.testing.TempRepo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HistoryModelTest {
    @Test
    fun aRepositoryWithoutCommitsIsEmpty() =
        workspaceTest { workspace, _ ->
            val model = HistoryModel(workspace)
            assertIs<HistoryState.Loading>(model.state.value)

            model.load().join()

            assertIs<HistoryState.Empty>(model.state.value)
            assertIs<HistoryDetail.None>(model.detail.value)
        }

    @Test
    fun loadListsCommitsNewestFirstWithGraphLanes() =
        workspaceTest { workspace, repo ->
            threeCommits(repo)
            val model = HistoryModel(workspace)

            model.load().join()

            val loaded = loaded(model)
            assertEquals(listOf("third", "second", "first"), loaded.rows.map { it.commit.subject })
            assertTrue(loaded.rows.all { it.graph != null })
            assertFalse(loaded.hasMore)
            assertFalse(loaded.graphFailed)
        }

    @Test
    fun historyLoadsPageByPageAndAReloadKeepsWhatWasLoaded() =
        workspaceTest { workspace, repo ->
            val extra = 3
            repeat(LOG_PAGE_SIZE + extra) { repo.git("commit", "--allow-empty", "--message", "commit $it") }
            val model = HistoryModel(workspace)

            model.load().join()
            assertEquals(LOG_PAGE_SIZE, loaded(model).rows.size)
            assertTrue(loaded(model).hasMore)

            model.loadMore().join()
            assertEquals(LOG_PAGE_SIZE + extra, loaded(model).rows.size)
            assertFalse(loaded(model).hasMore)
            assertFalse(loaded(model).loadingMore)
            assertTrue(loaded(model).rows.all { it.graph != null })

            model.load().join()
            assertEquals(LOG_PAGE_SIZE + extra, loaded(model).rows.size)
            assertFalse(loaded(model).hasMore)
        }

    @Test
    fun searchAndPathFiltersNarrowTheListAndShowAsChips() =
        workspaceTest { workspace, repo ->
            threeCommits(repo)
            val model = HistoryModel(workspace)

            model.setSearch("second").join()

            assertEquals(listOf("second"), loaded(model).rows.map { it.commit.subject })
            assertEquals(listOf(FilterChip(HistoryFilter.Search, "second")), HistoryModel.chips(model.query.value))
            assertEquals("Search: second", HistoryModel.chips(model.query.value).single().label)

            model.show(commit = null, path = "a.txt").join()
            assertEquals(emptyList(), loaded(model).rows)

            model.clear(HistoryFilter.Search).join()
            assertEquals(listOf("third", "first"), loaded(model).rows.map { it.commit.subject })

            model.clearFilters().join()
            assertEquals(LogQuery(), model.query.value)
            assertEquals(3, loaded(model).rows.size)
        }

    @Test
    fun theFilterFormValidatesTheRefAndTheDates() =
        workspaceTest { workspace, repo ->
            threeCommits(repo)
            repo.git("branch", "topic", "HEAD~1")
            repo.git("tag", "v1")
            val model = HistoryModel(workspace)
            model.load().join()

            model.openFilters().join()
            val form = assertIs<HistoryDialog.Filters>(model.dialog.value)
            assertEquals(setOf(TempRepo.DEFAULT_BRANCH, "topic", "v1"), form.refs.toSet())

            model.editFilters(LogQuery(ref = "nowhere", since = "yesterday", until = "2024-13-01"))
            model.applyFilters().join()
            val rejected = assertIs<HistoryDialog.Filters>(model.dialog.value)
            assertEquals("\"nowhere\" is not a branch, tag or commit here.", rejected.refError)
            assertEquals(HistoryModel.DATE_FORMAT_HINT, rejected.sinceError)
            assertEquals(HistoryModel.DATE_FORMAT_HINT, rejected.untilError)
            assertEquals(LogQuery(), model.query.value)

            model.editFilters(LogQuery(ref = " topic ", since = "2020-01-01"))
            model.applyFilters().join()

            assertNull(model.dialog.value)
            assertEquals(LogQuery(ref = "topic", since = "2020-01-01"), model.query.value)
            assertEquals(listOf("second", "first"), loaded(model).rows.map { it.commit.subject })
            assertEquals(
                listOf(HistoryFilter.Ref, HistoryFilter.Since),
                HistoryModel.chips(model.query.value).map { it.filter },
            )
        }

    @Test
    fun aDateFilterAcceptsOnlyAnIsoDay() {
        assertNull(HistoryModel.dateError(""))
        assertNull(HistoryModel.dateError(" 2024-02-29 "))
        assertEquals(HistoryModel.DATE_FORMAT_HINT, HistoryModel.dateError("29.02.2024"))
        assertEquals(HistoryModel.DATE_FORMAT_HINT, HistoryModel.dateError("2023-02-29"))
    }

    @Test
    fun aLogThatFailsIsReportedAsAnError() =
        workspaceTest { workspace, repo ->
            threeCommits(repo)
            repo.git("branch", "topic")
            val model = HistoryModel(workspace)
            model.openFilters().join()
            model.editFilters(LogQuery(ref = "topic"))
            model.applyFilters().join()
            assertIs<HistoryState.Loaded>(model.state.value)

            repo.git("branch", "--delete", "--force", "topic")
            model.load().join()

            assertIs<HistoryState.Failed>(model.state.value)
            model.clearFilters().join()
            assertEquals(3, loaded(model).rows.size)
        }

    @Test
    fun selectingACommitLoadsItsDetailAndDiff() =
        workspaceTest { workspace, repo ->
            val hashes = threeCommits(repo)
            val model = HistoryModel(workspace)
            model.load().join()

            model.select(hashes[1]).join()

            val detail = assertIs<HistoryDetail.Single>(model.detail.value).detail
            assertEquals("second", detail.commit.subject)
            assertEquals(listOf("b.txt"), detail.files.map { it.path })
            assertEquals(DiffTarget.Commit(hashes[1], null), model.diff.target.value)
            assertIs<DiffState.Loaded>(model.diff.state.value)
            assertEquals(hashes[1], model.selectedCommit?.hash)

            model.selectFile("b.txt").join()
            assertEquals("b.txt", model.file.value)
            assertEquals(DiffTarget.Commit(hashes[1], "b.txt"), model.diff.target.value)
            model.selectFile("b.txt").join()
            assertNull(model.file.value)

            model.select(null).join()
            assertIs<HistoryDetail.None>(model.detail.value)
            assertIs<DiffState.NoSelection>(model.diff.state.value)
        }

    @Test
    fun twoSelectedCommitsAreComparedOlderToNewer() =
        workspaceTest { workspace, repo ->
            val hashes = threeCommits(repo)
            val model = HistoryModel(workspace)
            model.load().join()
            model.select(hashes[0]).join()

            model.toggleCompare(hashes[2]).join()

            val compare = assertIs<HistoryDetail.Compare>(model.detail.value)
            assertEquals(hashes[0], compare.older.hash)
            assertEquals(hashes[2], compare.newer.hash)
            assertEquals(setOf("a.txt", "b.txt"), compare.files.map { it.path }.toSet())
            assertEquals(DiffTarget.Range(hashes[0], hashes[2], null), model.diff.target.value)
            assertNull(model.selectedCommit)

            model.toggleCompare(hashes[2]).join()
            assertEquals(listOf(hashes[0]), model.selection.value)
            assertIs<HistoryDetail.Single>(model.detail.value)
        }

    @Test
    fun moveWalksTheListAndStopsAtItsEnds() =
        workspaceTest { workspace, repo ->
            val hashes = threeCommits(repo)
            val model = HistoryModel(workspace)
            assertNull(model.move(1))
            model.load().join()

            model.move(1)?.join()
            assertEquals(listOf(hashes[2]), model.selection.value)
            model.move(1)?.join()
            assertEquals(listOf(hashes[1]), model.selection.value)
            model.move(LOG_PAGE_SIZE)?.join()
            assertEquals(listOf(hashes[0]), model.selection.value)
            model.move(-LOG_PAGE_SIZE)?.join()
            assertEquals(listOf(hashes[2]), model.selection.value)
        }

    @Test
    fun showSelectsACommitGivenByShortHashAndLimitsTheLogToAPath() =
        workspaceTest { workspace, repo ->
            val hashes = threeCommits(repo)
            val model = HistoryModel(workspace)
            val short = hashes[0].take(SHORT)

            model.show(commit = short, path = "a.txt").join()

            assertEquals(listOf(hashes[0]), model.selection.value)
            assertEquals("a.txt", model.query.value.path)
            assertEquals("a.txt", model.file.value)
            assertEquals(listOf("third", "first"), loaded(model).rows.map { it.commit.subject })
            assertEquals("first", assertIs<HistoryDetail.Single>(model.detail.value).detail.commit.subject)
            assertEquals(DiffTarget.Commit(hashes[0], "a.txt"), model.diff.target.value)
        }

    @Test
    fun theSimpleListDropsTheGraph() =
        workspaceTest { workspace, repo ->
            threeCommits(repo)
            val model = HistoryModel(workspace)

            model.setSimpleList(true).join()

            assertTrue(model.simpleList.value)
            assertTrue(loaded(model).rows.all { it.graph == null })
            assertFalse(loaded(model).graphFailed)
        }

    @Test
    fun checkoutWarnsFirstThenDetachesHeadOrSwitchesToABranchAtTheCommit() =
        workspaceTest { workspace, repo ->
            val hashes = threeCommits(repo)
            repo.git("branch", "topic", hashes[1])
            val model = HistoryModel(workspace)
            model.load().join()
            val commit = commit(model, hashes[1])

            model.actions.askCheckout(commit)
            assertEquals(HistoryDialog.Checkout(commit, listOf("topic")), model.dialog.value)
            model.actions.checkoutDetached(commit).join()

            assertNull(model.dialog.value)
            assertEquals(hashes[1], repo.head())
            assertEquals("HEAD", currentBranch(repo))

            model.actions.askCheckout(commit)
            model.actions.checkoutBranch("topic").join()
            assertEquals("topic", currentBranch(repo))
        }

    @Test
    fun aBranchIsCreatedAtTheCommitAfterItsNameIsChecked() =
        workspaceTest { workspace, repo ->
            val hashes = threeCommits(repo)
            val model = HistoryModel(workspace)
            model.load().join()
            model.actions.askBranch(commit(model, hashes[0]))

            model.actions.createBranch("not a name").join()
            val rejected = assertIs<HistoryDialog.Branch>(model.dialog.value)
            assertEquals("not a name", rejected.attempted)
            assertNotNull(rejected.error)

            model.actions.createBranch("fix").join()

            assertNull(model.dialog.value)
            assertEquals("fix", currentBranch(repo))
            assertEquals(hashes[0], repo.head())
        }

    @Test
    fun revertAddsACommitThatUndoesTheChange() =
        workspaceTest { workspace, repo ->
            val hashes = threeCommits(repo)
            val model = HistoryModel(workspace)
            model.load().join()
            val commit = commit(model, hashes[1])

            model.actions.askRevert(commit)
            assertEquals(HistoryDialog.Revert(commit), model.dialog.value)
            model.actions.revert(commit).join()

            assertNull(model.dialog.value)
            assertFalse(
                repo.root
                    .resolve("b.txt")
                    .toFile()
                    .exists(),
            )
            assertTrue(repo.git("log", "-1", "--format=%s").startsWith("Revert"))
            assertEquals(Severity.Success, lastNotice(workspace).severity)
        }

    @Test
    fun aRevertThatConflictsIsReportedWithoutRetry() =
        workspaceTest { workspace, repo ->
            val hashes = threeCommits(repo)
            val model = HistoryModel(workspace)
            model.load().join()

            // "third" rewrote the line that "first" added, so undoing "first" cannot apply cleanly.
            model.actions.revert(commit(model, hashes[0])).join()

            assertEquals(Severity.Error, lastNotice(workspace).severity)
            assertFalse(lastNotice(workspace).actions.any { it.label == Workspace.RETRY })
        }

    @Test
    fun cherryPickCopiesACommitFromAnotherBranch() =
        workspaceTest { workspace, repo ->
            threeCommits(repo)
            repo.git("checkout", "-b", "topic")
            val picked = repo.commit("on topic", "c.txt" to "see\n")
            repo.git("checkout", TempRepo.DEFAULT_BRANCH)
            val model = HistoryModel(workspace)
            model.openFilters().join()
            model.editFilters(LogQuery(ref = "topic"))
            model.applyFilters().join()
            val commit = commit(model, picked)

            model.actions.askCherryPick(commit)
            assertEquals(HistoryDialog.CherryPick(commit), model.dialog.value)
            model.actions.cherryPick(commit).join()

            assertNull(model.dialog.value)
            assertEquals("see\n", repo.read("c.txt"))
            assertEquals("on topic", repo.git("log", "-1", "--format=%s").trim())
        }

    @Test
    fun aMixedResetMovesTheBranchAndKeepsTheFiles() =
        workspaceTest { workspace, repo ->
            val hashes = threeCommits(repo)
            val model = HistoryModel(workspace)
            model.load().join()
            val commit = commit(model, hashes[0])

            model.actions.askReset(commit)
            assertEquals(HistoryDialog.Reset(commit, ResetMode.Mixed), model.dialog.value)
            model.actions.confirmReset()?.join()

            assertNull(model.dialog.value)
            assertEquals(hashes[0], repo.head())
            assertEquals("two\n", repo.read("b.txt"))
        }

    @Test
    fun aHardResetAsksOnceMoreBeforeDiscardingWork() =
        workspaceTest { workspace, repo ->
            val hashes = threeCommits(repo)
            val model = HistoryModel(workspace)
            model.load().join()
            val commit = commit(model, hashes[0])
            model.actions.askReset(commit)

            model.actions.chooseResetMode(ResetMode.Hard)
            assertNull(model.actions.confirmReset())

            assertEquals(HistoryDialog.HardReset(commit), model.dialog.value)
            assertEquals(hashes[2], repo.head())

            model.actions.reset(commit, ResetMode.Hard).join()

            assertNull(model.dialog.value)
            assertEquals(hashes[0], repo.head())
            assertFalse(
                repo.root
                    .resolve("b.txt")
                    .toFile()
                    .exists(),
            )
        }

    @Test
    fun taggingACommitOpensTheTagsCreateFormWithThatCommit() =
        workspaceTest { workspace, repo ->
            val hashes = threeCommits(repo)
            val tags = TagsModel(workspace)
            val model = HistoryModel(workspace, tags)
            model.load().join()

            model.actions.tagCommit(commit(model, hashes[1]))

            assertTrue(model.actions.canTag)
            assertEquals(hashes[1], assertIs<TagsDialog.Create>(tags.dialog.value).form.target)
            assertFalse(HistoryModel(workspace).actions.canTag)
        }

    @Test
    fun theHostLinkComesFromTheRemoteUrl() =
        workspaceTest { workspace, repo ->
            val hashes = threeCommits(repo)
            val model = HistoryModel(workspace)
            model.load().join()
            val commit = commit(model, hashes[2])
            assertNull(model.hostUrl(commit))

            repo.git("remote", "add", "origin", "git@example.com:acme/keel.git")
            model.load().join()

            assertEquals("https://example.com/acme/keel/commit/${hashes[2]}", model.hostUrl(commit))
        }

    @Test
    fun dismissClosesTheDialog() =
        workspaceTest { workspace, repo ->
            val hashes = threeCommits(repo)
            val model = HistoryModel(workspace)
            model.load().join()
            model.actions.askRevert(commit(model, hashes[0]))

            model.dismiss()

            assertNull(model.dialog.value)
        }

    @Test
    fun commandsActOnTheSelectedCommit() =
        workspaceTest { workspace, repo ->
            val hashes = threeCommits(repo)
            val model = HistoryModel(workspace)
            val commands = historyCommands(model).associateBy { it.id }
            model.load().join()
            assertFalse(commands.getValue("history.revert").availability().enabled)
            assertFalse(commands.getValue("history.clearFilters").availability().enabled)

            model.select(hashes[2]).join()

            assertTrue(commands.getValue("history.checkout").availability().enabled)
            assertEquals("${hashes[2].take(SHORT)} third", commands.getValue("history.revert").context())
            commands.getValue("history.revert").run()
            assertIs<HistoryDialog.Revert>(model.dialog.value)
            commands.getValue("history.reset").run()
            assertIs<HistoryDialog.Reset>(model.dialog.value)
            commands.getValue("history.branch").run()
            assertIs<HistoryDialog.Branch>(model.dialog.value)
            commands.getValue("history.cherryPick").run()
            assertIs<HistoryDialog.CherryPick>(model.dialog.value)
            commands.getValue("history.checkout").run()
            assertIs<HistoryDialog.Checkout>(model.dialog.value)
        }

    @Test
    fun aFailedLogKeepsItsErrorKind() =
        workspaceTest { workspace, repo ->
            threeCommits(repo)
            val model = HistoryModel(workspace)
            // A path outside the repository is refused by Git itself.
            model.show(commit = null, path = "../outside").join()

            val failed = assertIs<HistoryState.Failed>(model.state.value)
            assertEquals(GitErrorKind.Unknown, failed.error.kind)
        }

    /** first adds a.txt, second adds b.txt, third rewrites a.txt; returns the hashes oldest first. */
    @Test
    fun aLoadRightAfterShowStillSelectsTheCommit() =
        workspaceTest { workspace, repo ->
            val hashes = threeCommits(repo)
            val model = HistoryModel(workspace)

            // The window calls show and the screen calls load in the same frame; the load cancels show's job.
            model.show(commit = hashes.first(), path = "a.txt")
            model.load()
            model.load().join()

            assertEquals(hashes.first(), model.selectedCommit?.hash)
            assertEquals("a.txt", model.query.value.path)
            assertEquals("a.txt", model.file.value)
            assertIs<HistoryDetail.Single>(model.detail.value)
        }

    private fun threeCommits(repo: TempRepo): List<String> =
        listOf(
            repo.commit("first", "a.txt" to "one\n"),
            repo.commit("second", "b.txt" to "two\n"),
            repo.commit("third", "a.txt" to "uno\n"),
        )

    private fun loaded(model: HistoryModel): HistoryState.Loaded = assertIs<HistoryState.Loaded>(model.state.value)

    private fun commit(
        model: HistoryModel,
        hash: String,
    ) = loaded(model).rows.first { it.commit.hash == hash }.commit

    private fun lastNotice(workspace: Workspace): Notice =
        workspace.notifier.history.value
            .first()

    private fun currentBranch(repo: TempRepo): String = repo.git("rev-parse", "--abbrev-ref", "HEAD").trim()

    private companion object {
        const val SHORT = 8
    }
}
