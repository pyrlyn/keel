package keel.git

import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CommitTest {
    private fun keel.git.testing.TempRepo.installHook(
        name: String,
        script: String,
    ) {
        val hook = root.resolve(".git/hooks/$name")
        Files.createDirectories(hook.parent)
        Files.writeString(hook, "#!/bin/sh\n$script\n")
        Files.setPosixFilePermissions(hook, PosixFilePermissions.fromString("rwxr-xr-x"))
    }

    @Test
    fun buildsTheMessageFromSubjectBodyAndTrailers() {
        val request =
            CommitRequest(
                subject = "  Add parser  ",
                body = "\nHandles renames.\n",
                coAuthors = listOf(CoAuthor("Ada", "ada@example.com"), CoAuthor("Bo", "bo@example.com")),
            )
        assertEquals(
            "Add parser\n\nHandles renames.\n\nCo-authored-by: Ada <ada@example.com>\nCo-authored-by: Bo <bo@example.com>",
            request.message,
        )
        assertEquals("Only subject", CommitRequest("Only subject").message)
    }

    @Test
    fun commitsStagedChangesAndReturnsTheHash() =
        repoTest {
            write("a.txt", "one\n")
            repository.stageAll()

            val hash = repository.commit(CommitRequest("First commit", body = "# not a comment\nSecond line"))

            assertEquals(head(), hash)
            assertEquals("First commit\n\n# not a comment\nSecond line", git("log", "-1", "--format=%B").trimEnd())
            assertTrue(repository.status().clean)
        }

    @Test
    fun recordsCoAuthorsAndTheChosenDate() =
        repoTest {
            write("a.txt", "one\n")
            repository.stageAll()

            repository.commit(
                CommitRequest(
                    subject = "Pair work",
                    coAuthors = listOf(CoAuthor("Ada", "ada@example.com")),
                    date = "2020-01-02T03:04:05+00:00",
                    sign = false,
                ),
            )

            assertEquals(
                "Ada <ada@example.com>",
                git("log", "-1", "--format=%(trailers:key=Co-authored-by,valueonly)").trim(),
            )
            assertTrue(git("log", "-1", "--format=%aI").startsWith("2020-01-02T03:04:05"))
        }

    @Test
    fun amendsTheLastCommit() =
        repoTest {
            val first = commit("Frist", "a.txt" to "one\n")
            write("b.txt", "two\n")
            repository.stageAll()

            val amended = repository.commit(CommitRequest("First", amend = true))

            assertNotEquals(first, amended)
            assertEquals("1\n", git("rev-list", "--count", "HEAD"))
            assertEquals("First\n", git("log", "-1", "--format=%s"))
            assertEquals("a.txt\nb.txt\n", git("ls-tree", "--name-only", "HEAD"))
        }

    @Test
    fun allowsAnEmptyCommitOnlyOnRequest() =
        repoTest {
            commit("init", "a.txt" to "one\n")

            assertEquals(GitErrorKind.NothingToCommit, failureKind { repository.commit(CommitRequest("Nothing")) })

            repository.commit(CommitRequest("Marker", allowEmpty = true))
            assertEquals("Marker\n", git("log", "-1", "--format=%s"))
        }

    @Test
    fun rejectsAnEmptyMessage() =
        repoTest {
            write("a.txt", "one\n")
            repository.stageAll()

            assertEquals(GitErrorKind.EmptyMessage, failureKind { repository.commit(CommitRequest("   ")) })
        }

    @Test
    fun reportsAHookThatRejectsTheCommitAndCanSkipIt() =
        repoTest {
            commit("init", "a.txt" to "one\n")
            installHook("pre-commit", "exit 1")
            write("a.txt", "two\n")
            repository.stageAll()

            assertEquals(GitErrorKind.HookRejected, failureKind { repository.commit(CommitRequest("Blocked")) })
            assertEquals("init\n", git("log", "-1", "--format=%s"))

            repository.commit(CommitRequest("Forced", skipHooks = true))
            assertEquals("Forced\n", git("log", "-1", "--format=%s"))
        }

    @Test
    fun keepsTheHooksOwnMessageInTheFailure() =
        repoTest {
            commit("init", "a.txt" to "one\n")
            installHook("commit-msg", "echo 'subject must start with a ticket id' >&2; exit 1")
            write("a.txt", "two\n")
            repository.stageAll()

            val failure = kotlin.test.assertFailsWith<GitException> { repository.commit(CommitRequest("No ticket")) }
            assertEquals(GitErrorKind.HookRejected, failure.kind)
            assertTrue(failure.failure.stderr.contains("subject must start with a ticket id"))
        }

    @Test
    fun describesTheHeadCommit() =
        repoTest {
            assertNull(repository.headCommit())

            val hash = commit("Subject line\n\nBody text\nmore body", "a.txt" to "one\n")
            val local = repository.headCommit()
            assertEquals(HeadCommit(hash, "Subject line", "Body text\nmore body", published = false), local)

            addBareRemote()
            git("push", "origin", "main")
            assertTrue(repository.headCommit()!!.published)

            commit("Local only", "a.txt" to "two\n")
            assertFalse(repository.headCommit()!!.published)
        }

    @Test
    fun identityIsCompleteOnlyWithNameAndEmail() {
        assertTrue(Identity("Ada", "ada@example.com").complete)
        assertFalse(Identity("Ada", null).complete)
        assertFalse(Identity(" ", "ada@example.com").complete)
    }
}
