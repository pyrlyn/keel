package keel.ui

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import keel.core.Destination
import keel.core.Keys
import keel.core.Shortcut
import keel.core.TagsModel
import keel.git.testing.TempRepo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class TagsScreenTest {
    @Test
    fun anEmptyRepositoryInvitesTheFirstTagAndExplainsTheTwoKinds() =
        tagsTest { _, _, _ ->
            awaitText("No tags yet")
            awaitText("A lightweight tag is only a name for a commit.", substring = true)

            onNodeWithText(CREATE).performClick()

            awaitText("Create a tag")
        }

    @Test
    fun createsAnAnnotatedTagThroughTheForm() =
        tagsTest { _, repo, _ ->
            awaitText("No tags yet")
            onNodeWithText(CREATE).performClick()
            awaitText("Create a tag")

            field("Tag name").performTextInput("v1")
            field("Message").performTextInput("First release")
            onNodeWithText("Create tag").performClick()

            await { tagNames(repo) == listOf("v1") }
            assertEquals("tag", repo.git("cat-file", "-t", "v1").trim())
            awaitText("First release")
            awaitText("Not signed")
        }

    @Test
    fun aRejectedFormKeepsTheMessageAndSaysWhatIsWrong() =
        tagsTest { _, repo, _ ->
            awaitText("No tags yet")
            onNodeWithText(CREATE).performClick()
            awaitText("Create a tag")

            field("Tag name").performTextInput("bad name")
            field("Message").performTextInput("Notes worth keeping")
            onNodeWithText("Create tag").performClick()

            awaitText("Error: \"bad name\" is not a valid tag name.")
            awaitText("Notes worth keeping")
            assertEquals(emptyList(), tagNames(repo))
        }

    @Test
    fun aLightweightTagNeedsNoMessage() =
        tagsTest { _, repo, _ ->
            awaitText("No tags yet")
            onNodeWithText(CREATE).performClick()
            awaitText("Create a tag")

            onNodeWithText("Lightweight").performClick()
            waitUntil { onAllNodesWithText("Message").fetchSemanticsNodes().isEmpty() }
            field("Tag name").performTextInput("mark")
            onNodeWithText("Create tag").performClick()

            await { tagNames(repo) == listOf("mark") }
            assertEquals("commit", repo.git("cat-file", "-t", "mark").trim())
            awaitText("A lightweight tag has no message, tagger or date of its own.")
        }

    @Test
    fun deleteAsksFirstAndOnlyThenRemovesTheTag() =
        tagsTest({ it.git("tag", "v1") }) { _, repo, _ ->
            awaitText(HISTORY_LINK)

            onNodeWithText("Delete…").performClick()
            awaitText("Delete tag v1?")
            assertEquals(listOf("v1"), tagNames(repo))

            onNodeWithText("Delete tag").performClick()

            await { tagNames(repo).isEmpty() }
            awaitText("No tags yet")
        }

    @Test
    fun deletingATagThatIsOnTheRemoteAsksAgainBeforeTouchingTheRemote() =
        tagsTest({
            it.addBareRemote()
            it.git("tag", "v1")
            it.git("push", "origin", "v1")
        }) { _, repo, _ ->
            awaitText(HISTORY_LINK)
            onNodeWithText("Delete…").performClick()
            awaitText("Delete tag v1?")
            onNodeWithText("Delete tag").performClick()

            awaitText("Also delete v1 from origin?")
            assertTrue(repo.git("ls-remote", "--tags", "origin").contains("refs/tags/v1"))
            onNodeWithText("Delete from remote").performClick()

            await { repo.git("ls-remote", "--tags", "origin").isBlank() }
        }

    @Test
    fun pushIsConfirmedAndSendsTheTag() =
        tagsTest({
            it.addBareRemote()
            it.git("tag", "v1")
        }) { _, repo, _ ->
            awaitText(HISTORY_LINK)

            onNodeWithText("Push…").performClick()
            awaitText("Push tag v1 to origin?")
            onNodeWithText("Push").performClick()

            await { repo.git("ls-remote", "--tags", "origin").contains("refs/tags/v1") }
        }

    @Test
    fun checkoutWarnsAboutADetachedHeadAndCanCreateABranchInstead() =
        tagsTest({ it.git("tag", "v1") }) { _, repo, _ ->
            awaitText(HISTORY_LINK)

            onNodeWithText("Check out…").performClick()
            awaitText("Check out tag v1?")
            awaitText("detached HEAD", substring = true)
            onNodeWithText("Create branch…").performClick()
            awaitText("Create a branch")
            field("Branch name").performTextInput("release")
            onNodeWithText("Create branch").performClick()

            await { repo.git("rev-parse", "--abbrev-ref", "HEAD").trim() == "release" }
        }

    @Test
    fun theFilterNarrowsTheListAndCanBeCleared() =
        tagsTest({
            it.git("tag", "alpha")
            it.git("tag", "beta")
        }) { _, _, _ ->
            awaitText("Tags (2)")

            field("Filter tags").performTextInput("zzz")
            awaitText("No tag matches \"zzz\"")
            onAllNodesWithText("alpha").assertCountEquals(0)

            onNodeWithText("Clear filter").performClick()
            awaitText("Tags (2)")
        }

    @Test
    fun theKeyboardCreatesOpensAndDeletes() =
        tagsTest({ it.git("tag", "v1") }) { model, repo, keys ->
            awaitText(HISTORY_LINK)

            assertTrue(keys.dispatch(Shortcut(Keys.ENTER)))
            assertEquals(Destination.History(commit = repo.head()), model.workspace.destination.value)

            assertTrue(keys.dispatch(Shortcut(Keys.DELETE)))
            awaitText("Delete tag v1?")
            // A dialog owns the keyboard, so the screen's shortcuts are off until it closes.
            assertFalse(keys.dispatch(Shortcut("C")))
            onNodeWithText("Cancel").performClick()
            await { keys.modals == 0 }

            assertTrue(keys.dispatch(Shortcut("C")))
            awaitText("Create a tag")
            onNodeWithText("Cancel").performClick()
            await { keys.modals == 0 }

            assertTrue(keys.dispatch(Shortcut("/")))
            await { keys.typing }
            assertFalse(keys.dispatch(Shortcut("C")))
        }

    @Test
    fun copyNamePutsTheTagNameOnTheClipboard() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.git("tag", "v1")
            val copied = mutableListOf<String>()
            val model = TagsModel(workspace)
            setKeelContent(copied = copied) { TagsScreen(model) }
            awaitText(HISTORY_LINK)

            onNodeWithText("Copy name").performClick()

            assertEquals(listOf("v1"), copied)
        }

    private fun tagsTest(
        prepare: (TempRepo) -> Unit = {},
        block: suspend ComposeUiTest.(model: TagsModel, repo: TempRepo, keys: KeyDispatcher) -> Unit,
    ) = workspaceUiTest { workspace, repo ->
        repo.commit("first", "a.txt" to "one\n")
        prepare(repo)
        val model = TagsModel(workspace)
        val keys = KeyDispatcher()
        setKeelContent(keys) {
            TagsScreen(model)
            TagsDialogs(model)
        }
        block(model, repo, keys)
    }

    private fun tagNames(repo: TempRepo): List<String> = repo.git("tag", "--list").lines().filter { it.isNotBlank() }

    private companion object {
        const val CREATE = "Create tag…"
        const val HISTORY_LINK = "Show commit in History"
    }
}
