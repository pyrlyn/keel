package keel.core

import keel.core.testing.workspaceTest
import keel.git.GitErrorKind
import keel.git.testing.TempRepo
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CommitModelTest {
    private fun TempRepo.message(): String = git("log", "-1", "--format=%B").trim()

    private fun TempRepo.commitCount(): Int = git("rev-list", "--count", "HEAD").trim().toInt()

    private fun TempRepo.stageChange(text: String = "two\n") {
        write("a.txt", text)
        git("add", "a.txt")
    }

    /** A pre-commit hook that refuses every commit and says why on stderr. */
    private fun TempRepo.rejectingHook() =
        write(".git/hooks/pre-commit", "#!/bin/sh\necho \"$HOOK_OUTPUT\" >&2\nexit 1\n").also {
            Files.setPosixFilePermissions(it, PosixFilePermissions.fromString("rwxr-xr-x"))
        }

    private suspend fun ready(workspace: Workspace): CommitModel {
        workspace.refresh()
        return CommitModel(workspace).also { it.load().join() }
    }

    @Test
    fun restoresTheDraftAndSavesEveryEdit() =
        workspaceTest { workspace, repo ->
            val key = repo.root.toString()
            workspace.app.drafts.set(key, Draft("wip subject", "wip body"))

            val model = CommitModel(workspace)
            assertEquals("wip subject", model.form.value.subject)
            assertEquals("wip body", model.form.value.body)

            model.setSubject("better subject")
            model.setBody("better body")
            assertEquals(Draft("better subject", "better body"), workspace.app.drafts.get(key))
        }

    @Test
    fun commitsTheStagedChangesAndClearsTheMessage() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stageChange()
            repo.write("b.txt", "left alone\n")
            val model = ready(workspace)
            model.setSubject("Change a")
            model.setBody("Because it had to change.")
            model.setAdvanced(true)
            assertTrue(model.availability().enabled)

            assertNotNull(model.commit()).join()

            assertEquals("Change a\n\nBecause it had to change.", repo.message())
            assertEquals("?? b.txt", repo.git("status", "--porcelain").trim())
            assertEquals(CommitForm(advanced = true), model.form.value)
            assertTrue(
                workspace.app.drafts
                    .get(repo.root.toString())
                    .blank,
            )
            assertEquals(1, model.committed.value)
            assertFalse(model.committing.value)
            assertNull(model.error.value)
            val notice =
                workspace.notifier.history.value
                    .single()
            assertEquals(Severity.Success, notice.severity)
            assertEquals("Committed: Change a", notice.title)
        }

    @Test
    fun refusesToCommitWithoutASubject() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stageChange()
            val model = ready(workspace)

            assertEquals(CommitModel.EMPTY_SUBJECT, model.availability().reason)
            assertNull(model.commit())

            val error = assertNotNull(model.error.value)
            assertEquals(GitErrorKind.EmptyMessage, error.kind)
            assertEquals(CommitModel.EMPTY_SUBJECT, error.title)
            assertEquals(1, repo.commitCount())

            model.setSubject("Now with a subject")
            assertNull(model.error.value)
        }

    @Test
    fun refusesToCommitWithNothingStagedAndOffersToStageEverything() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.write("a.txt", "two\n")
            repo.write("b.txt", "new\n")
            val model = ready(workspace)
            model.setSubject("Everything")

            assertEquals(CommitModel.NOTHING_STAGED, model.availability().reason)
            assertNull(model.commit())
            assertEquals(GitErrorKind.NothingToCommit, model.error.value?.kind)
            val warning = model.warnings().single()
            assertEquals(CommitWarning(CommitModel.NOTHING_STAGED, CommitFix.StageAllAndCommit), warning)

            model.apply(CommitFix.StageAllAndCommit)
            testScheduler.runCurrent()
            workspace.attempt(Task("wait for the commit")) {}

            assertEquals("Everything", repo.message())
            assertEquals("", repo.git("status", "--porcelain").trim())
            assertEquals("", model.form.value.subject)
        }

    @Test
    fun aCleanTreeOffersNothingToStage() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val model = ready(workspace)

            assertEquals(listOf(CommitWarning(CommitModel.NOTHING_STAGED)), model.warnings())
            assertNull(model.stageAllAndCommit())
            assertEquals(CommitModel.EMPTY_SUBJECT, model.error.value?.title)
        }

    @Test
    fun anEmptyCommitNeedsItsOption() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val model = ready(workspace)
            model.setSubject("Empty on purpose")
            assertFalse(model.availability().enabled)

            model.setAllowEmpty(true)
            model.setDate("2020-02-03T04:05:06+00:00")
            assertTrue(model.availability().enabled)
            assertTrue(model.warnings().isEmpty())
            assertNotNull(model.commit()).join()

            assertEquals(2, repo.commitCount())
            assertEquals("2020-02-03", repo.git("log", "-1", "--format=%as").trim())
            assertFalse(model.form.value.allowEmpty)
        }

    @Test
    fun amendBringsInTheLastMessageAndGivesTheDraftBack() =
        workspaceTest { workspace, repo ->
            repo.commit("first subject\n\nfirst body", "a.txt" to "one\n")
            val model = ready(workspace)
            assertEquals("first subject", model.head.value?.subject)

            model.setAmend(true)
            assertTrue(model.form.value.amend)
            assertEquals("first subject", model.form.value.subject)
            assertEquals("first body", model.form.value.body)
            assertTrue(
                workspace.app.drafts
                    .get(repo.root.toString())
                    .blank,
            )

            model.setAmend(false)
            assertFalse(model.form.value.amend)
            assertEquals("", model.form.value.subject)
        }

    @Test
    fun amendKeepsAMessageThatWasAlreadyTyped() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val model = ready(workspace)
            model.setSubject("typed")

            model.setAmend(true)
            assertEquals("typed", model.form.value.subject)
            model.setAmend(false)
            assertEquals("typed", model.form.value.subject)
        }

    @Test
    fun theAmendShortcutShowsTheMessageFirstAndThenRewritesTheCommit() =
        workspaceTest { workspace, repo ->
            val before = repo.commit("first", "a.txt" to "one\n")
            repo.stageChange()
            val model = ready(workspace)

            assertNull(model.amend())
            assertTrue(model.form.value.amend)
            assertEquals("first", model.form.value.subject)
            assertEquals(before, repo.head())

            model.setSubject("first, reworded")
            assertNotNull(model.amend()).join()

            assertEquals(1, repo.commitCount())
            assertNotEquals(before, repo.head())
            assertEquals("first, reworded", repo.message())
            assertEquals("", repo.git("status", "--porcelain").trim())
            assertFalse(model.form.value.amend)
        }

    @Test
    fun amendIsUnavailableBeforeTheFirstCommit() =
        workspaceTest { workspace, _ ->
            val model = ready(workspace)

            assertEquals(CommitModel.NOTHING_TO_AMEND, model.amendAvailability().reason)
            model.setAmend(true)
            assertFalse(model.form.value.amend)
            assertNull(model.amend())
            assertEquals(CommitModel.NOTHING_TO_AMEND, model.error.value?.title)
        }

    @Test
    fun amendingAPublishedCommitIsConfirmedFirst() =
        workspaceTest { workspace, repo ->
            val published = repo.commit("first", "a.txt" to "one\n")
            repo.addBareRemote()
            repo.git("push", "origin", TempRepo.DEFAULT_BRANCH)
            val model = ready(workspace)
            assertEquals(true, model.head.value?.published)

            model.setAmend(true)
            model.setSubject("reworded")
            assertTrue(model.warnings().contains(CommitWarning(CommitModel.AMEND_PUBLISHED)))

            assertNull(model.commit())
            val asked = assertIs<CommitDialog.AmendPublished>(model.dialog.value)
            assertEquals(published, asked.head.hash)
            model.dismissDialog()
            assertNull(model.confirm())
            assertEquals(published, repo.head())

            assertNull(model.commit())
            assertNotNull(model.confirm()).join()
            assertNull(model.dialog.value)
            assertEquals("reworded", repo.message())
            assertEquals(1, repo.commitCount())
        }

    @Test
    fun coAuthorsBecomeTrailers() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stageChange()
            val model = ready(workspace)
            model.setSubject("Pair work")

            assertEquals(CommitModel.CO_AUTHOR_NAME, model.coAuthorProblem(" ", "ann@example.com"))
            assertEquals(CommitModel.CO_AUTHOR_EMAIL, model.coAuthorProblem("Ann", "not an address"))
            assertFalse(model.addCoAuthor("Ann", "not an address"))
            assertTrue(model.addCoAuthor(" Ann ", " ann@example.com "))
            assertEquals(CommitModel.CO_AUTHOR_TWICE, model.coAuthorProblem("Ann again", "ANN@example.com"))
            assertTrue(model.addCoAuthor("Bo", "bo@example.com"))
            model.removeCoAuthor(
                model.form.value.coAuthors
                    .last(),
            )
            assertEquals(
                listOf("Ann"),
                model.form.value.coAuthors
                    .map { it.name },
            )

            assertNotNull(model.commit()).join()

            assertEquals("Pair work\n\nCo-authored-by: Ann <ann@example.com>", repo.message())
            assertTrue(
                model.form.value.coAuthors
                    .isEmpty(),
            )
        }

    @Test
    fun aRejectingHookKeepsTheMessageAndShowsItsOutput() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stageChange()
            val hook = repo.rejectingHook()
            val model = ready(workspace)
            model.setSubject("Blocked")
            model.setBody("Kept body")

            assertNotNull(model.commit()).join()

            val error = assertNotNull(model.error.value)
            assertEquals(GitErrorKind.HookRejected, error.kind)
            assertTrue(error.detail.contains(HOOK_OUTPUT))
            assertEquals("Blocked", model.form.value.subject)
            assertEquals("Kept body", model.form.value.body)
            assertEquals(Draft("Blocked", "Kept body"), workspace.app.drafts.get(repo.root.toString()))
            assertEquals(0, model.committed.value)
            assertFalse(model.committing.value)
            val notice =
                workspace.notifier.history.value
                    .single()
            assertEquals(Severity.Error, notice.severity)

            Files.delete(hook)
            notice.actions.first { it.label == Workspace.RETRY }.run()
            testScheduler.runCurrent()
            workspace.attempt(Task("wait for the retry")) {}

            assertEquals("Blocked\n\nKept body", repo.message())
            assertNull(model.error.value)
            assertEquals("", model.form.value.subject)
            assertEquals(1, model.committed.value)
        }

    @Test
    fun skippingHooksIsWarnedAboutAndGetsPastTheHook() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stageChange()
            repo.rejectingHook()
            val model = ready(workspace)
            model.setSubject("Past the hook")

            model.setSkipHooks(true)
            assertEquals(listOf(CommitWarning(CommitModel.HOOKS_SKIPPED)), model.warnings())
            assertNotNull(model.commit()).join()

            assertEquals("Past the hook", repo.message())
            assertFalse(model.form.value.skipHooks)
        }

    @Test
    fun aMissingIdentityBlocksTheCommitAndPointsToSettings() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stageChange()
            repo.git("config", "user.email", "")
            val model = ready(workspace)
            model.setSubject("Whose commit")

            assertEquals(CommitModel.NO_IDENTITY, model.availability().reason)
            assertEquals(listOf(CommitWarning(CommitModel.NO_IDENTITY, CommitFix.OpenSettings)), model.warnings())
            assertNull(model.commit())
            assertEquals(1, repo.commitCount())

            model.apply(CommitFix.OpenSettings)
            assertEquals(Destination.Settings, workspace.destination.value)
        }

    @Test
    fun conflictsBlockTheCommitAndPointToTheResolver() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.git("switch", "--create", "topic")
            repo.commit("theirs", "a.txt" to "theirs\n")
            repo.git("switch", TempRepo.DEFAULT_BRANCH)
            repo.commit("ours", "a.txt" to "ours\n")
            runCatching { repo.git("merge", "topic") }
            val model = ready(workspace)
            model.setSubject("Merge")

            assertEquals(CommitModel.CONFLICTS, model.availability().reason)
            assertFalse(model.amendAvailability().enabled)
            val warnings = model.warnings()
            assertEquals(CommitWarning(CommitModel.CONFLICTS, CommitFix.OpenResolver), warnings.first())
            assertTrue(warnings.contains(CommitWarning(CommitModel.MERGE_IN_PROGRESS, CommitFix.OpenResolver)))
            assertNull(model.stageAllAndCommit())

            model.apply(CommitFix.OpenResolver)
            assertEquals(Destination.Operation(), workspace.destination.value)
        }

    @Test
    fun aResolvedMergeIsConcludedByCommitting() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.git("switch", "--create", "topic")
            repo.commit("theirs", "b.txt" to "theirs\n")
            repo.git("switch", TempRepo.DEFAULT_BRANCH)
            repo.commit("ours", "c.txt" to "ours\n")
            repo.git("merge", "--no-commit", "--no-ff", "topic")
            val model = ready(workspace)
            model.setSubject("Merge topic")

            assertTrue(model.availability().enabled)
            assertNotNull(model.commit()).join()

            assertEquals("Merge topic", repo.message())
            assertNull(workspace.operation.value)
        }

    @Test
    fun signingFollowsTheConfigurationUnlessOverridden() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            val model = ready(workspace)
            assertFalse(model.signByDefault.value)
            model.setSign(true)
            assertEquals(true, model.form.value.sign)
            model.setSign(false)
            assertNull(model.form.value.sign)

            repo.git("config", "commit.gpgsign", "true")
            model.load().join()
            assertTrue(model.signByDefault.value)
            model.setSign(false)
            assertEquals(false, model.form.value.sign)
        }

    @Test
    fun escapeCollapsesTheTallEditorAndKeepsTheDraft() =
        workspaceTest { workspace, _ ->
            val model = CommitModel(workspace)
            model.setSubject("draft")
            assertFalse(model.collapse())

            model.setExpanded(true)
            assertTrue(model.form.value.expanded)
            assertTrue(model.collapse())
            assertFalse(model.form.value.expanded)
            assertEquals("draft", model.form.value.subject)
        }

    @Test
    fun subjectLengthIsAdvisedNotEnforced() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.stageChange()
            val model = ready(workspace)

            model.setSubject("x".repeat(CommitForm.SUBJECT_RECOMMENDED))
            assertTrue(
                model.form.value
                    .subjectGuidance()
                    .startsWith("${CommitForm.SUBJECT_RECOMMENDED} of"),
            )
            model.setSubject("x".repeat(CommitForm.SUBJECT_RECOMMENDED + 1))
            assertTrue(
                model.form.value
                    .subjectGuidance()
                    .contains("recommended"),
            )
            model.setSubject("x".repeat(CommitForm.SUBJECT_LIMIT + 1))
            assertTrue(
                model.form.value
                    .subjectGuidance()
                    .contains("cut it off"),
            )
            assertTrue(model.availability().enabled)
        }

    private companion object {
        const val HOOK_OUTPUT = "lint failed: trailing whitespace"
    }
}
