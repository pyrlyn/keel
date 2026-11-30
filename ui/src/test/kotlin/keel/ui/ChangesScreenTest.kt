package keel.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.waitUntilDoesNotExist
import keel.core.ChangeFilter
import keel.core.ChangesModel
import keel.core.Destination
import keel.core.KeyAction
import keel.git.ChangeArea
import keel.git.testing.TempRepo
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ChangesScreenTest {
    /** Stands in for the operating system and remembers what it was asked to open. */
    private class OpenRecorder : DesktopActions {
        val opened = mutableListOf<Path>()

        override suspend fun pickFolder(title: String): Path? = null

        override fun reveal(path: Path) = Unit

        override fun open(
            path: Path,
            editor: String?,
        ) {
            // `+=` would add the path's segments one by one: a Path is an Iterable of Paths.
            opened.add(path)
        }

        override fun browse(url: String) = Unit
    }

    private fun ComposeUiTest.show(
        model: ChangesModel,
        keys: KeyDispatcher = KeyDispatcher(),
        desktop: DesktopActions = NoDesktop,
    ) = setKeelContent(keys) {
        CompositionLocalProvider(LocalDesktop provides desktop) {
            ChangesScreen(model)
            ChangesDialogs(model)
        }
    }

    private fun ComposeUiTest.press(
        keys: KeyDispatcher,
        action: KeyAction,
    ) = runOnIdle { assertTrue(keys.dispatch(action.shortcut), "${action.title} was not handled") }

    private fun TempRepo.changeA() {
        commit("first", "a.txt" to "one\n")
        write("a.txt", "two\n")
    }

    /** Null while Git is replacing the file, which a waiting test must survive. */
    private fun TempRepo.text(path: String): String? = runCatching { read(path) }.getOrNull()

    private fun TempRepo.staged(): List<String> =
        git("diff", "--cached", "--name-only").lines().filter { it.isNotBlank() }

    @Test
    fun stagesAndUnstagesTheSelectedFileFromItsRow() =
        workspaceUiTest { workspace, repo ->
            repo.changeA()
            show(ChangesModel(workspace))

            awaitText("Unstaged (1)")
            awaitText("Stage hunk")
            onNodeWithText("Stage").performClick()

            await { repo.staged() == listOf("a.txt") }
            awaitText("Staged (1)")
            awaitText("1 file staged: a.txt")
            awaitText("Unstage")
            onNodeWithText("Unstage").performClick()

            await { repo.staged().isEmpty() }
            awaitText("Unstaged (1)")
        }

    @Test
    fun commitsTheStagedChangesFromTheDockedComposer() =
        workspaceUiTest { workspace, repo ->
            repo.changeA()
            repo.git("add", "a.txt")
            val model = ChangesModel(workspace)
            show(model)

            awaitText("1 file staged: a.txt")
            onNodeWithText("Subject").performTextInput("Change a")
            await { model.commit.availability().enabled }
            onNodeWithText("Commit").performClick()

            await { repo.git("log", "-1", "--format=%s").trim() == "Change a" }
            awaitText("No local changes")
            await {
                model.commit.form.value.subject
                    .isEmpty()
            }
        }

    @Test
    fun aCleanTreeOffersHistoryAndRemotes() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            show(ChangesModel(workspace))

            awaitText("No local changes")
            onNodeWithText("Open Remotes").assertExists()
            onNodeWithText("Open History").performClick()

            await { workspace.destination.value == Destination.History() }
        }

    @Test
    fun aCleanTreeOffersPullWhenItIsWiredIn() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            var pulled = 0
            show(ChangesModel(workspace, onPull = { pulled++ }))

            awaitText("No local changes")
            onNodeWithText("Pull").performClick()

            await { pulled == 1 }
        }

    @Test
    fun discardingAFileIsConfirmedAndCanBeCancelled() =
        workspaceUiTest { workspace, repo ->
            repo.changeA()
            val model = ChangesModel(workspace)
            show(model)

            awaitText("Discard")
            onNodeWithText("Discard").performClick()
            awaitText("Discard changes?")
            awaitText("Unstaged changes in a.txt will be thrown away. Git cannot bring this back.")
            onNodeWithText("Cancel").performClick()
            await { model.dialog.value == null }
            assertEquals("two\n", repo.read("a.txt"))

            onNodeWithText("Discard").performClick()
            awaitText("Discard changes?")
            onNodeWithText("Discard changes").performClick()

            await { repo.text("a.txt") == "one\n" }
            awaitText("No local changes")
        }

    @Test
    fun discardingAHunkFromTheDiffIsConfirmedToo() =
        workspaceUiTest { workspace, repo ->
            repo.changeA()
            show(ChangesModel(workspace))

            awaitText("Discard hunk")
            onNodeWithText("Discard hunk").performClick()
            awaitText("Discard the selected changes?")
            assertEquals("two\n", repo.read("a.txt"))
            onNodeWithText("Discard changes").performClick()

            await { repo.text("a.txt") == "one\n" }
        }

    @Test
    fun movesAndStagesFromTheKeyboardButNotWhileTyping() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n", "b.txt" to "one\n")
            repo.write("a.txt", "two\n")
            repo.write("b.txt", "two\n")
            val model = ChangesModel(workspace)
            val keys = KeyDispatcher()
            show(model, keys)
            awaitText("Unstaged (2)")
            await { model.selected.value?.path == "a.txt" }

            press(keys, KeyAction.NextFile)
            await { model.selected.value?.path == "b.txt" }
            runOnIdle { assertFalse(keys.dispatch(KeyAction.NextFile.shortcut)) }
            press(keys, KeyAction.PreviousFile)
            await { model.selected.value?.path == "a.txt" }

            keys.typing = true
            runOnIdle { assertFalse(keys.dispatch(KeyAction.Stage.shortcut)) }
            keys.typing = false
            press(keys, KeyAction.Stage)
            await { repo.staged() == listOf("a.txt") }
            await { model.selected.value?.area == ChangeArea.Staged }

            press(keys, KeyAction.Unstage)
            await { repo.staged().isEmpty() }
        }

    @Test
    fun filtersTheListByStateAndPath() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n", "b.txt" to "one\n")
            repo.write("a.txt", "two\n")
            repo.write("b.txt", "two\n")
            repo.git("add", "b.txt")
            val model = ChangesModel(workspace)
            show(model)
            awaitText("Unstaged (1)")
            awaitText("Staged (1)")

            onNodeWithText(ChangeFilter.Staged.label).performClick()
            waitUntilDoesNotExist(hasText("Unstaged (1)"), UI_WAIT.inWholeMilliseconds)
            onNodeWithText("Staged (1)").assertExists()

            onNodeWithText("Filter by path").performTextInput("no such file")
            awaitText("No matching files")
        }

    @Test
    fun stageAllStagesEverythingListed() =
        workspaceUiTest { workspace, repo ->
            repo.changeA()
            repo.write("new.txt", "new\n")
            show(ChangesModel(workspace))
            awaitText("Untracked (1)")

            onNodeWithText("Stage all").performClick()

            await { repo.staged() == listOf("a.txt", "new.txt") }
            awaitText("Staged (2)")
            awaitText("2 files staged: a.txt, new.txt")
        }

    @Test
    fun doubleClickOpensTheFileOutsideKeel() =
        workspaceUiTest { workspace, repo ->
            repo.changeA()
            val desktop = OpenRecorder()
            show(ChangesModel(workspace), desktop = desktop)
            awaitText("Unstaged (1)")

            onNode(hasContentDescription("a.txt, Modified, Unstaged")).performMouseInput { doubleClick() }

            await { desktop.opened == listOf(repo.root.resolve("a.txt")) }
        }

    @Test
    fun aRepositoryThatCannotBeReadShowsTheErrorWithARetry() =
        workspaceUiTest { workspace, repo ->
            repo.root
                .resolve(".git")
                .toFile()
                .deleteRecursively()
            show(ChangesModel(workspace))

            awaitText("Error: ", substring = true)
            onNodeWithText("Retry").assertExists()
        }
}
