package keel.core

import keel.core.testing.workspaceTest
import keel.git.DiffTarget
import keel.git.LineKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiffModelTest {
    private fun numbered(count: Int) = (1..count).joinToString("") { "line $it\n" }

    /** Two hunks far enough apart not to merge: lines 2 and 30 of a 40-line file. */
    private fun twoHunks() = numbered(40).replace("line 2\n", "LINE 2\n").replace("line 30\n", "LINE 30\n")

    @Test
    fun startsWithNothingSelected() =
        workspaceTest { workspace, _ ->
            val model = DiffModel(workspace)
            assertIs<DiffState.NoSelection>(model.state.value)
            assertEquals(Staging.None, model.staging)
            assertFalse(model.stagingAvailability.enabled)
        }

    @Test
    fun showsAWorktreeDiffAndSelectsItsFirstHunk() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to numbered(40))
            repo.write("a.txt", twoHunks())
            val model = DiffModel(workspace)

            model.show(DiffTarget.Worktree("a.txt")).join()

            val file = assertIs<DiffState.Loaded>(model.state.value).files.single()
            assertEquals(2, file.hunks.size)
            assertEquals(HunkRef(0, 0), model.selection.value.hunk)
            assertEquals(Staging.Worktree, model.staging)
            assertTrue(model.stagingAvailability.enabled)
        }

    @Test
    fun aFileWithoutChangesIsAnEmptyStateNotAnError() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val model = DiffModel(workspace)

            model.show(DiffTarget.Worktree("a.txt")).join()

            assertEquals(DiffState.Empty(DiffModel.NO_CHANGES), model.state.value)
        }

    @Test
    fun movesBetweenHunksAndStopsAtTheEnds() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to numbered(40))
            repo.write("a.txt", twoHunks())
            val model = DiffModel(workspace)
            model.show(DiffTarget.Worktree("a.txt")).join()

            model.nextHunk()
            assertEquals(HunkRef(0, 1), model.selection.value.hunk)
            model.nextHunk()
            assertEquals(HunkRef(0, 1), model.selection.value.hunk)
            model.previousHunk()
            model.previousHunk()
            assertEquals(HunkRef(0, 0), model.selection.value.hunk)
        }

    @Test
    fun stagesOnlyTheSelectedHunk() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to numbered(40))
            repo.write("a.txt", twoHunks())
            val model = DiffModel(workspace)
            model.show(DiffTarget.Worktree("a.txt")).join()
            model.selectHunk(HunkRef(0, 1))

            model.stageSelection()?.join()

            val staged = repo.git("diff", "--cached")
            assertTrue(staged.contains("+LINE 30"))
            assertFalse(staged.contains("+LINE 2\n"))
            assertEquals(
                1,
                assertIs<DiffState.Loaded>(model.state.value)
                    .files
                    .single()
                    .hunks.size,
            )
        }

    @Test
    fun stagesOnlyTheSelectedLines() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\ntwo\nthree\n")
            repo.write("a.txt", "one\nTWO\nthree\nfour\n")
            val model = DiffModel(workspace)
            model.show(DiffTarget.Worktree("a.txt")).join()
            val hunk =
                assertIs<DiffState.Loaded>(model.state.value)
                    .files
                    .single()
                    .hunks
                    .single()
            val added = hunk.lines.indexOfFirst { it.kind == LineKind.Added && it.text == "four" }

            model.selectLines(HunkRef(0, 0), added..added)
            assertEquals(setOf(added), model.selection.value.lines)
            model.stageSelection()?.join()

            assertEquals("one\ntwo\nthree\nfour\n", repo.git("show", ":a.txt"))
            assertEquals("one\nTWO\nthree\nfour\n", repo.read("a.txt"))
        }

    @Test
    fun selectingLinesKeepsOnlyChangedOnes() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\ntwo\nthree\n")
            repo.write("a.txt", "one\nTWO\nthree\n")
            val model = DiffModel(workspace)
            model.show(DiffTarget.Worktree("a.txt")).join()
            val hunk =
                assertIs<DiffState.Loaded>(model.state.value)
                    .files
                    .single()
                    .hunks
                    .single()

            model.selectLines(HunkRef(0, 0), hunk.lines.indices)

            assertEquals(hunk.changedIndexes.toSet(), model.selection.value.lines)
            assertTrue(
                model.selection.value.lines
                    .none { hunk.lines[it].kind == LineKind.Context },
            )
        }

    @Test
    fun unstagesAHunkFromTheIndex() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.write("a.txt", "two\n")
            repo.git("add", "a.txt")
            val model = DiffModel(workspace)
            model.show(DiffTarget.Index("a.txt")).join()
            assertEquals(Staging.Index, model.staging)

            model.unstageSelection()?.join()

            assertEquals("", repo.git("diff", "--cached"))
            assertEquals("two\n", repo.read("a.txt"))
            assertEquals(DiffState.Empty(DiffModel.NO_CHANGES), model.state.value)
        }

    @Test
    fun discardsAHunkFromTheWorkingTree() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.write("a.txt", "two\n")
            val model = DiffModel(workspace)
            model.show(DiffTarget.Worktree("a.txt")).join()

            model.discardSelection()?.join()

            assertEquals("one\n", repo.read("a.txt"))
        }

    @Test
    fun ignoringWhitespaceHidesWhitespaceOnlyChangesAndBlocksStaging() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\ntwo\n")
            repo.write("a.txt", "one\n  two\n")
            val model = DiffModel(workspace)
            model.show(DiffTarget.Worktree("a.txt")).join()
            assertIs<DiffState.Loaded>(model.state.value)

            model.toggleWhitespace().join()

            assertEquals(DiffState.Empty(DiffModel.ONLY_WHITESPACE), model.state.value)
            assertEquals(DiffModel.WHITESPACE_BLOCKS_STAGING, model.stagingAvailability.reason)
            assertNull(model.stageSelection())
            assertEquals("", repo.git("diff", "--cached"))

            model.toggleWhitespace().join()
            assertIs<DiffState.Loaded>(model.state.value)
            assertTrue(model.stagingAvailability.enabled)
        }

    @Test
    fun aCommitDiffIsReadOnly() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val second = repo.commit("second", "a.txt" to "two\n")
            val model = DiffModel(workspace)

            model.show(DiffTarget.Commit(second, null)).join()

            assertIs<DiffState.Loaded>(model.state.value)
            assertEquals(Staging.None, model.staging)
            assertNull(model.stageSelection())
        }

    @Test
    fun viewTogglesStartFromTheSavedDefaults() =
        workspaceTest { workspace, _ ->
            workspace.app.settings.update { it.copy(diff = DiffDefaults(split = true, wrap = true, wordDiff = false)) }
            val model = DiffModel(workspace)

            assertEquals(DiffView(split = true, wrap = true, wordDiff = false), model.view.value)
            model.toggleSplit()
            model.toggleWrap()
            model.toggleWordDiff()
            assertEquals(DiffView(), model.view.value)
        }

    @Test
    fun expandingContextJoinsNearbyHunks() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to numbered(40))
            repo.write("a.txt", twoHunks())
            val model = DiffModel(workspace)
            model.show(DiffTarget.Worktree("a.txt")).join()

            model.expandContext().join()
            model.expandContext().join()

            assertEquals(
                1,
                assertIs<DiffState.Loaded>(model.state.value)
                    .files
                    .single()
                    .hunks.size,
            )
            assertEquals(DiffView().contextLines + 2 * DiffModel.CONTEXT_STEP, model.view.value.contextLines)
        }

    @Test
    fun aVeryLargeDiffWaitsForTheUser() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "start\n")
            repo.write("a.txt", numbered(keel.git.DiffOptions.LARGE_DIFF_LINES + 10))
            val model = DiffModel(workspace)

            model.show(DiffTarget.Worktree("a.txt")).join()
            assertIs<DiffState.TooLarge>(model.state.value)

            model.openLarge().join()
            assertIs<DiffState.Loaded>(model.state.value)
        }

    @Test
    fun searchFindsLinesAndCyclesThroughThem() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to numbered(40))
            repo.write("a.txt", twoHunks())
            val model = DiffModel(workspace)
            model.show(DiffTarget.Worktree("a.txt")).join()

            model.setSearch("LINE")
            val matches = model.search.value.matches
            assertTrue(matches.size >= 2)
            assertEquals(matches.first(), model.search.value.currentMatch)

            model.previousMatch()
            assertEquals(matches.last(), model.search.value.currentMatch)
            assertEquals(matches.last().hunk, model.selection.value.hunk)
            model.nextMatch()
            assertEquals(matches.first(), model.search.value.currentMatch)

            model.setSearch("  ")
            assertTrue(
                model.search.value.matches
                    .isEmpty(),
            )
        }

    @Test
    fun aMissingRevisionIsAnErrorState() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val model = DiffModel(workspace)

            model.show(DiffTarget.Commit("0000000000000000000000000000000000000000", null)).join()

            assertIs<DiffState.Failed>(model.state.value)
        }

    @Test
    fun clearingTheTargetReturnsToNothingSelected() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.write("a.txt", "two\n")
            val model = DiffModel(workspace)
            model.show(DiffTarget.Worktree("a.txt")).join()

            model.show(null).join()

            assertIs<DiffState.NoSelection>(model.state.value)
        }
}
