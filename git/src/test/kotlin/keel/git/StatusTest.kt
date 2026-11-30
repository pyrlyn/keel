package keel.git

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StatusTest {
    private fun records(vararg values: String): String = values.joinToString("") { "$it\u0000" }

    @Test
    fun parsesBranchHeaders() {
        val status =
            StatusParser.parse(
                records(
                    "# branch.oid abc123",
                    "# branch.head main",
                    "# branch.upstream origin/main",
                    "# branch.ab +2 -1",
                ),
            )
        assertEquals(BranchState("abc123", "main", "origin/main", 2, 1), status.branch)
        assertTrue(status.clean)
        assertFalse(status.branch.detached)
        assertFalse(status.branch.unborn)
    }

    @Test
    fun parsesUnbornAndDetachedHeads() {
        val unborn = StatusParser.parse(records("# branch.oid (initial)", "# branch.head main")).branch
        assertTrue(unborn.unborn)
        assertEquals("main", unborn.name)
        assertNull(unborn.ahead)

        val detached = StatusParser.parse(records("# branch.oid abc123", "# branch.head (detached)")).branch
        assertTrue(detached.detached)
        assertEquals("abc123", detached.commit)
    }

    @Test
    fun parsesEveryRecordKindAndSortsByArea() {
        val status =
            StatusParser.parse(
                records(
                    "# branch.oid abc123",
                    "# branch.head main",
                    "? notes/todo list.txt",
                    "1 .M N... 100644 100644 100644 aaa bbb src/app.kt",
                    "1 MM N... 100644 100644 100644 aaa bbb both.txt",
                    "2 R. N... 100644 100644 100644 aaa bbb R100 new name.txt",
                    "old name.txt",
                    "u UU N... 100644 100644 100644 100644 aaa bbb ccc clash.txt",
                    "1 .M S.M. 160000 160000 160000 aaa aaa vendor/lib",
                    "1 D. N... 100644 000000 000000 aaa 000 gone.txt",
                ),
            )
        assertEquals(
            listOf(
                FileChange("clash.txt", ChangeArea.Conflicted, ChangeKind.Conflicted),
                FileChange("both.txt", ChangeArea.Staged, ChangeKind.Modified),
                FileChange("gone.txt", ChangeArea.Staged, ChangeKind.Deleted),
                FileChange("new name.txt", ChangeArea.Staged, ChangeKind.Renamed, originalPath = "old name.txt"),
                FileChange("both.txt", ChangeArea.Unstaged, ChangeKind.Modified),
                FileChange("src/app.kt", ChangeArea.Unstaged, ChangeKind.Modified),
                FileChange("vendor/lib", ChangeArea.Unstaged, ChangeKind.Modified, submodule = true),
                FileChange("notes/todo list.txt", ChangeArea.Untracked, ChangeKind.Untracked),
            ),
            status.changes,
        )
        assertTrue(status.hasStaged)
        assertTrue(status.hasConflicts)
        assertEquals(3, status.inArea(ChangeArea.Unstaged).size)
    }

    @Test
    fun readsAnUnbornRepository() =
        repoTest {
            write("a.txt", "one\n")
            val status = repository.status()
            assertTrue(status.branch.unborn)
            assertEquals("main", status.branch.name)
            assertEquals(listOf(FileChange("a.txt", ChangeArea.Untracked, ChangeKind.Untracked)), status.changes)
        }

    @Test
    fun readsStagedUnstagedRenamedAndUntrackedFiles() =
        repoTest {
            commit("init", "both.txt" to "one\n", "old.txt" to numbered(5), "gone.txt" to "x\n")
            write("both.txt", "two\n")
            git("add", "both.txt")
            write("both.txt", "three\n")
            git("mv", "old.txt", "new.txt")
            delete("gone.txt")
            write("dir/sub/fresh.txt", "new\n")
            write("dir/other.txt", "new\n")

            val status = repository.status()
            assertEquals(
                listOf(
                    FileChange("both.txt", ChangeArea.Staged, ChangeKind.Modified),
                    FileChange("new.txt", ChangeArea.Staged, ChangeKind.Renamed, originalPath = "old.txt"),
                    FileChange("both.txt", ChangeArea.Unstaged, ChangeKind.Modified),
                    FileChange("gone.txt", ChangeArea.Unstaged, ChangeKind.Deleted),
                    FileChange("dir/other.txt", ChangeArea.Untracked, ChangeKind.Untracked),
                    FileChange("dir/sub/fresh.txt", ChangeArea.Untracked, ChangeKind.Untracked),
                ),
                status.changes,
            )
            assertEquals(head(), status.branch.commit)
            assertNull(status.branch.upstream)
        }

    @Test
    fun readsAheadBehindAndDetachedState() =
        repoTest {
            val first = commit("first", "a.txt" to "one\n")
            addBareRemote()
            git("push", "--set-upstream", "origin", "main")
            commit("second", "a.txt" to "two\n")

            val tracking = repository.status().branch
            assertEquals("origin/main", tracking.upstream)
            assertEquals(1, tracking.ahead)
            assertEquals(0, tracking.behind)

            git("switch", "--detach", first)
            val detached = repository.status().branch
            assertTrue(detached.detached)
            assertEquals(first, detached.commit)
        }

    @Test
    fun reportsConflictedFiles() =
        repoTest {
            commit("base", "a.txt" to "base\n")
            git("switch", "--create", "topic")
            commit("theirs", "a.txt" to "theirs\n")
            git("switch", "main")
            commit("ours", "a.txt" to "ours\n")
            assertEquals(GitErrorKind.Conflict, failureKind { repository.merge("topic") })

            val status = repository.status()
            assertEquals(listOf(FileChange("a.txt", ChangeArea.Conflicted, ChangeKind.Conflicted)), status.changes)
            assertTrue(status.hasConflicts)
        }
}
