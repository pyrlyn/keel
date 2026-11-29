package keel.ui

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import keel.core.BlameModel
import keel.core.BlameState
import keel.core.BlameTarget
import keel.core.Destination
import keel.core.Keys
import keel.core.Shortcut
import keel.git.Commit
import keel.git.testing.TempRepo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class BlameScreenTest {
    @Test
    fun showsWhoChangedEachLineAndTheCommitOfTheSelectedOne() =
        blameTest { model, _, hashes ->
            awaitText("${short(hashes[0])} ${TempRepo.USER_NAME}", substring = true)
            awaitText("${short(hashes[1])} ${TempRepo.USER_NAME}", substring = true)
            awaitText("No line selected")
            // Line 3 belongs to the group of line 2 and shows no gutter label, yet says who wrote it.
            onNode(line(3)).assertExists()

            onNode(line(2)).performClick()

            awaitText("Commit ${hashes[1]}")
            awaitText("second")
            assertEquals(2, model.selectedLine.value)
        }

    @Test
    fun withoutAFileItAsksForOneAndBlamesWhatIsEntered() =
        workspaceUiTest { workspace, repo ->
            twoRevisions(repo)
            val model = BlameModel(workspace)
            setKeelContent { BlameScreen(model) }
            awaitText("No file selected")
            awaitText("Enter a path above", substring = true)

            field("Path").performTextInput("a.txt")
            onNodeWithText("Blame").performClick()

            awaitText("three")
            assertEquals(BlameTarget("a.txt", BlameModel.HEAD), model.target.value)
        }

    @Test
    fun aFileThatIsNotInTheCommitIsAnErrorWithAWayOut() =
        workspaceUiTest { workspace, repo ->
            twoRevisions(repo)
            val model = BlameModel(workspace)
            model.show("missing.txt", BlameModel.HEAD)
            setKeelContent { BlameScreen(model) }

            awaitText("Error: ", substring = true)
            awaitText("To blame another revision, change the commit above.")
            onAllNodesWithText("Show the file without blame").assertCountEquals(0)

            onNode(hasSetTextAction() and hasText("missing.txt")).performTextReplacement("a.txt")
            onNodeWithText("Blame").performClick()

            awaitText("three")
            // The failed attempt is somewhere to go back to, like any other revision.
            awaitText("Back")
        }

    @Test
    fun theKeyboardMovesByLineAndGroupOpensHistoryAndWalksBack() =
        blameTest { model, keys, hashes ->
            awaitText("three")

            assertTrue(keys.dispatch(Shortcut(Keys.DOWN)))
            await { model.selectedLine.value == 1 }
            awaitText("Commit ${hashes[0]}")
            assertTrue(keys.dispatch(Shortcut(Keys.DOWN, alt = true)))
            await { model.selectedLine.value == 2 }
            assertTrue(keys.dispatch(Shortcut(Keys.DOWN)))
            await { model.selectedLine.value == 3 }
            assertTrue(keys.dispatch(Shortcut(Keys.UP, alt = true)))
            await { model.selectedLine.value == 1 }
            assertTrue(keys.dispatch(Shortcut(Keys.UP)))
            assertEquals(1, model.selectedLine.value)

            assertTrue(keys.dispatch(Shortcut(Keys.DOWN, alt = true)))
            await { model.selectedLine.value == 2 }
            assertTrue(keys.dispatch(Shortcut(Keys.ENTER)))
            assertEquals(Destination.History(commit = hashes[1], path = "a.txt"), model.workspace.destination.value)

            assertTrue(keys.dispatch(Shortcut("[")))
            await { model.target.value == BlameTarget("a.txt", hashes[0]) }
            awaitText("Back")
            await { model.state.value is BlameState.Loaded }
            onNodeWithText("Back").performClick()
            await { model.target.value == BlameTarget("a.txt", BlameModel.HEAD) }
        }

    @Test
    fun showDiffOpensWhatTheCommitChangedInTheFile() =
        blameTest { _, _, hashes ->
            awaitText("three")
            onNode(line(2)).performClick()
            awaitText("Commit ${hashes[1]}")

            onNodeWithText("Show diff").performClick()

            awaitText("Changes to a.txt in ${short(hashes[1])}")
            onNodeWithText("Close").performClick()
            waitUntil { onAllNodesWithText("Close").fetchSemanticsNodes().isEmpty() }
        }

    @Test
    fun findFocusesTheSearchWhichSelectsTheMatch() =
        blameTest { model, keys, _ ->
            awaitText("three")

            assertTrue(keys.dispatch(Shortcut("F", primary = true)))
            await { keys.typing }
            field("Search in file").performTextInput("three")

            awaitText("1 of 1")
            assertEquals(3, model.selectedLine.value)
            // While the field has focus the arrows move the caret, not the selected line.
            assertFalse(keys.dispatch(Shortcut(Keys.DOWN)))
        }

    @Test
    fun theToggleFollowsMovedAndCopiedLines() =
        blameTest { model, _, _ ->
            awaitText("three")

            onNodeWithContentDescription("Follow moved and copied lines").performClick()

            await { model.detectMoves.value }
            awaitText("three")
        }

    private fun blameTest(
        block: suspend ComposeUiTest.(model: BlameModel, keys: KeyDispatcher, hashes: List<String>) -> Unit,
    ) = workspaceUiTest { workspace, repo ->
        val hashes = twoRevisions(repo)
        val model = BlameModel(workspace)
        model.show("a.txt", BlameModel.HEAD)
        val keys = KeyDispatcher()
        setKeelContent(keys) {
            BlameScreen(model)
            BlameDialogs(model)
        }
        block(model, keys, hashes)
    }

    private fun twoRevisions(repo: TempRepo): List<String> =
        listOf(
            repo.commit("first", "a.txt" to "one\ntwo\n"),
            repo.commit("second", "a.txt" to "one\nTWO\nthree\n"),
        )

    private fun short(hash: String): String = hash.take(Commit.SHORT_HASH_LENGTH)

    private fun line(number: Int) = hasContentDescription("Line $number, ${TempRepo.USER_NAME}", substring = true)
}
