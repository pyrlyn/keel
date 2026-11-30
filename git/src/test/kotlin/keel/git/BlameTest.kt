package keel.git

import keel.git.testing.TempRepo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BlameTest {
    @Test
    fun attributesEachLineAndGroupsNeighbours() =
        repoTest {
            val first = commit("Write file", "a.txt" to lines("one", "two", "three", "four"))
            val second = commit("Edit middle", "a.txt" to lines("one", "TWO", "THREE", "four"))

            val blame = repository.blame("a.txt")

            assertEquals("a.txt", blame.path)
            assertEquals(listOf(1, 2, 3, 4), blame.lines.map { it.number })
            assertEquals(listOf("one", "TWO", "THREE", "four"), blame.lines.map { it.text })
            assertEquals(listOf(first, second, second, first), blame.lines.map { it.hash })
            assertEquals(listOf(first to 1, second to 2, first to 1), blame.groups.map { it.hash to it.lines.size })
            assertEquals(2, blame.groups[1].first.number)

            val edited = blame.lines[1]
            assertEquals(TempRepo.USER_NAME, edited.author)
            assertEquals(TempRepo.USER_EMAIL, edited.authorEmail)
            assertEquals("Edit middle", edited.summary)
            assertEquals(first, edited.previousHash)
            assertEquals("a.txt", edited.previousPath)
            assertEquals(second.take(Commit.SHORT_HASH_LENGTH), edited.shortHash)
            assertFalse(edited.uncommitted)
            assertNull(blame.lines[0].previousHash)
        }

    @Test
    fun blamesAnOlderRevisionAndFollowsARename() =
        repoTest {
            val first = commit("Write file", "old.txt" to numbered(10))
            git("mv", "old.txt", "new.txt")
            commit("Rename", "new.txt" to numbered(10).replace("line 5\n", "line five\n"))

            val older = repository.blame("old.txt", revision = first)
            assertEquals(10, older.lines.size)
            assertTrue(older.lines.all { it.hash == first })

            val renamed = repository.blame("new.txt")
            assertEquals("old.txt", renamed.lines.first().path)
            assertEquals("new.txt", renamed.lines[4].path)
            assertEquals("old.txt", renamed.lines[4].previousPath)
        }

    @Test
    fun creditsMovedLinesToTheirOriginOnRequest() =
        repoTest {
            val body = (1..12).joinToString("") { "fun helper$it() = compute($it) + offset$it\n" }
            val first = commit("Write helpers", "a.kt" to body, "b.kt" to "package b\n")
            val second = commit("Move helpers", "a.kt" to "package a\n", "b.kt" to "package b\n$body")

            val plain = repository.blame("b.kt")
            assertEquals(second, plain.lines.last().hash)

            val detected = repository.blame("b.kt", detectMoves = true)
            assertEquals(first, detected.lines.last().hash)
            assertEquals("a.kt", detected.lines.last().path)
        }

    @Test
    fun keepsCarriageReturnsOutOfTheWay() =
        repoTest {
            commit("Windows file", "a.txt" to "one\r\ntwo\rhalf\r\n")

            val blame = repository.blame("a.txt")
            assertEquals(listOf(1, 2), blame.lines.map { it.number })
            assertEquals("two\rhalf\r", blame.lines[1].text)
        }

    @Test
    fun refusesBinaryFilesAndMissingPaths() =
        repoTest {
            commit("init", "blob.bin" to "a\u0000b\n", "a.txt" to "one\n")

            assertEquals("blob.bin", assertFailsWith<BinaryFileException> { repository.blame("blob.bin") }.path)
            assertFailsWith<BinaryFileException> { repository.fileAt("HEAD", "blob.bin") }
            assertEquals(GitErrorKind.PathMissing, failureKind { repository.blame("missing.txt") })
            // A revision is never read as an option, however it is spelled.
            assertFailsWith<GitException> { repository.blame("a.txt", revision = "--help") }
            assertFailsWith<GitException> { repository.blame("a.txt", revision = "-bad") }
            assertFailsWith<GitException> { repository.blame("a.txt", revision = "no-such-branch") }
        }

    @Test
    fun readsAFileAtARevision() =
        repoTest {
            val first = commit("first", "dir/a.txt" to "one\n")
            commit("second", "dir/a.txt" to "two\n")

            assertEquals("one\n", repository.fileAt(first, "dir/a.txt"))
            assertEquals("two\n", repository.fileAt("HEAD", "dir/a.txt"))
            assertEquals(GitErrorKind.PathMissing, failureKind { repository.fileAt(first, "nope.txt") })
        }

    @Test
    fun parsesUncommittedLinesFromPorcelainOutput() {
        val zero = "0".repeat(40)
        val real = "a".repeat(40)
        val output =
            lines(
                "$real 1 1 1",
                "author Ada",
                "author-mail <ada@example.com>",
                "author-time 1704067200",
                "author-tz +0000",
                "summary Write file",
                "filename a.txt",
                "\tcommitted",
                "$zero 2 2 1",
                "author Not Committed Yet",
                "author-mail <not.committed.yet>",
                "author-time 1704067300",
                "summary Version of a.txt from a.txt",
                "previous $real a.txt",
                "filename a.txt",
                "\tlocal edit",
                "$real 3 3 1",
                "\t",
            )
        val parsed = BlameParser.parse(output, "a.txt")
        assertEquals(listOf("committed", "local edit", ""), parsed.map { it.text })
        assertEquals(listOf(false, true, false), parsed.map { it.uncommitted })
        assertEquals("Ada", parsed[2].author)
        assertEquals(1_704_067_200L, parsed[0].authorTime.epochSecond)
        assertEquals(real, parsed[1].previousHash)
    }
}
