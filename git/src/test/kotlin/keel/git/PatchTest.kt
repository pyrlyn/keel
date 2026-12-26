package keel.git

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PatchTest {
    private val original = lines("one", "two", "three", "four", "five", "six")
    private val edited = lines("one", "TWO", "three", "inserted", "four", "five")

    private fun Hunk.indexOf(
        kind: LineKind,
        text: String,
    ): Int = lines.indexOfFirst { it.kind == kind && it.text == text }

    @Test
    fun stagesAWholeHunk() =
        repoTest {
            commit("init", "a.txt" to original)
            write("a.txt", edited)
            val file = fileDiff(DiffTarget.Worktree("a.txt"))

            repository.applyHunk(file, file.hunks.single(), null, PatchUse.Stage)

            assertEquals(edited, git("show", ":a.txt"))
            assertTrue(files(DiffTarget.Worktree("a.txt")).isEmpty())
        }

    @Test
    fun stagesOnlyTheSelectedLines() =
        repoTest {
            commit("init", "a.txt" to original)
            write("a.txt", edited)
            val file = fileDiff(DiffTarget.Worktree("a.txt"))
            val hunk = file.hunks.single()

            val replaced = setOf(hunk.indexOf(LineKind.Removed, "two"), hunk.indexOf(LineKind.Added, "TWO"))
            repository.applyHunk(file, hunk, replaced, PatchUse.Stage)
            assertEquals(lines("one", "TWO", "three", "four", "five", "six"), git("show", ":a.txt"))
            assertEquals(edited, read("a.txt"))

            val rest = fileDiff(DiffTarget.Worktree("a.txt"))
            val removal = setOf(rest.hunks.single().indexOf(LineKind.Removed, "six"))
            repository.applyHunk(rest, rest.hunks.single(), removal, PatchUse.Stage)
            assertEquals(lines("one", "TWO", "three", "four", "five"), git("show", ":a.txt"))
        }

    @Test
    fun stagingOnlyAnAddedLineKeepsTheLineItReplaced() =
        repoTest {
            commit("init", "a.txt" to original)
            write("a.txt", edited)
            val file = fileDiff(DiffTarget.Worktree("a.txt"))
            val hunk = file.hunks.single()

            repository.applyHunk(file, hunk, setOf(hunk.indexOf(LineKind.Added, "TWO")), PatchUse.Stage)

            assertEquals(lines("one", "two", "TWO", "three", "four", "five", "six"), git("show", ":a.txt"))
        }

    @Test
    fun unstagesAHunkAndSelectedLines() =
        repoTest {
            commit("init", "a.txt" to original)
            write("a.txt", edited)
            git("add", "a.txt")
            val file = fileDiff(DiffTarget.Index("a.txt"))
            val hunk = file.hunks.single()

            repository.applyHunk(file, hunk, setOf(hunk.indexOf(LineKind.Added, "inserted")), PatchUse.Unstage)
            assertEquals(lines("one", "TWO", "three", "four", "five"), git("show", ":a.txt"))
            assertEquals(edited, read("a.txt"))

            val rest = fileDiff(DiffTarget.Index("a.txt"))
            repository.applyHunk(rest, rest.hunks.single(), null, PatchUse.Unstage)
            assertEquals(original, git("show", ":a.txt"))
            assertEquals(edited, read("a.txt"))
        }

    @Test
    fun discardsAHunkAndSelectedLines() =
        repoTest {
            commit("init", "a.txt" to original)
            write("a.txt", edited)
            val file = fileDiff(DiffTarget.Worktree("a.txt"))
            val hunk = file.hunks.single()

            val replaced = setOf(hunk.indexOf(LineKind.Removed, "two"), hunk.indexOf(LineKind.Added, "TWO"))
            repository.applyHunk(file, hunk, replaced, PatchUse.Discard)
            assertEquals(lines("one", "two", "three", "inserted", "four", "five"), read("a.txt"))
            assertEquals(original, git("show", ":a.txt"))

            val rest = fileDiff(DiffTarget.Worktree("a.txt"))
            repository.applyHunk(rest, rest.hunks.single(), null, PatchUse.Discard)
            assertEquals(original, read("a.txt"))
        }

    @Test
    fun stagesOneOfSeveralHunks() =
        repoTest {
            commit("init", "a.txt" to numbered(30))
            write("a.txt", numbered(30).replace("line 2\n", "line two\n").replace("line 28\n", "line twenty-eight\n"))
            val file = fileDiff(DiffTarget.Worktree("a.txt"))
            assertEquals(2, file.hunks.size)

            repository.applyHunk(file, file.hunks[1], null, PatchUse.Stage)

            assertEquals(numbered(30).replace("line 28\n", "line twenty-eight\n"), git("show", ":a.txt"))
        }

    @Test
    fun handlesAFileWithoutATrailingNewline() =
        repoTest {
            commit("init", "a.txt" to "one\ntwo")
            write("a.txt", "one\nTWO")
            val file = fileDiff(DiffTarget.Worktree("a.txt"))

            repository.applyHunk(file, file.hunks.single(), null, PatchUse.Stage)

            assertEquals("one\nTWO", git("show", ":a.txt"))
        }

    @Test
    fun stagingOnlyTheAddedLastLineOfAFileWithoutATrailingNewlineKeepsBothLines() =
        repoTest {
            commit("init", "a.txt" to "one\ntwo")
            write("a.txt", "one\nTWO")
            val file = fileDiff(DiffTarget.Worktree("a.txt"))
            val hunk = file.hunks.single()

            repository.applyHunk(file, hunk, setOf(hunk.indexOf(LineKind.Added, "TWO")), PatchUse.Stage)

            assertEquals("one\ntwo\nTWO", git("show", ":a.txt"))
            assertEquals("one\nTWO", read("a.txt"))
        }

    @Test
    fun discardingOnlyTheRemovedLastLineOfAFileWithoutATrailingNewlineKeepsBothLines() =
        repoTest {
            commit("init", "a.txt" to "one\ntwo")
            write("a.txt", "one\nTWO")
            val file = fileDiff(DiffTarget.Worktree("a.txt"))
            val hunk = file.hunks.single()

            repository.applyHunk(file, hunk, setOf(hunk.indexOf(LineKind.Removed, "two")), PatchUse.Discard)

            assertEquals("one\ntwo\nTWO", read("a.txt"))
            assertEquals("one\ntwo", git("show", ":a.txt"))
        }

    @Test
    fun unstagingOnlyTheRemovedLastLineOfAFileWithoutATrailingNewlineKeepsBothLines() =
        repoTest {
            commit("init", "a.txt" to "one\ntwo")
            write("a.txt", "one\nTWO")
            git("add", "a.txt")
            val file = fileDiff(DiffTarget.Index("a.txt"))
            val hunk = file.hunks.single()

            repository.applyHunk(file, hunk, setOf(hunk.indexOf(LineKind.Removed, "two")), PatchUse.Unstage)

            assertEquals("one\ntwo\nTWO", git("show", ":a.txt"))
            assertEquals("one\nTWO", read("a.txt"))
        }

    @Test
    fun stagesLinesOfAFileWithWindowsLineEndings() =
        repoTest {
            commit("init", "a.txt" to "one\r\ntwo\r\nthree\r\nfour\r\n")
            write("a.txt", "ONE\r\ntwo\r\nthree\r\nFOUR\r\n")
            val file = fileDiff(DiffTarget.Worktree("a.txt"))
            val hunk = file.hunks.single()

            val firstLine = setOf(hunk.indexOf(LineKind.Removed, "one\r"), hunk.indexOf(LineKind.Added, "ONE\r"))
            repository.applyHunk(file, hunk, firstLine, PatchUse.Stage)

            assertEquals("ONE\r\ntwo\r\nthree\r\nfour\r\n", git("show", ":a.txt"))
        }

    @Test
    fun unstagesLinesOfANewFile() =
        repoTest {
            commit("init", "a.txt" to "one\n")
            write("new.txt", lines("alpha", "beta", "gamma"))
            git("add", "new.txt")
            val file = fileDiff(DiffTarget.Index("new.txt"))
            val hunk = file.hunks.single()
            assertEquals(DiffStatus.Added, file.status)

            repository.applyHunk(file, hunk, setOf(hunk.indexOf(LineKind.Added, "beta")), PatchUse.Unstage)
            assertEquals(lines("alpha", "gamma"), git("show", ":new.txt"))

            val rest = fileDiff(DiffTarget.Index("new.txt"))
            repository.applyHunk(rest, rest.hunks.single(), null, PatchUse.Unstage)
            // With every line unstaged the file is no longer staged at all, not staged as empty.
            assertEquals(
                listOf(FileChange("new.txt", ChangeArea.Untracked, ChangeKind.Untracked)),
                repository.status().changes,
            )
            assertEquals(lines("alpha", "beta", "gamma"), read("new.txt"))
        }

    @Test
    fun stagesLinesOfADeletedFile() =
        repoTest {
            commit("init", "gone.txt" to lines("alpha", "beta", "gamma"))
            delete("gone.txt")
            val file = fileDiff(DiffTarget.Worktree("gone.txt"))
            val hunk = file.hunks.single()
            assertEquals(DiffStatus.Deleted, file.status)

            repository.applyHunk(file, hunk, setOf(hunk.indexOf(LineKind.Removed, "beta")), PatchUse.Stage)
            assertEquals(lines("alpha", "gamma"), git("show", ":gone.txt"))

            val rest = fileDiff(DiffTarget.Worktree("gone.txt"))
            repository.applyHunk(rest, rest.hunks.single(), null, PatchUse.Stage)
            // With every line staged the deletion itself is staged, not an empty file.
            assertEquals(
                listOf(FileChange("gone.txt", ChangeArea.Staged, ChangeKind.Deleted)),
                repository.status().changes,
            )
        }

    @Test
    fun stagesLinesOfAFileWithSpacesAndNonAsciiLettersInItsPath() =
        repoTest {
            val path = "docs dir/заметки v2.txt"
            commit("init", path to original)
            write(path, edited)
            val file = fileDiff(DiffTarget.Worktree(path))
            val hunk = file.hunks.single()
            assertEquals(path, file.path)

            val replaced = setOf(hunk.indexOf(LineKind.Removed, "two"), hunk.indexOf(LineKind.Added, "TWO"))
            repository.applyHunk(file, hunk, replaced, PatchUse.Stage)
            assertEquals(lines("one", "TWO", "three", "four", "five", "six"), git("show", ":$path"))

            val staged = fileDiff(DiffTarget.Index(path))
            repository.applyHunk(staged, staged.hunks.single(), null, PatchUse.Unstage)
            assertEquals(original, git("show", ":$path"))

            val unstaged = fileDiff(DiffTarget.Worktree(path))
            repository.applyHunk(unstaged, unstaged.hunks.single(), null, PatchUse.Discard)
            assertEquals(original, read(path))
        }

    @Test
    fun buildsNothingWhenNoChangedLineIsSelected() {
        val (file, hunk) = sample()
        assertNull(PatchBuilder.build(file, hunk, emptySet(), PatchUse.Stage))
        assertNull(PatchBuilder.build(file, hunk, setOf(0), PatchUse.Stage))
    }

    @Test
    fun rewritesUnselectedLinesForEachDirection() {
        val (file, hunk) = sample()
        val onlyAdded = setOf(hunk.indexOf(LineKind.Added, "TWO"))

        assertEquals(
            lines(
                "diff --git a/a.txt b/a.txt",
                "--- a/a.txt",
                "+++ b/a.txt",
                "@@ -1,3 +1,4 @@",
                " one",
                " two",
                "+TWO",
                " three",
            ),
            PatchBuilder.build(file, hunk, onlyAdded, PatchUse.Stage),
        )
        assertEquals(
            lines(
                "diff --git a/a.txt b/a.txt",
                "--- a/a.txt",
                "+++ b/a.txt",
                "@@ -1,2 +1,3 @@",
                " one",
                "+TWO",
                " three",
            ),
            PatchBuilder.build(file, hunk, onlyAdded, PatchUse.Unstage),
        )
    }

    @Test
    fun refusesWhatCannotBeAppliedInPart() {
        val (file, hunk) = sample()
        val cases =
            listOf(
                file.copy(binary = true) to PatchUse.Stage,
                file.copy(status = DiffStatus.Renamed, oldPath = "b.txt") to PatchUse.Stage,
                file.copy(status = DiffStatus.Copied, oldPath = "b.txt") to PatchUse.Unstage,
                file.copy(status = DiffStatus.Added, oldPath = null) to PatchUse.Stage,
                file.copy(status = DiffStatus.Deleted, newPath = null) to PatchUse.Unstage,
                file.copy(status = DiffStatus.Deleted, newPath = null) to PatchUse.Discard,
            )
        for ((unsupported, use) in cases) {
            assertFailsWith<UnsupportedPatchException> { PatchBuilder.build(unsupported, hunk, null, use) }
        }
    }

    @Test
    fun pairsRemovedAndAddedRunsForTheSplitView() {
        val context = DiffLine(LineKind.Context, "ctx", 1, 1)
        val removedA = DiffLine(LineKind.Removed, "a", 2, null)
        val removedB = DiffLine(LineKind.Removed, "b", 3, null)
        val addedA = DiffLine(LineKind.Added, "A", null, 2)
        val addedOnly = DiffLine(LineKind.Added, "new", null, 4)
        val tail = DiffLine(LineKind.Context, "tail", 4, 3)
        val hunk = Hunk(1, 4, 1, 4, "", listOf(context, removedA, removedB, addedA, tail, addedOnly))

        assertEquals(
            listOf(
                SplitRow(context, context),
                SplitRow(removedA, addedA),
                SplitRow(removedB, null),
                SplitRow(tail, tail),
                SplitRow(null, addedOnly),
            ),
            hunk.splitRows(),
        )
    }

    @Test
    fun reverseIsSetForUnstageAndDiscardOnly() {
        assertEquals(listOf(false, true, true), PatchUse.entries.map { it.reverse })
    }

    private fun sample(): Pair<FileDiff, Hunk> {
        val hunk =
            Hunk(
                oldStart = 1,
                oldCount = 3,
                newStart = 1,
                newCount = 3,
                section = "",
                lines =
                    listOf(
                        DiffLine(LineKind.Context, "one", 1, 1),
                        DiffLine(LineKind.Removed, "two", 2, null),
                        DiffLine(LineKind.Added, "TWO", null, 2),
                        DiffLine(LineKind.Context, "three", 3, 3),
                    ),
            )
        return FileDiff("a.txt", "a.txt", DiffStatus.Modified, hunks = listOf(hunk)) to hunk
    }

    @Test
    fun stagesLinesOfAFileWhoseNameHoldsATabOrANewline() =
        repoTest {
            for (path in listOf("tab\there.txt", "new\nline.txt")) {
                commit("init $path", path to original)
                write(path, edited)
                val file = fileDiff(DiffTarget.Worktree(path))
                assertEquals(path, file.path)

                repository.applyHunk(file, file.hunks.single(), null, PatchUse.Stage)

                assertEquals(edited, git("show", ":$path"))
            }
        }

    @Test
    fun quotesPatchPathsTheWayGitDoes() {
        assertEquals("a/plain.txt", PatchParser.quotePath("a/", "plain.txt"))
        assertEquals("a/we ird.txt", PatchParser.quotePath("a/", "we ird.txt"))
        assertEquals("\"a/tab\\there.txt\"", PatchParser.quotePath("a/", "tab\there.txt"))
        assertEquals("\"a/quo\\\"te.txt\"", PatchParser.quotePath("a/", "quo\"te.txt"))
        assertEquals("\"b/bell\\007.txt\"", PatchParser.quotePath("b/", "bell\u0007.txt"))
    }
}
