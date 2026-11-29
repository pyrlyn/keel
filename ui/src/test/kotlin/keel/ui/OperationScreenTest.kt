package keel.ui

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import keel.core.Destination
import keel.core.Keys
import keel.core.OperationModel
import keel.core.Shortcut
import keel.git.OperationKind
import keel.git.testing.TempRepo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class OperationScreenTest {
    @Test
    fun withNothingChosenTheFormWaitsAndCannotStart() =
        operationTest({ it.commit("first", FILE to "base\n") }) { _, _, _ ->
            awaitText("Merge or rebase")

            awaitText("Choose a branch to see what the merge would do.")
            onNodeWithText("Start merge").assertIsNotEnabled()

            onNodeWithText("Rebase").performClick()
            awaitText("Choose a branch to see what the rebase would do.")
            onNodeWithText("Start rebase").assertIsNotEnabled()
        }

    @Test
    fun aBranchWithNothingNewIsReportedAsUpToDate() =
        operationTest({
            it.commit("first", FILE to "base\n")
            it.git("branch", "same")
        }) { _, _, _ ->
            awaitText("Branches (1)")

            onNodeWithText("same").performClick()

            awaitText("Already up to date", substring = true)
            onNodeWithText("Start merge").assertIsNotEnabled()
        }

    @Test
    fun aTypedNameThatDoesNotExistIsExplainedInThePreview() =
        operationTest { _, _, _ ->
            awaitText("Merge or rebase")

            field("Branch to merge in").performTextInput("nowhere")

            awaitText("Error: No branch or commit named \"nowhere\"")
            onNodeWithText("Start merge").assertIsNotEnabled()
        }

    @Test
    fun aMergeIsPreviewedStartedResolvedAndConcluded() =
        operationTest { model, repo, _ ->
            awaitText("Branches (1)")
            onNodeWithText(FEATURE).performClick()
            awaitText("Conflicts are expected in 1 file", substring = true)
            awaitEnabled("Start merge")
            onNodeWithText("Start merge").performClick()

            awaitText("Merge in progress")
            awaitText("1 of 1 file still to resolve.")
            awaitText("Unresolved")
            awaitText("Conflict 1 of 1, selected")
            onNodeWithText("Continue").assertIsNotEnabled()

            onNodeWithText("Take theirs").performClick()
            await { repo.settled() == "theirs\n" }
            awaitText("No conflict markers are left in the result.")
            onNodeWithText("Mark resolved").performClick()
            awaitText("All conflicts are resolved.")
            awaitText("Resolved")

            field("Merge commit message").performTextReplacement("Merged by hand")
            awaitEnabled("Continue")
            onNodeWithText("Continue").performClick()

            await { model.workspace.operation.value == null && repo.subject() == "Merged by hand" }
            await { model.workspace.destination.value == Destination.History() }
        }

    @Test
    fun aRebaseStopsOnItsConflictAndCanSkipTheCommit() =
        operationTest { model, repo, _ ->
            awaitText("Branches (1)")
            onNodeWithText("Rebase").performClick()
            onNodeWithText(FEATURE).performClick()
            awaitEnabled("Start rebase")
            onNodeWithText("Start rebase").performClick()

            awaitText("Rebase in progress")
            // In a rebase the sides are the other way round, so the screen says what each one is.
            awaitText("Theirs is your commit that is being replayed", substring = true)

            onNodeWithText("Skip this commit").performClick()

            await { model.workspace.operation.value == null }
            assertEquals("theirs", repo.subject())
        }

    @Test
    fun abortAsksFirstStartsOnCancelAndPutsTheBranchBack() =
        conflictedTest { model, repo, _ ->
            awaitText("Merge in progress")

            onNodeWithText("Abort…").performClick()
            awaitText("Abort the merge?")
            awaitFocused("Cancel")
            assertTrue(repo.read(FILE).contains("<<<<<<<"))

            onNodeWithText("Abort merge").performClick()

            await { repo.settled() == "ours\n" }
            await { model.workspace.destination.value == Destination.Changes }
            awaitText("Merge or rebase")
        }

    @Test
    fun markingAFileResolvedWithMarkersInItAsksFirst() =
        conflictedTest { model, _, _ ->
            awaitText("Conflict 1 of 1, selected")

            onNodeWithText("Mark resolved").performClick()

            awaitText("Mark $FILE resolved with conflict markers in it?")
            awaitFocused("Cancel")
            onNodeWithText("Cancel").performClick()
            awaitText("1 of 1 file still to resolve.")
            assertEquals(1, model.resolver.unresolved)
        }

    @Test
    fun theResultCanBeEditedByHandAndSaved() =
        conflictedTest { _, repo, _ ->
            awaitText("Conflict 1 of 1, selected")

            field("Result of $FILE").performTextReplacement("by hand\n")
            awaitEnabled("Save result")
            onNodeWithText("Save result").performClick()

            await { repo.settled() == "by hand\n" }
            awaitText("No conflict markers are left in the result.")
        }

    @Test
    fun theKeyboardTakesASideMovesToAbortAndContinues() =
        conflictedTest { model, repo, keys ->
            awaitText("Conflict 1 of 1, selected")
            // With one file and one conflict there is nowhere to move, so the arrows are left alone.
            assertFalse(keys.dispatch(Shortcut(Keys.DOWN)))
            assertFalse(keys.dispatch(Shortcut(Keys.RIGHT)))

            assertTrue(keys.dispatch(Shortcut(Keys.ESCAPE)))
            awaitFocused("Abort…")
            assertTrue(repo.read(FILE).contains("<<<<<<<"))

            assertTrue(keys.dispatch(Shortcut("T")))
            await { repo.settled() == "theirs\n" }
            awaitText("No conflict markers are left in the result.")
            assertFalse(keys.dispatch(Shortcut("O")))

            onNodeWithText("Mark resolved").performClick()
            awaitText("All conflicts are resolved.")
            assertTrue(keys.dispatch(Shortcut(Keys.ENTER, primary = true)))

            await { model.workspace.operation.value == null && repo.parents() == 2 }
        }

    private fun operationTest(
        prepare: (TempRepo) -> Unit = { it.conflicting() },
        block: suspend ComposeUiTest.(model: OperationModel, repo: TempRepo, keys: KeyDispatcher) -> Unit,
    ) = workspaceUiTest { workspace, repo ->
        prepare(repo)
        workspace.refresh()
        val model = OperationModel(workspace)
        val keys = KeyDispatcher()
        setKeelContent(keys) {
            OperationScreen(model)
            OperationDialogs(model)
        }
        block(model, repo, keys)
    }

    /** Starts in the resolver: a merge of `feature` that stopped on its one conflict. */
    private fun conflictedTest(
        block: suspend ComposeUiTest.(model: OperationModel, repo: TempRepo, keys: KeyDispatcher) -> Unit,
    ) = operationTest { model, repo, keys ->
        model.setup(OperationKind.Merge, FEATURE).join()
        model.start().join()
        block(model, repo, keys)
    }

    /** `main` ("ours") and `feature` ("theirs") both rewrite the only line of the file. */
    private fun TempRepo.conflicting() {
        commit("first", FILE to "base\n")
        git("checkout", "-b", FEATURE)
        commit("theirs", FILE to "theirs\n")
        git("checkout", "main")
        commit("ours", FILE to "ours\n")
    }

    /** Git replaces the file while it works, so for a moment there may be none: null until it is back. */
    private fun TempRepo.settled(): String? = runCatching { read(FILE) }.getOrNull()

    private fun TempRepo.subject(): String = git("log", "-1", "--format=%s").trim()

    private fun TempRepo.parents(): Int = git("log", "-1", "--format=%P").trim().split(" ").size

    private companion object {
        const val FILE = "a.txt"
        const val FEATURE = "feature"
    }
}
