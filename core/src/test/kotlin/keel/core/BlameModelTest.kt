package keel.core

import keel.core.testing.workspaceTest
import keel.git.CommitDetail
import keel.git.DiffTarget
import keel.git.GitErrorKind
import keel.git.testing.TempRepo
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BlameModelTest {
    @Test
    fun withoutAFileThereIsNothingToBlame() =
        workspaceTest { workspace, _ ->
            val model = BlameModel(workspace)

            model.load().join()

            assertIs<BlameState.NoFile>(model.state.value)
            assertNull(model.target.value)
            assertNull(model.moveLine(1))
            assertNull(model.nextGroup())
            assertNull(model.older())
            assertNull(model.showDiff())
        }

    @Test
    fun showBlamesEachLineAndGroupsNeighboursFromOneCommit() =
        blameTest { model, _, first, second ->
            val loaded = assertIs<BlameState.Loaded>(model.state.value)

            assertEquals(BlameTarget(FILE, BlameModel.HEAD), model.target.value)
            assertEquals(listOf("one", "TWO", "three", "four"), loaded.result.lines.map { it.text })
            assertEquals(listOf(first, second, first, first), loaded.result.lines.map { it.hash })
            assertEquals(listOf(1, 1, 2), loaded.groups.map { it.lines.size })
            assertTrue(loaded.result.lines.all { it.author == TempRepo.USER_NAME })
        }

    @Test
    fun selectingALineLoadsItsCommit() =
        blameTest { model, _, first, second ->
            assertNull(model.commit.value)

            model.selectLine(2).join()

            assertEquals(second, model.selected?.hash)
            assertEquals("second", commit(model).commit.subject)

            model.selectLine(3).join()
            assertEquals(first, commit(model).commit.hash)

            model.selectLine(null).join()
            assertNull(model.selected)
            assertNull(model.commit.value)
        }

    @Test
    fun linesAndGroupsAreWalkedWithoutLeavingTheFile() =
        blameTest { model, _, _, _ ->
            model.moveLine(1)?.join()
            assertEquals(1, model.selectedLine.value)
            model.moveLine(1)?.join()
            assertEquals(2, model.selectedLine.value)
            model.moveLine(-FAR)?.join()
            assertEquals(1, model.selectedLine.value)
            model.moveLine(FAR)?.join()
            assertEquals(LAST_LINE, model.selectedLine.value)

            model.previousGroup()?.join()
            assertEquals(2, model.selectedLine.value)
            model.nextGroup()?.join()
            assertEquals(LAST_GROUP_START, model.selectedLine.value)
            model.nextGroup()?.join()
            assertEquals(LAST_GROUP_START, model.selectedLine.value)
        }

    @Test
    fun olderFollowsTheLineToTheRevisionBeforeItsCommitAndBackReturns() =
        blameTest { model, _, first, _ ->
            model.selectLine(2).join()

            model.older()?.join()

            assertEquals(BlameTarget(FILE, first), model.target.value)
            assertEquals(listOf(BlameTarget(FILE, BlameModel.HEAD)), model.trail.value)
            assertEquals("two", model.selected?.text)
            assertEquals(first, commit(model).commit.hash)

            assertNull(model.older())
            val notice =
                model.workspace.notifier.history.value
                    .first()
            assertEquals(BlameModel.NO_OLDER_REVISION, notice.title)
            assertEquals(Severity.Info, notice.severity)

            model.back()?.join()
            assertEquals(BlameTarget(FILE, BlameModel.HEAD), model.target.value)
            assertEquals(emptyList(), model.trail.value)
            assertNull(model.back())
        }

    @Test
    fun theHeaderOpensAnotherRevisionOrFile() =
        blameTest { model, _, first, _ ->
            model.open(" $FILE ", " $first ").join()

            assertEquals(BlameTarget(FILE, first), model.target.value)
            assertEquals(1, model.trail.value.size)
            assertEquals(1, assertIs<BlameState.Loaded>(model.state.value).groups.size)

            model.open(FILE, "").join()
            assertEquals(BlameTarget(FILE, BlameModel.HEAD), model.target.value)

            model.open("", "").join()
            assertIs<BlameState.NoFile>(model.state.value)
        }

    @Test
    fun aSelectionBeyondAShorterRevisionIsPulledBackIntoTheFile() =
        blameTest { model, repo, _, second ->
            repo.commit("shorten", FILE to "only\n")
            model.show(FILE, second).join()
            model.selectLine(LAST_LINE).join()

            model.open(FILE, BlameModel.HEAD).join()

            assertEquals(1, model.selectedLine.value)
            assertEquals("shorten", commit(model).commit.subject)
        }

    @Test
    fun aFileThatIsNotInTheRevisionCannotFallBackToItsText() =
        blameTest { model, _, _, _ ->
            model.show("missing.txt", "HEAD").join()

            val failed = assertIs<BlameState.Failed>(model.state.value)
            assertEquals(GitErrorKind.PathMissing, failed.error.kind)
            assertFalse(failed.canShowPlain)
        }

    @Test
    fun aBinaryFileIsExplainedInsteadOfBlamed() =
        blameTest { model, repo, _, _ ->
            repo.commit("binary", "image.bin" to "a\u0000b\n")

            model.show("image.bin", "HEAD").join()

            val failed = assertIs<BlameState.Failed>(model.state.value)
            assertEquals(BlameModel.BINARY_TITLE, failed.error.title)
            assertFalse(failed.canShowPlain)
        }

    @Test
    fun anUnknownRevisionFailsAndThePlainTextFailsToo() =
        blameTest { model, _, _, _ ->
            model.show(FILE, "nowhere").join()

            assertTrue(assertIs<BlameState.Failed>(model.state.value).canShowPlain)

            model.showPlain().join()
            assertFalse(assertIs<BlameState.Failed>(model.state.value).canShowPlain)
        }

    @Test
    fun thePlainTextCanBeShownAndSearched() =
        blameTest { model, _, _, _ ->
            model.showPlain().join()

            assertEquals(listOf("one", "TWO", "three", "four"), assertIs<BlameState.Plain>(model.state.value).lines)

            model.setSearch("o")
            assertEquals(listOf(1, 2, LAST_LINE), model.search.value.matches)
            assertEquals(1, model.selectedLine.value)
            assertNull(model.selected)
        }

    @Test
    fun followingMovedLinesCreditsTheCommitThatWroteThem() =
        workspaceTest { workspace, repo ->
            val block = (1..MOVED_LINES).joinToString("") { "this is long line number $it of a block that will move\n" }
            val origin = repo.commit("write", "a.txt" to "header\n$block")
            val move = repo.commit("move", "a.txt" to "header\n", "b.txt" to block)
            val model = BlameModel(workspace)

            model.show("b.txt", "HEAD").join()
            assertFalse(model.detectMoves.value)
            assertEquals(setOf(move), hashes(model))

            model.toggleDetectMoves().join()

            assertTrue(model.detectMoves.value)
            assertEquals(setOf(origin), hashes(model))
            assertEquals(
                "a.txt",
                assertIs<BlameState.Loaded>(model.state.value)
                    .result.lines
                    .first()
                    .path,
            )
        }

    @Test
    fun searchSelectsMatchingLinesAndWrapsAround() =
        blameTest { model, _, _, _ ->
            model.setSearch("T")

            assertEquals(listOf(2, 3), model.search.value.matches)
            assertEquals(2, model.selectedLine.value)
            model.nextMatch()
            assertEquals(3, model.selectedLine.value)
            model.nextMatch()
            assertEquals(2, model.selectedLine.value)
            model.previousMatch()
            assertEquals(3, model.selectedLine.value)

            model.setSearch("")
            assertEquals(emptyList(), model.search.value.matches)
            model.nextMatch()
            assertEquals(3, model.selectedLine.value)
        }

    @Test
    fun theDiffOfTheSelectedLinesCommitOpensInADialog() =
        blameTest { model, _, _, second ->
            model.selectLine(2).join()

            model.showDiff()?.join()

            assertEquals(BlameDialog.Diff(second, second.take(SHORT), FILE), model.dialog.value)
            assertEquals(DiffTarget.Commit(second, FILE), model.diff.target.value)
            assertIs<DiffState.Loaded>(model.diff.state.value)

            model.dismiss()
            assertNull(model.dialog.value)
        }

    @Test
    fun openInHistoryNavigatesToTheCommitWithTheFileAsPathFilter() =
        blameTest { model, _, _, second ->
            val workspace = model.workspace
            model.openInHistory()
            assertEquals(Destination.Changes, workspace.destination.value)

            model.selectLine(2).join()
            model.openInHistory()

            assertEquals(Destination.History(commit = second, path = FILE), workspace.destination.value)
        }

    /** A four-line file whose second line was changed by a second commit, already blamed at HEAD. */
    private fun blameTest(
        block: suspend TestScope.(model: BlameModel, repo: TempRepo, first: String, second: String) -> Unit,
    ) = workspaceTest { workspace, repo ->
        val first = repo.commit("first", FILE to "one\ntwo\nthree\nfour\n")
        val second = repo.commit("second", FILE to "one\nTWO\nthree\nfour\n")
        val model = BlameModel(workspace)
        model.show(FILE, BlameModel.HEAD).join()
        block(model, repo, first, second)
    }

    private fun commit(model: BlameModel): CommitDetail =
        assertIs<Loadable.Ready<CommitDetail>>(model.commit.value).value

    private fun hashes(model: BlameModel): Set<String> =
        assertIs<BlameState.Loaded>(model.state.value)
            .result.lines
            .map { it.hash }
            .toSet()

    private companion object {
        const val FILE = "notes.txt"
        const val LAST_LINE = 4
        const val LAST_GROUP_START = 3
        const val FAR = 100
        const val SHORT = 8
        const val MOVED_LINES = 6
    }
}
