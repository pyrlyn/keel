package keel.git

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiffTest {
    @Test
    fun parsesAModifiedFileWithLineNumbersAndSection() {
        val patch =
            lines(
                "diff --git a/a.txt b/a.txt",
                "index 1111111..2222222 100644",
                "--- a/a.txt",
                "+++ b/a.txt",
                "@@ -4,4 +4,3 @@ fun main()",
                " one",
                "-two",
                "+TWO",
                " three",
                "--- not a header",
            )
        val file = PatchParser.parse(patch).single()
        assertEquals("a.txt", file.oldPath)
        assertEquals("a.txt", file.newPath)
        assertEquals(DiffStatus.Modified, file.status)
        val hunk = file.hunks.single()
        assertEquals("@@ -4,4 +4,3 @@ fun main()", hunk.header)
        assertEquals(
            listOf(
                DiffLine(LineKind.Context, "one", 4, 4),
                DiffLine(LineKind.Removed, "two", 5, null),
                DiffLine(LineKind.Added, "TWO", null, 5),
                DiffLine(LineKind.Context, "three", 6, 6),
                // Counts in the hunk header decide where it ends, so this stays a removed line.
                DiffLine(LineKind.Removed, "-- not a header", 7, null),
            ),
            hunk.lines,
        )
        assertEquals(setOf(1, 2, 4), hunk.changedIndexes)
        assertEquals(3, file.changedLineCount)
    }

    @Test
    fun parsesAddedDeletedRenamedBinaryAndModeChanges() {
        val patch =
            lines(
                "diff --git a/new.txt b/new.txt",
                "new file mode 100644",
                "index 0000000..3333333",
                "--- /dev/null",
                "+++ b/new.txt",
                "@@ -0,0 +1 @@",
                "+hello",
                "\\ No newline at end of file",
                "diff --git a/gone.txt b/gone.txt",
                "deleted file mode 100644",
                "index 3333333..0000000",
                "--- a/gone.txt",
                "+++ /dev/null",
                "@@ -1 +0,0 @@",
                "-bye",
                "diff --git a/old name.txt b/new name.txt",
                "similarity index 100%",
                "rename from old name.txt",
                "rename to new name.txt",
                "diff --git a/bin.dat b/bin.dat",
                "index 1111111..2222222 100644",
                "Binary files a/bin.dat and b/bin.dat differ",
                "diff --git a/run.sh b/run.sh",
                "old mode 100644",
                "new mode 100755",
            )
        val files = PatchParser.parse(patch)
        val (added, deleted, renamed) = files
        val binary = files[3]
        val mode = files[4]

        assertEquals(DiffStatus.Added, added.status)
        assertNull(added.oldPath)
        assertEquals("new.txt", added.path)
        assertEquals("100644", added.newMode)
        assertEquals(listOf(DiffLine(LineKind.Added, "hello", null, 1, noNewline = true)), added.hunks.single().lines)

        assertEquals(DiffStatus.Deleted, deleted.status)
        assertNull(deleted.newPath)
        assertEquals("gone.txt", deleted.path)
        assertEquals(listOf(DiffLine(LineKind.Removed, "bye", 1, null)), deleted.hunks.single().lines)

        assertEquals(DiffStatus.Renamed, renamed.status)
        assertEquals("old name.txt", renamed.oldPath)
        assertEquals("new name.txt", renamed.newPath)
        assertTrue(renamed.hunks.isEmpty())

        assertTrue(binary.binary)
        assertEquals("bin.dat", binary.path)

        assertEquals("100644", mode.oldMode)
        assertEquals("100755", mode.newMode)
        assertEquals("run.sh", mode.path)
    }

    @Test
    fun marksNoNewlineOnBothSides() {
        val patch =
            lines(
                "diff --git a/a.txt b/a.txt",
                "--- a/a.txt",
                "+++ b/a.txt",
                "@@ -1 +1 @@",
                "-old",
                "\\ No newline at end of file",
                "+new",
                "\\ No newline at end of file",
            )
        val hunk =
            PatchParser
                .parse(patch)
                .single()
                .hunks
                .single()
        assertEquals(
            listOf(
                DiffLine(LineKind.Removed, "old", 1, null, noNewline = true),
                DiffLine(LineKind.Added, "new", null, 1, noNewline = true),
            ),
            hunk.lines,
        )
    }

    @Test
    fun unquotesPathsGitEscapes() {
        assertEquals("plain.txt", PatchParser.unquote("plain.txt"))
        assertEquals("tab\there.txt", PatchParser.unquote("\"tab\\there.txt\""))
        assertEquals("quote\"and\\slash", PatchParser.unquote("\"quote\\\"and\\\\slash\""))
        assertEquals("é.txt", PatchParser.unquote("\"\\303\\251.txt\""))

        val patch =
            lines(
                "diff --git \"a/tab\\there.txt\" \"b/tab\\there.txt\"",
                "--- \"a/tab\\there.txt\"",
                "+++ \"b/tab\\there.txt\"",
                "@@ -1 +1 @@",
                "-a",
                "+b",
            )
        assertEquals("tab\there.txt", PatchParser.parse(patch).single().path)
    }

    @Test
    fun parsesACombinedDiffAsAPointerOnly() {
        val patch =
            lines(
                "diff --cc clash.txt",
                "index 1111111,2222222..0000000",
                "--- a/clash.txt",
                "+++ b/clash.txt",
                "@@@ -1,1 -1,1 +1,5 @@@",
            )
        val file = PatchParser.parse(patch).single()
        assertTrue(file.combined)
        assertEquals("clash.txt", file.path)
        assertTrue(file.hunks.isEmpty())
    }

    @Test
    fun keepsCarriageReturnsInsideLines() {
        val header = "diff --git a/a.txt b/a.txt\n--- a/a.txt\n+++ b/a.txt\n@@ -1,2 +1,2 @@\n"
        val patch = header + "-one\r\n+ONE\r\n two\rstill two\r\n"
        val hunk =
            PatchParser
                .parse(patch)
                .single()
                .hunks
                .single()
        assertEquals(listOf("one\r", "ONE\r", "two\rstill two\r"), hunk.lines.map { it.text })
    }

    @Test
    fun diffsTheWorkingTreeAndTheIndex() =
        repoTest {
            commit("init", "a.txt" to lines("one", "two", "three"))
            write("a.txt", lines("one", "TWO", "three"))

            val unstaged = fileDiff(DiffTarget.Worktree("a.txt"))
            assertEquals(
                listOf("two", "TWO"),
                unstaged.hunks
                    .single()
                    .lines
                    .filter { it.kind != LineKind.Context }
                    .map { it.text },
            )
            assertTrue(files(DiffTarget.Index("a.txt")).isEmpty())

            git("add", "a.txt")
            assertTrue(files(DiffTarget.Worktree("a.txt")).isEmpty())
            assertEquals(2, fileDiff(DiffTarget.Index("a.txt")).changedLineCount)
        }

    @Test
    fun showsAnUntrackedFileAsAllAdded() =
        repoTest {
            commit("init", "a.txt" to "one\n")
            write("docs/new file.txt", lines("alpha", "beta"))
            write("blob.bin", "a\u0000b")

            val file = fileDiff(DiffTarget.Untracked("docs/new file.txt"))
            assertEquals(DiffStatus.Added, file.status)
            assertEquals("docs/new file.txt", file.path)
            assertEquals(
                listOf("alpha", "beta"),
                file.hunks
                    .single()
                    .lines
                    .map { it.text },
            )
            assertTrue(
                file.hunks
                    .single()
                    .lines
                    .all { it.kind == LineKind.Added },
            )

            val binary = fileDiff(DiffTarget.Untracked("blob.bin"))
            assertTrue(binary.binary)
            assertEquals("blob.bin", binary.path)
        }

    @Test
    fun diffsCommitsRangesAndStashes() =
        repoTest {
            val first = commit("first", "a.txt" to "one\n", "b.txt" to "bee\n")
            val second = commit("second", "a.txt" to "two\n", "b.txt" to "BEE\n")

            val root = files(DiffTarget.Commit(first))
            assertEquals(listOf("a.txt", "b.txt"), root.map { it.path })
            assertTrue(root.all { it.status == DiffStatus.Added })

            assertEquals(listOf("a.txt", "b.txt"), files(DiffTarget.Commit(second)).map { it.path })
            assertEquals("b.txt", fileDiff(DiffTarget.Commit(second, "b.txt")).path)

            val range = files(DiffTarget.Range(first, second))
            assertEquals(listOf(DiffStatus.Modified, DiffStatus.Modified), range.map { it.status })
            assertEquals("a.txt", fileDiff(DiffTarget.Range(first, second, "a.txt")).path)

            write("a.txt", "three\n")
            write("untracked.txt", "new\n")
            git("stash", "push", "--include-untracked")
            val stashed = files(DiffTarget.Stash("stash@{0}"))
            assertEquals(setOf("a.txt", "untracked.txt"), stashed.map { it.path }.toSet())
        }

    @Test
    fun diffsAMergeAgainstItsFirstParent() =
        repoTest {
            commit("base", "a.txt" to "one\n")
            git("switch", "--create", "topic")
            commit("topic", "b.txt" to "bee\n")
            git("switch", "main")
            commit("main", "c.txt" to "sea\n")
            git("merge", "--no-edit", "topic")

            assertEquals(listOf("b.txt"), files(DiffTarget.Commit(head())).map { it.path })
        }

    @Test
    fun ignoresWhitespaceOnRequestAndHonoursContextLines() =
        repoTest {
            commit("init", "a.txt" to numbered(9))
            write("a.txt", numbered(9).replace("line 5\n", "line   5\n"))

            assertEquals(2, fileDiff(DiffTarget.Worktree("a.txt")).changedLineCount)
            assertTrue(files(DiffTarget.Worktree("a.txt"), DiffOptions(ignoreWhitespace = true)).isEmpty())
            assertEquals(
                4,
                fileDiff(DiffTarget.Worktree("a.txt"), DiffOptions(contextLines = 1))
                    .hunks
                    .single()
                    .lines.size,
            )
        }

    @Test
    fun asksBeforeLoadingAVeryLargeDiff() =
        repoTest {
            commit("init", "a.txt" to "one\n")
            val lineCount = DiffOptions.LARGE_DIFF_LINES + 1
            write("big.txt", numbered(lineCount))

            val guarded = repository.diff(DiffTarget.Untracked("big.txt"))
            assertEquals(DiffResult.TooLarge(lineCount), guarded)

            val allowed = repository.diff(DiffTarget.Untracked("big.txt"), DiffOptions(allowLarge = true))
            assertEquals(lineCount, assertIs<DiffResult.Loaded>(allowed).files.single().changedLineCount)
        }

    @Test
    fun readsRenamesWithEdits() =
        repoTest {
            commit("init", "old.txt" to numbered(20))
            git("mv", "old.txt", "new.txt")
            write("new.txt", numbered(20).replace("line 10\n", "line ten\n"))
            git("add", "--all")

            val file = fileDiff(DiffTarget.Index("new.txt"))
            // Asking for one path hides the other half of the rename, so Git reports a new file.
            assertEquals("new.txt", file.path)
            assertFalse(file.binary)

            val commit = commit("rename")
            val renamed = fileDiff(DiffTarget.Commit(commit))
            assertEquals(DiffStatus.Renamed, renamed.status)
            assertEquals("old.txt", renamed.oldPath)
            assertEquals("new.txt", renamed.newPath)
            assertEquals(2, renamed.changedLineCount)
        }

    @Test
    fun numstatCountsTextAndSkipsBinary() {
        assertEquals(7, NumstatParser.changedLines("3\t2\ta.txt\n-\t-\tbin.dat\n1\t1\tb.txt\n"))
    }

    @Test
    fun diffsOnlyTheNamedPathWhenItLooksLikeAGlob() =
        repoTest {
            commit("init", "[ab].txt" to "one\n", "a.txt" to "one\n")
            write("[ab].txt", "two\n")
            write("a.txt", "two\n")
            write("n?.txt", "new\n")
            write("n1.txt", "new\n")

            assertEquals(listOf("[ab].txt"), files(DiffTarget.Worktree("[ab].txt")).map { it.path })
            git("add", "--all")
            assertEquals(listOf("[ab].txt"), files(DiffTarget.Index("[ab].txt")).map { it.path })
            assertEquals(listOf("n?.txt"), files(DiffTarget.Untracked("n?.txt")).map { it.path })
        }
}
