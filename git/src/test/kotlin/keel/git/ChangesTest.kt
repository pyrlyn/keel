package keel.git

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChangesTest {
    @Test
    fun stagesEditsDeletionsAndNewFiles() =
        repoTest {
            commit("init", "a.txt" to "one\n", "gone.txt" to "x\n")
            write("a.txt", "two\n")
            delete("gone.txt")
            write("new file.txt", "new\n")

            repository.stage(listOf("a.txt", "gone.txt"))
            assertEquals(
                listOf(
                    FileChange("a.txt", ChangeArea.Staged, ChangeKind.Modified),
                    FileChange("gone.txt", ChangeArea.Staged, ChangeKind.Deleted),
                    FileChange("new file.txt", ChangeArea.Untracked, ChangeKind.Untracked),
                ),
                repository.status().changes,
            )

            repository.stage(emptyList())
            repository.stageAll()
            assertTrue(repository.status().changes.all { it.area == ChangeArea.Staged })
        }

    @Test
    fun unstagesIncludingBothHalvesOfARename() =
        repoTest {
            commit("init", "a.txt" to "one\n", "old.txt" to numbered(5))
            write("a.txt", "two\n")
            git("mv", "old.txt", "new.txt")
            git("add", "--all")
            val staged = repository.status().inArea(ChangeArea.Staged)

            repository.unstage(staged)

            val after = repository.status()
            assertFalse(after.hasStaged)
            assertEquals(
                setOf(
                    "a.txt" to ChangeKind.Modified,
                    "old.txt" to ChangeKind.Deleted,
                    "new.txt" to ChangeKind.Untracked,
                ),
                after.changes.map { it.path to it.kind }.toSet(),
            )
            assertEquals("two\n", read("a.txt"))
        }

    @Test
    fun unstagesBeforeTheFirstCommit() =
        repoTest {
            write("a.txt", "one\n")
            write("dir/b.txt", "two\n")
            repository.stageAll()

            repository.unstage(repository.status().inArea(ChangeArea.Staged).filter { it.path == "a.txt" })

            assertEquals(
                listOf(
                    FileChange("dir/b.txt", ChangeArea.Staged, ChangeKind.Added),
                    FileChange("a.txt", ChangeArea.Untracked, ChangeKind.Untracked),
                ),
                repository.status().changes,
            )
            assertEquals("one\n", read("a.txt"))
        }

    @Test
    fun discardsTrackedAndUntrackedChanges() =
        repoTest {
            commit("init", "a.txt" to "one\n", "gone.txt" to "x\n", "keep.txt" to "keep\n")
            write("a.txt", "two\n")
            delete("gone.txt")
            write("keep.txt", "edited\n")
            write("junk/new.txt", "new\n")
            val changes = repository.status().changes

            repository.discard(changes.filter { it.path != "keep.txt" })

            assertEquals("one\n", read("a.txt"))
            assertEquals("x\n", read("gone.txt"))
            assertFalse(Files.exists(root.resolve("junk/new.txt")))
            assertEquals(
                listOf(FileChange("keep.txt", ChangeArea.Unstaged, ChangeKind.Modified)),
                repository.status().changes,
            )
        }

    @Test
    fun discardKeepsWhatIsStaged() =
        repoTest {
            commit("init", "a.txt" to "one\n")
            write("a.txt", "staged\n")
            git("add", "a.txt")
            write("a.txt", "unstaged\n")

            repository.discard(repository.status().inArea(ChangeArea.Unstaged))

            assertEquals("staged\n", read("a.txt"))
            assertEquals("staged\n", git("show", ":a.txt"))
        }

    @Test
    fun readsWorktreeFilesAsText() =
        repoTest {
            write("a.txt", "one\n")
            assertEquals("one\n", repository.readWorktreeFile("a.txt"))
            assertNull(repository.readWorktreeFile("missing.txt"))
        }
}
