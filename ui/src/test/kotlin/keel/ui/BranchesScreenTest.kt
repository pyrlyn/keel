package keel.ui

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import keel.core.BranchesModel
import keel.core.Destination
import keel.core.Keys
import keel.core.Shortcut
import keel.git.OperationKind
import keel.git.testing.TempRepo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class BranchesScreenTest {
    @Test
    fun aRepositoryWithoutCommitsExplainsWhyThereAreNoBranches() =
        workspaceUiTest { workspace, _ ->
            workspace.refresh()
            val model = BranchesModel(workspace)
            setKeelContent { BranchesScreen(model) }

            awaitText("has no commits yet", substring = true)
            awaitText("A branch exists once it has a commit.", substring = true)
            onAllNodesWithText(CREATE).assertCountEquals(0)

            onNodeWithText("Open Changes").performClick()

            assertEquals(Destination.Changes, workspace.destination.value)
        }

    @Test
    fun listsBranchesInGroupsAndSaysWhichOneIsCurrent() =
        branchesTest({ it.git("branch", FEATURE) }) { _, _, _ ->
            awaitText("Local (1)")

            awaitText("Current")
            awaitText("Current branch")
            awaitText(FEATURE)
            // The current branch cannot be checked out again or deleted, and the screen says why.
            onNodeWithText("Check out").assertIsNotEnabled()
            onNodeWithText("Delete…").assertIsNotEnabled()
            awaitText("This is the current branch. Switch to another branch first.")
        }

    @Test
    fun createsABranchThroughTheFormAndChecksItOut() =
        branchesTest { _, repo, _ ->
            awaitText(CREATE)
            onNodeWithText(CREATE).performClick()
            awaitText("Create a branch")

            field("Branch name").performTextInput("topic")
            awaitEnabled("Create branch")
            onNodeWithText("Create branch").performClick()

            await { currentBranch(repo) == "topic" }
            awaitText("Local (1)")
        }

    @Test
    fun aNameGitRejectsIsExplainedAndCannotBeConfirmed() =
        branchesTest { _, repo, _ ->
            awaitText(CREATE)
            onNodeWithText(CREATE).performClick()
            awaitText("Create a branch")

            field("Branch name").performTextInput("bad name")

            awaitText("Error:", substring = true)
            onNodeWithText("Create branch").assertIsNotEnabled()
            assertEquals(listOf(MAIN), branchNames(repo))
        }

    @Test
    fun checksOutTheSelectedBranch() =
        branchesTest({ it.git("branch", FEATURE) }) { _, repo, _ ->
            awaitText("Local (1)")
            onNodeWithText(FEATURE).performClick()
            awaitEnabled("Check out")

            onNodeWithText("Check out").performClick()

            await { currentBranch(repo) == FEATURE }
        }

    @Test
    fun deletingAnUnmergedBranchAsksFirstAndStartsOnCancel() =
        branchesTest({ it.unmergedFeature() }) { _, repo, _ ->
            awaitText("Local (1)")
            onNodeWithText(FEATURE).performClick()
            awaitEnabled("Delete…")

            onNodeWithText("Delete…").performClick()
            awaitText("Delete unmerged branch $FEATURE?")
            awaitFocused("Cancel")
            assertEquals(listOf(FEATURE, MAIN), branchNames(repo))

            onNodeWithText("Delete anyway").performClick()

            await { branchNames(repo) == listOf(MAIN) }
        }

    @Test
    fun deletingAMergedBranchIsConfirmedToo() =
        branchesTest({ it.git("branch", FEATURE) }) { _, repo, _ ->
            awaitText("Local (1)")
            onNodeWithText(FEATURE).performClick()
            awaitEnabled("Delete…")

            onNodeWithText("Delete…").performClick()
            awaitText("Delete branch $FEATURE?")
            onNodeWithText("Delete branch").performClick()

            await { branchNames(repo) == listOf(MAIN) }
        }

    @Test
    fun aCheckoutThatWouldOverwriteChangesOffersToStashThem() =
        branchesTest({
            it.unmergedFeature()
            it.write("a.txt", "dirty\n")
        }) { _, repo, _ ->
            awaitText("Local (1)")
            onNodeWithText(FEATURE).performClick()
            awaitEnabled("Check out")
            onNodeWithText("Check out").performClick()

            awaitText("Switch to $FEATURE with uncommitted changes?")
            assertEquals(MAIN, currentBranch(repo))
            awaitFocused("Stash and switch")
            onNodeWithText("Stash and switch").performClick()

            await { currentBranch(repo) == FEATURE }
            assertEquals(1, repo.git("stash", "list").lines().count { it.isNotBlank() })
        }

    @Test
    fun aRemoteBranchIsCheckedOutAsALocalBranchThatTracksIt() =
        branchesTest({
            it.addBareRemote()
            it.git("branch", FEATURE)
            it.git("push", "origin", FEATURE)
            it.git("branch", "-D", FEATURE)
        }) { _, repo, _ ->
            awaitText("Remote (1)")
            onNodeWithText("origin/$FEATURE").performClick()
            awaitText("Check out as a local branch…")
            onNodeWithText("Check out as a local branch…").performClick()

            awaitText("Check out origin/$FEATURE")
            awaitEnabled("Check out")
            onNodeWithText("Check out").performClick()

            await { currentBranch(repo) == FEATURE }
            assertEquals("origin/$FEATURE", repo.git("rev-parse", "--abbrev-ref", "$FEATURE@{upstream}").trim())
        }

    @Test
    fun renamesABranch() =
        branchesTest({ it.git("branch", FEATURE) }) { _, repo, _ ->
            awaitText("Local (1)")
            onNodeWithText(FEATURE).performClick()
            awaitEnabled("Delete…")
            onNodeWithText("Rename…").performClick()
            awaitText("Rename branch $FEATURE")

            field("New name").performTextReplacement("topic")
            awaitEnabled("Rename")
            onNodeWithText("Rename").performClick()

            await { branchNames(repo) == listOf(MAIN, "topic") }
        }

    @Test
    fun searchNarrowsTheListAndCanBeCleared() =
        branchesTest({ it.git("branch", FEATURE) }) { _, _, _ ->
            awaitText("Local (1)")

            field("Search branches").performTextInput("zzz")
            awaitText("No branch matches the search and filters")

            onNodeWithText("Clear search and filters").performClick()
            awaitText("Local (1)")
        }

    @Test
    fun mergeIntoCurrentOpensTheMergeSetupForTheBranch() =
        branchesTest({ it.git("branch", FEATURE) }) { model, _, _ ->
            awaitText("Local (1)")
            onNodeWithText(FEATURE).performClick()
            awaitEnabled("Merge into current…")

            onNodeWithText("Merge into current…").performClick()

            assertEquals(Destination.Operation(OperationKind.Merge, FEATURE), model.workspace.destination.value)
        }

    @Test
    fun theKeyboardCreatesChecksOutDeletesAndSearches() =
        branchesTest({ it.git("branch", FEATURE) }) { _, repo, keys ->
            awaitText("Local (1)")
            // Enter on the current branch has nothing to do, so the key is left to whoever wants it.
            assertFalse(keys.dispatch(Shortcut(Keys.ENTER)))

            assertTrue(keys.dispatch(Shortcut("C")))
            awaitText("Create a branch")
            // A dialog owns the keyboard, so the screen's shortcuts are off until it closes.
            assertFalse(keys.dispatch(Shortcut(Keys.DELETE)))
            onNodeWithText("Cancel").performClick()
            await { keys.modals == 0 }

            onNodeWithText(FEATURE).performClick()
            awaitEnabled("Delete…")
            assertTrue(keys.dispatch(Shortcut(Keys.DELETE)))
            awaitText("Delete branch $FEATURE?")
            assertEquals(listOf(FEATURE, MAIN), branchNames(repo))
            onNodeWithText("Cancel").performClick()
            await { keys.modals == 0 }

            assertTrue(keys.dispatch(Shortcut(Keys.ENTER)))
            await { currentBranch(repo) == FEATURE }

            assertTrue(keys.dispatch(Shortcut("/")))
            await { keys.typing }
            assertFalse(keys.dispatch(Shortcut("C")))
        }

    private fun branchesTest(
        prepare: (TempRepo) -> Unit = {},
        block: suspend ComposeUiTest.(model: BranchesModel, repo: TempRepo, keys: KeyDispatcher) -> Unit,
    ) = workspaceUiTest { workspace, repo ->
        repo.commit("first", "a.txt" to "one\n")
        prepare(repo)
        workspace.refresh()
        val model = BranchesModel(workspace)
        val keys = KeyDispatcher()
        setKeelContent(keys) {
            BranchesScreen(model)
            BranchesDialogs(model)
        }
        block(model, repo, keys)
    }

    /** `feature` gets a commit of its own that rewrites `a.txt`, so it is unmerged and clashes with edits. */
    private fun TempRepo.unmergedFeature() {
        git("checkout", "-b", FEATURE)
        commit("theirs", "a.txt" to "two\n")
        git("checkout", MAIN)
    }

    private fun currentBranch(repo: TempRepo): String = repo.git("rev-parse", "--abbrev-ref", "HEAD").trim()

    private fun branchNames(repo: TempRepo): List<String> =
        repo
            .git("branch", "--format=%(refname:short)")
            .lines()
            .filter { it.isNotBlank() }
            .sorted()

    private companion object {
        const val CREATE = "Create branch…"
        const val MAIN = "main"
        const val FEATURE = "feature"
    }
}
