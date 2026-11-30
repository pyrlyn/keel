package keel.git

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StashTest {
    @Test
    fun stashesTrackedChangesAndListsThem() =
        repoTest {
            commit("Initial commit", "a.txt" to "1\n")
            assertTrue(repository.stashes().isEmpty())
            write("a.txt", "2\n")
            write("untracked.txt", "new\n")

            repository.stashPush()

            assertEquals("1\n", read("a.txt"))
            assertTrue(Files.exists(root.resolve("untracked.txt")))
            val stash = repository.stashes().single()
            assertEquals(0, stash.index)
            assertEquals("stash@{0}", stash.ref)
            assertEquals("main", stash.branch)
            assertTrue(stash.message.endsWith("Initial commit"))
            assertEquals(git("rev-parse", "stash@{0}").trim(), stash.hash)
        }

    @Test
    fun stashesUntrackedFilesOnRequestAndNamesTheStash() =
        repoTest {
            commit("init", "a.txt" to "1\n")
            write("a.txt", "2\n")
            write("untracked.txt", "new\n")

            repository.stashPush(StashRequest(message = "  half-done: parser  ", includeUntracked = true))

            assertFalse(Files.exists(root.resolve("untracked.txt")))
            val stash = repository.stashes().single()
            assertEquals("half-done: parser", stash.message)
            assertEquals("main", stash.branch)
            assertEquals(
                setOf(ChangedFile("a.txt", DiffStatus.Modified), ChangedFile("untracked.txt", DiffStatus.Added)),
                repository.stashFiles(stash).toSet(),
            )
        }

    @Test
    fun stashesIgnoredFilesOnlyWhenAsked() =
        repoTest {
            commit("init", ".gitignore" to "build/\n", "a.txt" to "1\n")
            write("a.txt", "2\n")
            write("build/out.bin", "x\n")

            repository.stashPush(StashRequest(includeUntracked = true))
            assertTrue(Files.exists(root.resolve("build/out.bin")))
            repository.stashPop(repository.stashes().single())

            repository.stashPush(StashRequest(includeIgnored = true))
            assertFalse(Files.exists(root.resolve("build/out.bin")))
        }

    @Test
    fun appliesPopsAndDrops() =
        repoTest {
            commit("init", "a.txt" to "1\n")
            write("a.txt", "first stash\n")
            repository.stashPush(StashRequest("first"))
            write("a.txt", "second stash\n")
            repository.stashPush(StashRequest("second"))

            val (newest, oldest) = repository.stashes()
            assertEquals(listOf("second", "first"), listOf(newest.message, oldest.message))
            assertEquals(listOf(0, 1), listOf(newest.index, oldest.index))

            repository.stashApply(oldest)
            assertEquals("first stash\n", read("a.txt"))
            assertEquals(2, repository.stashes().size)

            git("restore", "a.txt")
            repository.stashPop(newest)
            assertEquals("second stash\n", read("a.txt"))
            assertEquals(listOf("first"), repository.stashes().map { it.message })

            repository.stashDrop(repository.stashes().single())
            assertTrue(repository.stashes().isEmpty())
        }

    @Test
    fun turnsAStashIntoABranch() =
        repoTest {
            val base = commit("init", "a.txt" to "1\n")
            write("a.txt", "stashed\n")
            repository.stashPush()
            commit("moved on", "a.txt" to "2\n")

            repository.stashBranch(repository.stashes().single(), "rescue")

            val branch = repository.status().branch
            assertEquals("rescue", branch.name)
            assertEquals(base, branch.commit)
            assertEquals("stashed\n", read("a.txt"))
            assertTrue(repository.stashes().isEmpty())
        }

    @Test
    fun aConflictingApplyKeepsTheStashAndCanBeUndone() =
        repoTest {
            commit("init", "a.txt" to "1\n", "other.txt" to "1\n")
            write("a.txt", "stashed\n")
            repository.stashPush()
            commit("moved on", "a.txt" to "2\n")
            write("other.txt", "unrelated edit\n")
            val stash = repository.stashes().single()

            assertEquals(GitErrorKind.Conflict, failureKind { repository.stashPop(stash) })
            assertTrue(repository.status().hasConflicts)
            assertEquals(1, repository.stashes().size)

            repository.abortStashApply()

            assertEquals("2\n", read("a.txt"))
            assertEquals("unrelated edit\n", read("other.txt"))
            assertEquals(
                listOf(FileChange("other.txt", ChangeArea.Unstaged, ChangeKind.Modified)),
                repository.status().changes,
            )
            assertEquals(1, repository.stashes().size)
        }

    @Test
    fun refusesToApplyOverALocalEdit() =
        repoTest {
            commit("init", "a.txt" to "1\n")
            write("a.txt", "stashed\n")
            repository.stashPush()
            write("a.txt", "local edit\n")

            assertEquals(GitErrorKind.DirtyTree, failureKind { repository.stashApply(repository.stashes().single()) })
            assertEquals("local edit\n", read("a.txt"))
            assertEquals(1, repository.stashes().size)
        }

    @Test
    fun parsesStashSubjects() {
        val output =
            listOf(
                "stash@{0}\u0000aaa\u00002024-01-01T00:00:00+00:00\u0000On feature/x: named: with colon",
                "stash@{1}\u0000bbb\u00002024-01-01T00:00:00+00:00\u0000WIP on main: 1234abc Subject",
                "stash@{2}\u0000ccc\u00002024-01-01T00:00:00Z\u0000On (no branch): detached work",
                "stash@{3}\u0000ddd\u00002024-01-01T00:00:00+00:00\u0000custom text",
            ).joinToString("\n")
        val stashes = StashParser.parse(output)
        assertEquals(
            listOf("named: with colon", "1234abc Subject", "detached work", "custom text"),
            stashes.map { it.message },
        )
        assertEquals(listOf("feature/x", "main", null, null), stashes.map { it.branch })
        assertNull(stashes[3].branch)
    }
}
