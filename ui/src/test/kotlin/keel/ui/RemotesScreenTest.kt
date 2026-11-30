package keel.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import keel.core.Platform
import keel.core.SyncModel
import keel.git.testing.TempRepo
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class RemotesScreenTest {
    @Test
    fun aRepositoryWithoutRemotesOffersOneActionAndSaysWhySyncIsOff() =
        remotesTest { _, _ ->
            awaitText("No remotes")

            awaitText("This repository only exists on this computer.", substring = true)
            awaitText(SyncModel.NO_REMOTES, substring = true)
            onNodeWithText("Fetch").assertIsNotEnabled()
            onNodeWithText("Pull").assertIsNotEnabled()
            onNodeWithText("Push").assertIsNotEnabled()
            awaitText("Nothing has run yet.", substring = true)
        }

    @Test
    fun addsARemoteThroughTheForm() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val url = repo.addBareRemote().toString()
            repo.git("remote", "remove", ORIGIN)
            workspace.refresh()
            val model = SyncModel(workspace)
            setKeelContent {
                RemotesScreen(model)
                SyncDialogs(model)
            }
            awaitText("No remotes")

            onNodeWithText(ADD).performClick()
            awaitText("Add a remote")
            field("Name").performTextInput(ORIGIN)
            field("URL").performTextInput(url)
            awaitEnabled("Add remote")
            onNodeWithText("Add remote").performClick()

            await { remoteNames(repo) == listOf(ORIGIN) }
            awaitText("Remotes (1)")
            awaitText("Fetch: $url")
        }

    @Test
    fun aNameThatIsTakenIsRefusedInTheForm() =
        remotesTest({ it.addBareRemote() }) { _, _ ->
            awaitText("Remotes (1)")
            onNodeWithText(ADD).performClick()
            awaitText("Add a remote")

            field("Name").performTextInput(ORIGIN)
            field("URL").performTextInput("https://example.invalid/repo.git")

            awaitText("Error:", substring = true)
            onNodeWithText("Add remote").assertIsNotEnabled()
        }

    @Test
    fun fetchAndPushRunAndShowTheirOutputInTheActivityLog() =
        remotesTest({
            it.addBareRemote()
            it.git("push", "-u", ORIGIN, "HEAD")
            it.commit("second", "a.txt" to "two\n")
        }) { _, repo ->
            awaitText("1 ahead", substring = true)
            awaitText("Never fetched")

            awaitEnabled("Fetch")
            onNodeWithText("Fetch").performClick()
            awaitText("Success: Fetch", substring = true)

            awaitEnabled("Push")
            onNodeWithText("Push").performClick()

            await { repo.git("ls-remote", ORIGIN).contains(repo.head()) }
            awaitText("Success: Push", substring = true)
            awaitText("Up to date", substring = true)
        }

    @Test
    fun theFirstPushAsksWhereToPublishAndCommandEnterConfirms() =
        remotesTest({ it.addBareRemote() }) { _, repo ->
            awaitText("No upstream: the branch has not been pushed yet.")
            awaitEnabled("Push")
            onNodeWithText("Push").performClick()

            awaitText("Publish $MAIN?")
            awaitFocused("Publish")
            val primary = if (Platform.current == Platform.Mac) Key.MetaLeft else Key.CtrlLeft
            onNodeWithText("Publish").performKeyInput { withKeyDown(primary) { pressKey(Key.Enter) } }

            await { repo.git("ls-remote", ORIGIN).contains(repo.head()) }
            awaitText("Upstream: $ORIGIN/$MAIN. Up to date.")
        }

    @Test
    fun removingARemoteAsksFirstAndStartsOnCancel() =
        remotesTest({ it.addBareRemote() }) { _, repo ->
            awaitText("Remotes (1)")

            onNodeWithText("Remove…").performClick()
            awaitText("Remove remote $ORIGIN?")
            awaitText("Your local branches and their commits are not deleted.", substring = true)
            awaitFocused("Cancel")
            assertEquals(listOf(ORIGIN), remoteNames(repo))

            onNodeWithText("Remove remote").performClick()

            await { remoteNames(repo).isEmpty() }
            awaitText("No remotes")
        }

    @Test
    fun editingARemoteChangesItsUrl() =
        remotesTest({ it.addBareRemote() }) { _, repo ->
            awaitText("Remotes (1)")
            onNodeWithText("Edit…").performClick()
            awaitText("Edit remote $ORIGIN")

            field("Fetch URL").performTextReplacement(MOVED)
            onNodeWithText("Save").performClick()

            await { repo.git("remote", "get-url", ORIGIN).trim() == MOVED }
            awaitText("Fetch: $MOVED")
        }

    @Test
    fun forcePushIsConfirmedAndExplainsTheLease() =
        remotesTest({
            it.addBareRemote()
            it.git("push", "-u", ORIGIN, "HEAD")
            it.git("commit", "--amend", "-m", "rewritten")
        }) { _, repo ->
            awaitText("1 ahead, 1 behind", substring = true)
            awaitEnabled(SyncModel.FORCE_PUSH)
            onNodeWithText(SyncModel.FORCE_PUSH).performClick()

            awaitText("Force push $MAIN to $ORIGIN?")
            awaitText("The lease is the safety catch", substring = true)
            awaitFocused("Cancel")
            onNodeWithText("Force push with lease").performClick()

            await { repo.git("ls-remote", ORIGIN).contains(repo.head()) }
        }

    @Test
    fun aDivergedPullAsksHowToCombineTheBranches() =
        remotesTest({
            val origin = it.addBareRemote()
            it.git("push", "-u", ORIGIN, "HEAD")
            val other = it.cloneOf(origin, "other")
            other.commit("theirs", "b.txt" to "theirs\n")
            other.git("push", ORIGIN, "HEAD")
            it.commit("ours", "c.txt" to "ours\n")
            it.git("fetch", ORIGIN)
        }) { _, repo ->
            awaitText("1 ahead, 1 behind", substring = true)
            awaitEnabled("Pull")
            onNodeWithText("Pull").performClick()

            awaitText("The branch has diverged. How should the pull combine it?")
            awaitFocused("Pull with merge")
            onNodeWithText("Pull with rebase").performClick()

            await { repo.git("log", "--format=%s").lines().take(2) == listOf("ours", "theirs") }
            awaitText("Success: Pull", substring = true)
        }

    private fun remotesTest(
        prepare: (TempRepo) -> Unit = {},
        block: suspend ComposeUiTest.(model: SyncModel, repo: TempRepo) -> Unit,
    ) = workspaceUiTest { workspace, repo ->
        repo.commit("first", "a.txt" to "one\n")
        prepare(repo)
        workspace.refresh()
        val model = SyncModel(workspace)
        setKeelContent {
            RemotesScreen(model)
            SyncDialogs(model)
        }
        block(model, repo)
    }

    private fun remoteNames(repo: TempRepo): List<String> = repo.git("remote").lines().filter { it.isNotBlank() }

    private companion object {
        const val ADD = "Add remote…"
        const val ORIGIN = "origin"
        const val MAIN = "main"
        const val MOVED = "https://example.invalid/moved.git"
    }
}
