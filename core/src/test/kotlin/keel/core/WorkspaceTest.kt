package keel.core

import keel.core.testing.workspaceTest
import keel.git.RepoStatus
import keel.git.createBranch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorkspaceTest {
    @Test
    fun refreshLoadsStatusAndBumpsTheGeneration() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.write("b.txt", "new\n")
            assertIs<Loadable.Loading>(workspace.status.value)

            workspace.refresh()

            val status = assertIs<Loadable.Ready<RepoStatus>>(workspace.status.value).value
            assertEquals(listOf("b.txt"), status.changes.map { it.path })
            assertEquals(1, workspace.generation.value)
            assertNull(workspace.operation.value)
        }

    @Test
    fun aSuccessfulOperationIsReportedAndRefreshes() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")

            workspace
                .perform(
                    "Create branch",
                    success = "Created topic",
                ) { workspace.repository.createBranch("topic") }
                .join()

            val notice =
                workspace.notifier.history.value
                    .single()
            assertEquals(Severity.Success, notice.severity)
            assertEquals("Created topic", notice.title)
            assertEquals(1, workspace.generation.value)
            assertNull(workspace.busy.value)
        }

    @Test
    fun aFailedOperationIsReportedWithRetryAndStillRefreshes() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.git("branch", "topic")
            var attempts = 0

            val worked =
                workspace.attempt(Task("Create branch")) {
                    attempts++
                    workspace.repository.createBranch("topic")
                }

            assertFalse(worked)
            val notice =
                workspace.notifier.history.value
                    .single()
            assertEquals(Severity.Error, notice.severity)
            assertTrue(notice.actions.any { it.label == Workspace.RETRY })
            assertEquals(1, workspace.generation.value)

            notice.actions.first { it.label == Workspace.RETRY }.run()
            // Starts the retry, which takes the workspace's lock; the next attempt then queues behind it.
            testScheduler.runCurrent()
            workspace.attempt(Task("wait for the retry to finish")) {}
            assertEquals(2, attempts)
        }

    @Test
    fun anOperationThatMustNotRepeatOffersNoRetry() =
        workspaceTest { workspace, repo ->
            repo.commit("first", "a.txt" to "one\n")
            repo.git("branch", "topic")

            workspace.attempt(Task("Create branch", retry = false)) { workspace.repository.createBranch("topic") }

            val notice =
                workspace.notifier.history.value
                    .single()
            assertEquals(Severity.Error, notice.severity)
            assertTrue(notice.actions.none { it.label == Workspace.RETRY })
        }

    @Test
    fun navigationChangesTheDestination() =
        workspaceTest { workspace, _ ->
            assertEquals(Section.Changes, workspace.destination.value.section)
            workspace.navigate(Destination.Blame("a.txt"))
            assertEquals(Destination.Blame("a.txt", "HEAD"), workspace.destination.value)
            assertNull(workspace.destination.value.section)
        }
}
