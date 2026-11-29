package keel.ui

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.waitUntilExactlyOneExists
import keel.core.Destination
import keel.core.KeyAction
import keel.core.StashDialog
import keel.core.StashModel
import keel.git.testing.TempRepo
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class StashScreenTest {
    private fun ComposeUiTest.show(
        model: StashModel,
        keys: KeyDispatcher = KeyDispatcher(),
    ) = setKeelContent(keys) {
        StashScreen(model)
        StashDialogs(model)
    }

    private fun ComposeUiTest.press(
        keys: KeyDispatcher,
        action: KeyAction,
    ) = runOnIdle { assertTrue(keys.dispatch(action.shortcut), "${action.title} was not handled") }

    /** Stashes a change to a.txt under [message], leaving the tree clean. */
    private fun TempRepo.stash(message: String) {
        write("a.txt", contentOf(message))
        git("stash", "push", "--message", message)
    }

    /** What [stash] puts into a.txt: distinct from the message, so the diff is told apart from the list. */
    private fun contentOf(message: String) = "text of $message\n"

    /** Null while Git is replacing the file, which a waiting test must survive. */
    private fun TempRepo.text(path: String): String? = runCatching { read(path) }.getOrNull()

    /** Null while Git is rewriting the stash ref, for the same reason as [text]. */
    private fun TempRepo.stashCount(): Int? =
        runCatching { git("stash", "list").lines().count { it.isNotBlank() } }.getOrNull()

    private fun row(ref: String) = hasContentDescription("$ref, ", substring = true)

    @Test
    fun listsTheStashesPreviewsTheSelectedOneAndAppliesIt() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stash("older")
            repo.stash("newer")
            val model = StashModel(workspace)
            show(model)

            awaitText("stash@{0}")
            awaitText("stash@{1}")
            awaitText("Files (1)")
            awaitText("text of newer")

            onNode(row("stash@{1}")).performClick()
            await { model.selected.value?.message == "older" }
            awaitText("text of older")
            onNodeWithText("Apply").performClick()

            await { repo.text("a.txt") == contentOf("older") }
            assertEquals(2, repo.stashCount())
        }

    @Test
    fun withNoStashesAndACleanTreeThereIsNothingToCreate() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            show(StashModel(workspace))

            awaitText("No stashes")
            awaitText(StashModel.NOTHING_TO_STASH)
            onNodeWithText("Create stash").assertIsNotEnabled()
        }

    @Test
    fun createsAStashWithAMessageAndTheUntrackedFiles() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.write("a.txt", "two\n")
            repo.write("new.txt", "new\n")
            show(StashModel(workspace))
            awaitText("No stashes")

            onNodeWithText("Create stash").performClick()
            awaitText("Stash changes")
            onNodeWithText("Message (optional)").performTextInput("work in progress")
            onNodeWithContentDescription("Include untracked files").performClick()
            onNodeWithText("Stash").performClick()

            await { repo.stashCount() == 1 }
            await { repo.text("a.txt") == "one\n" && !Files.exists(repo.root.resolve("new.txt")) }
            awaitText("Files (2)")
            assertTrue(repo.git("stash", "list").contains("work in progress"))
        }

    @Test
    fun stashingIgnoredFilesIsConfirmedSeparately() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n", ".gitignore" to "build/\n")
            repo.write("a.txt", "two\n")
            repo.write("build/out.txt", "built\n")
            val model = StashModel(workspace)
            show(model)
            awaitText("No stashes")

            onNodeWithText("Create stash").performClick()
            awaitText("Stash changes")
            onNodeWithContentDescription(INCLUDE_IGNORED).performClick()
            onNodeWithText("Stash").performClick()
            awaitText("Stash ignored files too?")
            assertEquals(0, repo.stashCount())
            onNodeWithText("Cancel").performClick()
            await { model.dialog.value == null }
            assertTrue(Files.exists(repo.root.resolve("build/out.txt")))

            onNodeWithText("Create stash").performClick()
            awaitText("Stash changes")
            onNodeWithContentDescription(INCLUDE_IGNORED).performClick()
            onNodeWithText("Stash").performClick()
            awaitText("Stash ignored files too?")
            onNodeWithText("Stash everything").performClick()

            await { repo.stashCount() == 1 && !Files.exists(repo.root.resolve("build/out.txt")) }
        }

    @Test
    fun droppingAStashIsConfirmedAndCanBeCancelled() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stash("doomed")
            val model = StashModel(workspace)
            show(model)
            awaitText("stash@{0}")

            onNodeWithText("Drop…").performClick()
            awaitText("Drop stash@{0}?")
            awaitText("stash@{0}: doomed will be deleted together with the changes it holds.")
            onNodeWithText("Cancel").performClick()
            await { model.dialog.value == null }
            assertEquals(1, repo.stashCount())

            onNodeWithText("Drop…").performClick()
            awaitText("Drop stash@{0}?")
            onNodeWithText("Drop stash").performClick()

            await { repo.stashCount() == 0 }
            awaitText("No stashes")
        }

    @Test
    fun poppingAStashIsConfirmedAndRemovesIt() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stash("popped")
            show(StashModel(workspace))
            awaitText("stash@{0}")

            onNodeWithText("Pop…").performClick()
            awaitText("Pop stash@{0}?")
            assertEquals("one\n", repo.read("a.txt"))
            onNodeWithText("Pop stash").performClick()

            await { repo.text("a.txt") == contentOf("popped") && repo.stashCount() == 0 }
            awaitText("No stashes")
        }

    @Test
    fun theKeyboardMovesAppliesDropsAndCreates() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stash("older")
            repo.stash("newer")
            val model = StashModel(workspace)
            val keys = KeyDispatcher()
            show(model, keys)
            awaitText("stash@{1}")
            await { model.selected.value?.ref == "stash@{0}" }

            // Nothing to stash on a clean tree, so the shortcut is left for whoever else wants it.
            runOnIdle { assertFalse(keys.dispatch(KeyAction.CreateStash.shortcut)) }
            runOnIdle { assertFalse(keys.dispatch(KeyAction.PreviousStash.shortcut)) }
            press(keys, KeyAction.NextStash)
            await { model.selected.value?.ref == "stash@{1}" }
            press(keys, KeyAction.PreviousStash)
            await { model.selected.value?.ref == "stash@{0}" }

            press(keys, KeyAction.DropStash)
            awaitText("Drop stash@{0}?")
            // An open dialog owns the keyboard: Return must not apply the stash behind it.
            runOnIdle { assertFalse(keys.dispatch(KeyAction.ApplyStash.shortcut)) }
            onNodeWithText("Cancel").performClick()
            await { model.dialog.value == null }
            assertEquals(2, repo.stashCount())

            press(keys, KeyAction.ApplyStash)
            await { repo.text("a.txt") == contentOf("newer") }
            assertEquals(2, repo.stashCount())

            waitUntilExactlyOneExists(hasText("Create stash") and isEnabled(), UI_WAIT.inWholeMilliseconds)
            press(keys, KeyAction.CreateStash)
            awaitText("Stash changes")
            assertEquals(StashDialog.Create, model.dialog.value)
        }

    @Test
    fun aConflictingApplyPointsAtTheResolver() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stash("stashed")
            repo.commit("moved on", "a.txt" to "committed\n")
            show(StashModel(workspace))
            awaitText("stash@{0}")

            onNodeWithText("Apply").performClick()

            awaitText("Warning: Applying stash@{0} left conflicts.")
            awaitText(StashModel.CONFLICTS_BLOCK_STASH)
            onNodeWithText("Create stash").assertIsNotEnabled()
            assertEquals(1, repo.stashCount())
            onNodeWithText("Open resolver").performClick()

            await { workspace.destination.value == Destination.Operation() }
        }

    @Test
    fun createsABranchFromAStashOnceTheNameIsValid() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stash("for a branch")
            show(StashModel(workspace))
            awaitText("stash@{0}")

            onNodeWithText("Branch from stash…").performClick()
            awaitText("Branch from stash@{0}")
            onNodeWithText("Create branch").assertIsNotEnabled()
            onNodeWithText("Branch name").performTextInput("not a name")
            awaitText("Error: ", substring = true)
            onNodeWithText("Create branch").assertIsNotEnabled()
            onNodeWithText("Branch name").performTextReplacement("from-stash")
            waitUntilExactlyOneExists(hasText("Create branch") and isEnabled(), UI_WAIT.inWholeMilliseconds)
            onNodeWithText("Create branch").performClick()

            await { repo.git("branch", "--show-current").trim() == "from-stash" }
            await { repo.text("a.txt") == contentOf("for a branch") && repo.stashCount() == 0 }
        }

    @Test
    fun aRepositoryThatCannotBeReadShowsTheErrorWithARetry() =
        workspaceUiTest { workspace, repo ->
            repo.root
                .resolve(".git")
                .toFile()
                .deleteRecursively()
            show(StashModel(workspace))

            awaitText("Error: ", substring = true)
            onNodeWithText("Retry").assertExists()
        }

    private companion object {
        const val INCLUDE_IGNORED = "Include ignored files (rarely needed; asks again)"
    }
}
