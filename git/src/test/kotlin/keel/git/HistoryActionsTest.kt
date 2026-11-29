package keel.git

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HistoryActionsTest {
    @Test
    fun softResetKeepsTheUndoneCommitStaged() =
        repoTest {
            val first = commit("first", "a.txt" to "1\n")
            commit("second", "a.txt" to "2\n")

            repository.reset(first, ResetMode.Soft)

            assertEquals(first, head())
            assertEquals(
                listOf(FileChange("a.txt", ChangeArea.Staged, ChangeKind.Modified)),
                repository.status().changes,
            )
        }

    @Test
    fun mixedResetKeepsTheUndoneCommitUnstaged() =
        repoTest {
            val first = commit("first", "a.txt" to "1\n")
            commit("second", "a.txt" to "2\n")

            repository.reset(first, ResetMode.Mixed)

            assertEquals(first, head())
            assertEquals(
                listOf(FileChange("a.txt", ChangeArea.Unstaged, ChangeKind.Modified)),
                repository.status().changes,
            )
        }

    @Test
    fun hardResetDropsTheChanges() =
        repoTest {
            val first = commit("first", "a.txt" to "1\n")
            commit("second", "a.txt" to "2\n")
            write("a.txt", "3\n")

            repository.reset(first, ResetMode.Hard)

            assertEquals(first, head())
            assertEquals("1\n", read("a.txt"))
            assertTrue(repository.status().clean)
            assertEquals(listOf(ResetMode.Hard), ResetMode.entries.filter { it.destructive })
        }

    @Test
    fun checksOutACommitDetached() =
        repoTest {
            val first = commit("first", "a.txt" to "1\n")
            commit("second", "a.txt" to "2\n")

            repository.checkoutDetached(first)

            val branch = repository.status().branch
            assertTrue(branch.detached)
            assertEquals(first, branch.commit)
        }

    @Test
    fun revertsACommitAndAMerge() =
        repoTest {
            commit("first", "a.txt" to "1\n")
            commit("second", "a.txt" to "2\n")
            repository.revert(repository.log().first())
            assertEquals("1\n", read("a.txt"))
            assertEquals("Revert \"second\"\n", git("log", "-1", "--format=%s"))

            git("switch", "--create", "topic")
            commit("topic", "b.txt" to "1\n")
            git("switch", "main")
            commit("main", "c.txt" to "1\n")
            git("merge", "--no-edit", "topic")
            val merge = repository.log().first()
            assertTrue(merge.isMerge)

            repository.revert(merge)
            assertEquals("a.txt\nc.txt\n", git("ls-tree", "--name-only", "HEAD"))
        }

    @Test
    fun cherryPicksACommit() =
        repoTest {
            commit("base", "a.txt" to "1\n")
            git("switch", "--create", "topic")
            commit("topic change", "b.txt" to "1\n")
            val picked = repository.log().first()
            git("switch", "main")

            repository.cherryPick(picked)

            assertEquals("topic change\n", git("log", "-1", "--format=%s"))
            assertEquals("1\n", read("b.txt"))
            assertEquals("2\n", git("rev-list", "--count", "HEAD"))
        }
}
