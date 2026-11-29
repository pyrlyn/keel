package keel.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import keel.core.DiffModel
import keel.core.Shortcut
import keel.git.DiffTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class DiffPaneTest {
    @Test
    fun stagesTheHunkFromItsHeader() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\ntwo\n")
            repo.write("a.txt", "one\nTWO\n")
            val model = DiffModel(workspace)
            setKeelContent { DiffPane(model) }
            model.show(DiffTarget.Worktree("a.txt"))

            awaitText("Stage hunk")
            onNodeWithText("Stage hunk").performClick()

            await { repo.git("diff", "--cached", "--name-only").trim() == "a.txt" }
        }

    @Test
    fun saysWhenThereIsNothingSelected() =
        workspaceUiTest { workspace, _ ->
            setKeelContent { DiffPane(DiffModel(workspace)) }
            awaitText("No file selected")
        }

    @Test
    fun togglesSplitViewFromTheKeyboardButNotWhileTyping() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.write("a.txt", "two\n")
            val model = DiffModel(workspace)
            val keys = KeyDispatcher()
            setKeelContent(keys) { DiffPane(model) }
            model.show(DiffTarget.Worktree("a.txt"))
            awaitText("Stage hunk")
            val split = model.view.value.split

            keys.typing = true
            assertFalse(keys.dispatch(Shortcut("D")))
            assertEquals(split, model.view.value.split)

            keys.typing = false
            assertTrue(keys.dispatch(Shortcut("D")))
            assertEquals(!split, model.view.value.split)
        }
}
