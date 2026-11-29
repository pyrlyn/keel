package keel.ui

import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.waitUntilDoesNotExist
import androidx.compose.ui.unit.dp
import keel.core.CommitDialog
import keel.core.CommitForm
import keel.core.CommitModel
import keel.core.Destination
import keel.core.KeyAction
import keel.core.Workspace
import keel.git.testing.TempRepo
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Less than the composer's fields need, as in a small window. */
private val SHORT_COMPOSER = 200.dp

@OptIn(ExperimentalTestApi::class)
class CommitComposerTest {
    private suspend fun ComposeUiTest.show(
        workspace: Workspace,
        keys: KeyDispatcher = KeyDispatcher(),
    ): CommitModel {
        workspace.refresh()
        val model = CommitModel(workspace)
        model.load().join()
        setKeelContent(keys) {
            CommitComposer(model)
            CommitDialogs(model)
        }
        return model
    }

    private fun ComposeUiTest.press(
        keys: KeyDispatcher,
        action: KeyAction,
    ) = runOnIdle { assertTrue(keys.dispatch(action.shortcut), "${action.title} was not handled") }

    /** Commits a.txt and stages a change to it. */
    private fun TempRepo.stageA() {
        commit("first", "a.txt" to "one\n")
        write("a.txt", "two\n")
        git("add", "a.txt")
    }

    private fun TempRepo.subject(): String = git("log", "-1", "--format=%s").trim()

    private fun TempRepo.message(): String = git("log", "-1", "--format=%B").trim()

    @Test
    fun commitStaysInViewWhenTheComposerIsShorterThanItsForm() =
        workspaceUiTest { workspace, repo ->
            repo.stageA()
            workspace.refresh()
            val model = CommitModel(workspace)
            model.load().join()
            setKeelContent { CommitComposer(model, Modifier.height(SHORT_COMPOSER)) }

            awaitText("1 file staged: a.txt")
            onNodeWithText("Commit").assertIsDisplayed()
        }

    @Test
    fun commitsTheStagedChangesWithSubjectAndDescription() =
        workspaceUiTest { workspace, repo ->
            repo.stageA()
            val model = show(workspace)

            awaitText("1 file staged: a.txt")
            awaitText(CommitModel.EMPTY_SUBJECT)
            onNodeWithText("Commit").assertIsNotEnabled()
            onNodeWithText("Subject").performTextInput("Change a")
            onNodeWithText("Description (optional)").performTextInput("Because two is more.")
            awaitText("8 of ${CommitForm.SUBJECT_RECOMMENDED} recommended characters.")
            onNodeWithText("Commit").performClick()

            await { repo.subject() == "Change a" }
            assertEquals("Change a\n\nBecause two is more.", repo.message())
            awaitText("No files staged")
            await {
                model.form.value.subject
                    .isEmpty() && model.committed.value == 1
            }
        }

    @Test
    fun withNothingStagedCommitIsOffAndStageAllAndCommitIsOffered() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.write("a.txt", "two\n")
            show(workspace)

            awaitText("No files staged")
            onNodeWithText("Subject").performTextInput("Everything")
            awaitText("Warning: ${CommitModel.NOTHING_STAGED}")
            onNodeWithText("Commit").assertIsNotEnabled()
            onNodeWithText("Stage all and commit").performClick()

            await { repo.subject() == "Everything" }
            await { repo.git("status", "--porcelain").isBlank() }
        }

    @Test
    fun amendingAPublishedCommitAsksFirst() =
        workspaceUiTest { workspace, repo ->
            val published = repo.commit("first", "a.txt" to "one\n")
            repo.addBareRemote()
            repo.git("push", "origin", TempRepo.DEFAULT_BRANCH)
            val model = show(workspace)

            onNodeWithContentDescription("Amend last commit").performClick()
            await { model.form.value.amend && model.form.value.subject == "first" }
            awaitText("Warning: ${CommitModel.AMEND_PUBLISHED}")
            onNodeWithText("Subject").performTextReplacement("reworded")
            onNodeWithText("Amend commit").performClick()

            awaitText("Amend a published commit?")
            onNodeWithText("Cancel").performClick()
            await { model.dialog.value == null }
            assertEquals(published, repo.head())

            onNodeWithText("Amend commit").performClick()
            await { model.dialog.value is CommitDialog.AmendPublished }
            onNodeWithText("Amend anyway").performClick()

            await { repo.subject() == "reworded" }
        }

    @Test
    fun amendIsOffBeforeTheFirstCommit() =
        workspaceUiTest { workspace, _ ->
            show(workspace)

            awaitText(CommitModel.NOTHING_TO_AMEND)
            onNodeWithContentDescription("Amend last commit").assertIsNotEnabled()
        }

    @Test
    fun theKeyboardCommitsAmendsAndCollapses() =
        workspaceUiTest { workspace, repo ->
            repo.stageA()
            val keys = KeyDispatcher()
            val model = show(workspace, keys)
            awaitText("1 file staged: a.txt")

            press(keys, KeyAction.Commit)
            awaitText("Error: ${CommitModel.EMPTY_SUBJECT}")
            assertEquals("first", repo.subject())

            runOnIdle { assertFalse(keys.dispatch(KeyAction.CollapseComposer.shortcut)) }
            onNodeWithText("Expand").performClick()
            awaitText("Collapse")
            press(keys, KeyAction.CollapseComposer)
            await { !model.form.value.expanded }

            onNodeWithText("Subject").performTextInput("From the keyboard")
            press(keys, KeyAction.Commit)
            await { repo.subject() == "From the keyboard" }
            await {
                !model.committing.value &&
                    model.form.value.subject
                        .isEmpty()
            }

            // With no message yet the amend shortcut only switches amend on and shows what will be kept.
            model.load().join()
            press(keys, KeyAction.Amend)
            await { model.form.value.amend && model.form.value.subject == "From the keyboard" }
            awaitText("Amend commit")
            onNodeWithText("Subject").performTextReplacement("Amended from the keyboard")
            press(keys, KeyAction.Amend)
            await { repo.subject() == "Amended from the keyboard" }
        }

    @Test
    fun aRejectedCommitKeepsTheMessageAndShowsWhatTheHookSaid() =
        workspaceUiTest { workspace, repo ->
            repo.stageA()
            val hook = repo.write(".git/hooks/pre-commit", "#!/bin/sh\necho \"$HOOK_OUTPUT\" >&2\nexit 1\n")
            Files.setPosixFilePermissions(hook, PosixFilePermissions.fromString("rwxr-xr-x"))
            val model = show(workspace)

            onNodeWithText("Subject").performTextInput("Blocked")
            onNodeWithText("Commit").performClick()

            awaitText("Error: A hook rejected the operation")
            onNodeWithText("Retry").assertExists()
            onNodeWithText("Show details").performClick()
            awaitText(HOOK_OUTPUT, substring = true)
            assertEquals("Blocked", model.form.value.subject)
            assertEquals("first", repo.subject())

            // The fields unlock only once the failed attempt has been reported and the status re-read.
            await { !model.committing.value }
            // The next edit is a new attempt in the making; the old failure no longer describes it.
            onNodeWithText("Subject").performTextInput("!")
            waitUntilDoesNotExist(hasText("Error: A hook rejected the operation"), UI_WAIT.inWholeMilliseconds)
        }

    @Test
    fun addsAndRemovesCoAuthors() =
        workspaceUiTest { workspace, repo ->
            repo.stageA()
            val model = show(workspace)

            onNodeWithText("Add co-author").performClick()
            onNodeWithText("Co-author name").performTextInput("Ada")
            onNodeWithText("Co-author email").performTextInput("not an email")
            onNodeWithText("Add").performClick()
            awaitText("Error: ${CommitModel.CO_AUTHOR_EMAIL}")
            onNodeWithText("Co-author email").performTextReplacement("ada@example.com")
            onNodeWithText("Add").performClick()
            awaitText("Co-authored-by: Ada <ada@example.com>")

            onNodeWithText("Add co-author").performClick()
            onNodeWithText("Co-author name").performTextInput("Bob")
            onNodeWithText("Co-author email").performTextInput("bob@example.com")
            onNodeWithText("Add").performClick()
            awaitText("Co-authored-by: Bob <bob@example.com>")
            onNodeWithText("Remove Bob").performClick()
            await {
                model.form.value.coAuthors
                    .map { it.name } == listOf("Ada")
            }

            onNodeWithText("Subject").performTextInput("Paired")
            onNodeWithText("Commit").performClick()

            await { repo.subject() == "Paired" }
            assertEquals("Paired\n\nCo-authored-by: Ada <ada@example.com>", repo.message())
        }

    @Test
    fun theRareOptionsStayHiddenUntilAskedFor() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val model = show(workspace)
            onNodeWithText("Subject").performTextInput("Empty on purpose")
            awaitText("Warning: ${CommitModel.NOTHING_STAGED}")
            onNodeWithText("Allow an empty commit").assertDoesNotExist()

            onNodeWithText("More options").performClick()
            awaitText("Author date (blank means now)")
            onNodeWithContentDescription(SKIP_HOOKS).performClick()
            awaitText("Warning: ${CommitModel.HOOKS_SKIPPED}")
            onNodeWithContentDescription(SKIP_HOOKS).performClick()
            waitUntilDoesNotExist(hasText("Warning: ${CommitModel.HOOKS_SKIPPED}"), UI_WAIT.inWholeMilliseconds)

            onNodeWithContentDescription("Allow an empty commit").performClick()
            await { model.availability().enabled }
            onNodeWithText("Commit").performClick()

            await { repo.subject() == "Empty on purpose" }
        }

    @Test
    fun aWarningLeadsToWhereItIsFixed() =
        workspaceUiTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.git("checkout", "-b", "other")
            repo.commit("theirs", "a.txt" to "theirs\n")
            repo.git("checkout", TempRepo.DEFAULT_BRANCH)
            repo.commit("ours", "a.txt" to "ours\n")
            runCatching { repo.git("merge", "other") }
            show(workspace)

            awaitText("Warning: ${CommitModel.CONFLICTS}")
            onNodeWithText("Commit").assertIsNotEnabled()
            // The conflicts and the merge they belong to each point at the resolver.
            onAllNodesWithText("Open resolver")[0].performClick()

            await { workspace.destination.value == Destination.Operation() }
        }

    private companion object {
        const val HOOK_OUTPUT = "lint failed: trailing whitespace"
        const val SKIP_HOOKS = "Skip hooks (dangerous: no pre-commit or commit-msg checks)"
    }
}
