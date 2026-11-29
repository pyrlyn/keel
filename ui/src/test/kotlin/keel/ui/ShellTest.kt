package keel.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.waitUntilAtLeastOneExists
import keel.core.ChromeText
import keel.core.Destination
import keel.core.Workspace
import keel.git.OperationKind
import keel.git.testing.TempRepo
import java.time.Instant
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

@OptIn(ExperimentalTestApi::class)
class ShellTest {
    private class Calls {
        val made = mutableListOf<String>()
        val sync = SyncControls(null, { made += "fetch" }, { made += "pull" }, { made += "push" })
        val actions =
            ShellActions({ made += "picker" }, { made += "branch" }, { made += "palette" }, { made += "activity" })
    }

    @Composable
    private fun Shell(
        workspace: Workspace,
        calls: Calls = Calls(),
        sync: SyncControls = calls.sync,
    ) = WorkspaceShell(workspace, sync, calls.actions) { Text("screen body") }

    private fun TempRepo.startConflictingMerge() {
        commit("base", "a.txt" to "base\n")
        git("switch", "--create", "topic")
        commit("theirs", "a.txt" to "theirs\n")
        git("switch", TempRepo.DEFAULT_BRANCH)
        commit("ours", "a.txt" to "ours\n")
        runCatching { git("merge", "topic") }
    }

    @Test
    fun showsTheRepositoryItsBranchAndHowItStandsAgainstTheUpstream() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.write("b.txt", "new\n")
            setKeelContent { Shell(workspace) }
            workspace.refreshAsync()

            waitUntilAtLeastOneExists(
                hasContentDescription("Current branch: ${TempRepo.DEFAULT_BRANCH}. Switch branch"),
                UI_WAIT.inWholeMilliseconds,
            )
            onNodeWithContentDescription("Repository ${workspace.repository.name}").assertExists()
            onNodeWithText(ChromeText.NO_UPSTREAM).assertExists()
            onNodeWithText(ChromeText.NEVER_FETCHED).assertExists()
            onNodeWithText("screen body").assertExists()
            onNode(hasContentDescription("Changes, 1 changed files", substring = true)).assertIsSelected()
        }

    @Test
    fun saysWhenTheLastFetchWas() =
        workspaceUiTest { workspace, _ ->
            val sync = SyncControls(Instant.now(), {}, {}, {})
            setKeelContent { Shell(workspace, sync = sync) }

            awaitText("Fetched just now")
        }

    @Test
    fun theChromeButtonsReachSyncTheSwitcherThePaletteAndTheActivityList() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val calls = Calls()
            setKeelContent { Shell(workspace, calls) }
            workspace.refreshAsync()
            awaitText(ChromeText.NO_UPSTREAM)

            listOf("Fetch", "Pull", "Push", "Repositories", "Commands", ACTIVITY_TITLE).forEach {
                onNodeWithText(it).performClick()
            }
            onNodeWithContentDescription("Current branch: ${TempRepo.DEFAULT_BRANCH}. Switch branch").performClick()

            assertEquals(listOf("fetch", "pull", "push", "picker", "palette", "activity", "branch"), calls.made)
        }

    @Test
    fun theSidebarLeadsToEverySection() =
        workspaceUiTest { workspace, _ ->
            setKeelContent { Shell(workspace) }

            onNode(hasContentDescription("History", substring = true)).performClick()
            assertIs<Destination.History>(workspace.destination.value)
            onNode(hasContentDescription("History", substring = true)).assertIsSelected()

            onNode(hasContentDescription("Tags", substring = true)).performClick()
            assertEquals(Destination.Tags, workspace.destination.value)
        }

    @Test
    fun anOperationInProgressStaysAnnouncedOnEveryScreenWithAWayToTheResolver() =
        workspaceUiTest { workspace, repo ->
            repo.startConflictingMerge()
            setKeelContent { Shell(workspace) }
            workspace.refreshAsync()

            awaitText("Warning: Merge in progress")
            awaitText("1 file with conflicts", substring = true)
            workspace.navigate(Destination.Tags)
            onNodeWithText("Warning: Merge in progress").assertExists()

            onNodeWithText(OPEN_RESOLVER).performClick()
            assertEquals(Destination.Operation(OperationKind.Merge), workspace.destination.value)
        }

    @OptIn(ExperimentalPathApi::class)
    @Test
    fun aStatusThatCannotBeReadIsReportedWithRetryAndNavigationStaysUsable() =
        workspaceUiTest { workspace, repo ->
            repo.root.resolve(".git").deleteRecursively()
            setKeelContent { Shell(workspace) }
            workspace.refreshAsync()

            awaitText("Retry")
            onNode(hasContentDescription("Branches", substring = true)).performClick()
            assertEquals(Destination.Branches, workspace.destination.value)
        }
}
