package keel.ui

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.rightClick
import keel.core.Destination
import keel.core.HistoryModel
import keel.core.Keys
import keel.core.Shortcut
import keel.core.TagsModel
import keel.git.Commit
import keel.git.testing.TempRepo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class HistoryScreenTest {
    @Test
    fun listsCommitsAndShowsTheSelectedOneWithItsFiles() =
        historyTest { model, _, hashes ->
            awaitText("Commits (3)")
            awaitText("No commit selected")
            onAllNodesWithText("third").assertCountEquals(1)

            pick(hashes[0])

            onAllNodesWithText("first").assertCountEquals(2)
            awaitText("No parents: this is the first commit.")
            awaitText("Changed files (1)")
            awaitText("Author: ${TempRepo.USER_NAME}", substring = true)
            assertEquals(listOf(hashes[0]), model.selection.value)
        }

    @Test
    fun aRowSaysEverythingTheGraphShows() =
        historyTest { _, _, hashes ->
            awaitText("Commits (3)")

            val newest = "Commit ${short(hashes[2])}, third, by ${TempRepo.USER_NAME}"
            onNode(hasContentDescription(newest, substring = true)).assertExists()
            onNode(hasContentDescription("checked out (HEAD)", substring = true)).assertExists()
            onNode(hasContentDescription("1 of 3", substring = true)).assertExists()
        }

    @Test
    fun aRepositoryWithoutCommitsExplainsItselfAndLinksToChanges() =
        workspaceUiTest { workspace, _ ->
            workspace.navigate(Destination.History())
            val model = HistoryModel(workspace)
            setKeelContent { HistoryScreen(model) }

            awaitText("No commits yet")
            awaitText("History appears here after the first commit.", substring = true)
            onNodeWithText("Go to Changes").performClick()

            assertEquals(Destination.Changes, workspace.destination.value)
        }

    @Test
    fun aHardResetAsksTwiceBeforeItDiscardsAnything() =
        historyTest { _, repo, hashes ->
            pick(hashes[0])

            onNodeWithText("Reset…").performClick()
            awaitText("Reset the current branch to ${short(hashes[0])}?")
            awaitText("Mixed: ", substring = true)
            onNodeWithText("Hard").performClick()
            onNodeWithText("Reset hard…").performClick()

            awaitText("Discard uncommitted changes and reset to ${short(hashes[0])}?")
            assertEquals(hashes[2], repo.head())
            onNodeWithText("Reset and discard").performClick()

            await { repo.head() == hashes[0] }
            awaitText("Commits (1)")
        }

    @Test
    fun revertIsConfirmedAndAddsACommit() =
        historyTest { _, repo, hashes ->
            pick(hashes[2])

            onNodeWithText("Revert…").performClick()
            awaitText("Revert commit ${short(hashes[2])}?")
            assertEquals(hashes[2], repo.head())
            onNodeWithText("Revert").performClick()

            await { repo.git("log", "-1", "--format=%s").trim() == "Revert \"third\"" }
            awaitText("Commits (4)")
        }

    @Test
    fun checkoutWarnsAboutADetachedHeadAndCanCreateABranchInstead() =
        historyTest { _, repo, hashes ->
            pick(hashes[1])

            onNodeWithText("Check out…").performClick()
            awaitText("Check out commit ${short(hashes[1])}?")
            awaitText("detached HEAD", substring = true)
            // The detail pane behind the dialog has a button of the same name.
            onAllNodesWithText("Create branch…").onLast().performClick()
            awaitText("Create a branch")
            field("Branch name").performTextInput("fix")
            onNodeWithText("Create branch").performClick()

            await { repo.git("rev-parse", "--abbrev-ref", "HEAD").trim() == "fix" }
            assertEquals(hashes[1], repo.head())
        }

    @Test
    fun theKeyboardMovesChecksOutAndCopiesTheHash() =
        workspaceUiTest { workspace, repo ->
            val hashes = threeCommits(repo)
            val model = HistoryModel(workspace)
            val keys = KeyDispatcher()
            val copied = mutableListOf<String>()
            setKeelContent(keys, copied) {
                HistoryScreen(model)
                HistoryDialogs(model)
            }
            awaitText("Commits (3)")
            // Nothing is selected yet, so there is no commit to copy or check out.
            assertFalse(keys.dispatch(Shortcut("C", primary = true)))
            assertFalse(keys.dispatch(Shortcut("C")))

            assertTrue(keys.dispatch(Shortcut("J")))
            awaitText("Commit ${hashes[2]}")
            assertTrue(keys.dispatch(Shortcut(Keys.DOWN)))
            awaitText("Commit ${hashes[1]}")
            assertTrue(keys.dispatch(Shortcut("J")))
            awaitText("Commit ${hashes[0]}")
            assertTrue(keys.dispatch(Shortcut("K")))
            awaitText("Commit ${hashes[1]}")

            assertTrue(keys.dispatch(Shortcut("C", primary = true)))
            assertEquals(listOf(hashes[1]), copied)

            assertTrue(keys.dispatch(Shortcut("C")))
            awaitText("Check out commit ${short(hashes[1])}?")
            // A dialog owns the keyboard, so the screen's shortcuts are off until it closes.
            assertFalse(keys.dispatch(Shortcut("R")))
            onNodeWithText("Cancel").performClick()
            await { keys.modals == 0 }

            assertTrue(keys.dispatch(Shortcut("/")))
            await { keys.typing }
            // While the search field has focus the copy keys belong to the text in it.
            assertFalse(keys.dispatch(Shortcut("C", primary = true)))
            assertEquals(listOf(hashes[1]), copied)
        }

    @Test
    fun filtersShowAsChipsThatClearThem() =
        historyTest { model, _, _ ->
            awaitText("Commits (3)")

            onNodeWithText("Filters…").performClick()
            awaitText("Filter history")
            field("Path").performTextInput("a.txt")
            field("Since").performTextInput("yesterday")
            onNodeWithText("Apply filters").performClick()
            awaitText("Error: ${HistoryModel.DATE_FORMAT_HINT}")

            assertEquals("", model.query.value.path)
            onNode(hasSetTextAction() and hasText("yesterday")).performTextClearance()
            onNodeWithText("Apply filters").performClick()

            awaitText("Path: a.txt ✕")
            awaitText("Commits (2)")
            onAllNodesWithText("second").assertCountEquals(0)

            onNodeWithText("Path: a.txt ✕").performClick()
            awaitText("Commits (3)")
        }

    @Test
    fun aSearchWithoutMatchesOffersToClearIt() =
        historyTest { _, _, _ ->
            awaitText("Commits (3)")

            field(SEARCH).performTextInput("no such commit")

            awaitText("No commit matches these filters")
            awaitText("Search: no such commit ✕")
            onNodeWithText("Clear all filters").performClick()
            awaitText("Commits (3)")
        }

    @Test
    fun theContextMenuComparesTwoCommits() =
        historyTest { model, _, hashes ->
            pick(hashes[2])

            onNode(row(hashes[0])).performMouseInput { rightClick() }
            awaitText("Compare with selected commit")
            onNodeWithText("Compare with selected commit").performClick()

            awaitText("Comparing ${short(hashes[0])} with ${short(hashes[2])}")
            awaitText("Changed files (2)")
            onNodeWithText("Stop comparing").performClick()
            awaitText("Commit ${hashes[2]}")
            assertEquals(listOf(hashes[2]), model.selection.value)
        }

    @Test
    fun tagOpensTheTagFormWithTheCommitAsTarget() =
        historyTest { _, _, hashes ->
            pick(hashes[2])

            onNodeWithText("Tag…").performClick()

            awaitText("Create a tag")
            awaitText(hashes[2])
        }

    @Test
    fun copyHashAndOpenOnHostActOnTheShownCommit() =
        workspaceUiTest { workspace, repo ->
            val hashes = threeCommits(repo)
            repo.git("remote", "add", "origin", "https://example.com/team/project.git")
            val copied = mutableListOf<String>()
            val model = HistoryModel(workspace)
            setKeelContent(copied = copied) { HistoryScreen(model) }
            pick(hashes[2])

            onNodeWithText("Copy hash").performClick()

            assertEquals(listOf(hashes[2]), copied)
            awaitText("Open on host")
            // Without a Tags model in the window there is no form to hand the commit to.
            onAllNodesWithText("Tag…").assertCountEquals(0)
        }

    private fun historyTest(
        block: suspend ComposeUiTest.(model: HistoryModel, repo: TempRepo, hashes: List<String>) -> Unit,
    ) = workspaceUiTest { workspace, repo ->
        val hashes = threeCommits(repo)
        val tags = TagsModel(workspace)
        val model = HistoryModel(workspace, tags)
        setKeelContent {
            HistoryScreen(model)
            HistoryDialogs(model)
            TagsDialogs(tags)
        }
        block(model, repo, hashes)
    }

    private fun threeCommits(repo: TempRepo): List<String> =
        listOf(
            repo.commit("first", "a.txt" to "one\n"),
            repo.commit("second", "b.txt" to "two\n"),
            repo.commit("third", "a.txt" to "uno\n"),
        )

    private fun short(hash: String): String = hash.take(Commit.SHORT_HASH_LENGTH)

    private fun row(hash: String) = hasContentDescription("Commit ${short(hash)},", substring = true)

    private fun ComposeUiTest.pick(hash: String) {
        awaitText("Commits (3)")
        onNode(row(hash)).performClick()
        awaitText("Commit $hash")
    }

    private companion object {
        const val SEARCH = "Search message, author or hash"
    }
}
