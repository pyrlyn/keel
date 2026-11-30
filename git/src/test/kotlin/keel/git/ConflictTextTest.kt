package keel.git

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConflictTextTest {
    private val merge =
        lines(
            "intro",
            "<<<<<<< HEAD",
            "ours 1",
            "ours 2",
            "=======",
            "theirs 1",
            ">>>>>>> topic",
            "middle",
            "<<<<<<< HEAD",
            "second ours",
            "=======",
            ">>>>>>> topic",
            "outro",
        )

    private val diff3 =
        lines("<<<<<<< ours", "mine", "||||||| base", "original", "=======", "yours", ">>>>>>> theirs")

    @Test
    fun parsesTextAndConflictSegments() {
        val segments = ConflictText.parse(merge)
        assertEquals(
            listOf(
                ResultSegment.Text(listOf("intro")),
                ResultSegment.Conflict(listOf("ours 1", "ours 2"), null, listOf("theirs 1"), "HEAD", "topic"),
                ResultSegment.Text(listOf("middle")),
                ResultSegment.Conflict(listOf("second ours"), null, emptyList(), "HEAD", "topic"),
                ResultSegment.Text(listOf("outro", "")),
            ),
            segments,
        )
        assertTrue(ConflictText.hasMarkers(merge))
        assertEquals(2, ConflictText.conflictCount(merge))
    }

    @Test
    fun rendersBackToTheSameText() {
        assertEquals(merge, ConflictText.render(ConflictText.parse(merge)))
        assertEquals(diff3, ConflictText.render(ConflictText.parse(diff3)))
        val plain = "no conflict here\n"
        assertEquals(plain, ConflictText.render(ConflictText.parse(plain)))
        assertFalse(ConflictText.hasMarkers(plain))
    }

    @Test
    fun readsTheBaseSectionOfDiff3Style() {
        val conflict = ConflictText.parse(diff3).first() as ResultSegment.Conflict
        assertEquals(listOf("original"), conflict.base)
        assertEquals(listOf("mine"), conflict.lines(ConflictSide.Ours))
        assertEquals(listOf("yours"), conflict.lines(ConflictSide.Theirs))
        assertEquals(listOf("original"), conflict.lines(ConflictSide.Base))
        assertEquals("ours", conflict.oursLabel)
        assertEquals("theirs", conflict.theirsLabel)
        assertEquals("base", conflict.baseLabel)

        val twoWay = ConflictText.parse(merge)[1] as ResultSegment.Conflict
        assertNull(twoWay.base)
        assertTrue(twoWay.lines(ConflictSide.Base).isEmpty())
    }

    @Test
    fun choosesOursTheirsOrBoth() {
        val segments = ConflictText.parse(merge)

        val ours = ConflictText.choose(segments, 0, listOf(ConflictSide.Ours))
        assertEquals(1, ConflictText.conflictCount(ConflictText.render(ours)))
        assertTrue(ConflictText.render(ours).startsWith(lines("intro", "ours 1", "ours 2", "middle", "<<<<<<< HEAD")))

        val theirs = ConflictText.choose(segments, 1, listOf(ConflictSide.Theirs))
        assertTrue(ConflictText.render(theirs).endsWith(lines("middle", "outro")))

        val both = ConflictText.choose(ours, 0, listOf(ConflictSide.Theirs, ConflictSide.Ours))
        assertEquals(lines("intro", "ours 1", "ours 2", "middle", "second ours", "outro"), ConflictText.render(both))
        assertFalse(ConflictText.hasMarkers(ConflictText.render(both)))

        assertEquals(segments, ConflictText.choose(segments, 5, listOf(ConflictSide.Ours)))
    }

    @Test
    fun leavesMarkerLookalikesAndUnfinishedBlocksAlone() {
        val heading = lines("Title", "=======", "<<<<<<<not a marker", "body")
        assertFalse(ConflictText.hasMarkers(heading))
        assertEquals(heading, ConflictText.render(ConflictText.parse(heading)))

        val unfinished = lines("<<<<<<< HEAD", "ours", "=======", "theirs")
        assertFalse(ConflictText.hasMarkers(unfinished))
        assertEquals(unfinished, ConflictText.render(ConflictText.parse(unfinished)))
    }

    @Test
    fun readsMarkersInFilesWithWindowsLineEndings() {
        val text = "a\r\n<<<<<<< HEAD\r\nours\r\n=======\r\ntheirs\r\n>>>>>>> topic\r\nb\r\n"
        val conflict = ConflictText.parse(text).filterIsInstance<ResultSegment.Conflict>().single()
        assertEquals(listOf("ours\r"), conflict.ours)
        assertEquals(listOf("theirs\r"), conflict.theirs)
        assertEquals(
            "a\r\nours\r\nb\r\n",
            ConflictText.render(ConflictText.choose(ConflictText.parse(text), 0, listOf(ConflictSide.Ours))),
        )
    }

    @Test
    fun readsTheMarkersGitWrites() =
        repoTest {
            commit("base", "a.txt" to lines("one", "two", "three"))
            git("switch", "--create", "topic")
            commit("theirs", "a.txt" to lines("one", "THEIRS", "three"))
            git("switch", "main")
            commit("ours", "a.txt" to lines("one", "OURS", "three"))
            git("config", "merge.conflictStyle", "zdiff3")
            failureKind { repository.merge("topic") }

            val segments = ConflictText.parse(read("a.txt"))
            assertEquals(
                listOf(
                    ResultSegment.Text(listOf("one")),
                    ResultSegment.Conflict(listOf("OURS"), listOf("two"), listOf("THEIRS"), "HEAD", "topic"),
                    ResultSegment.Text(listOf("three", "")),
                ),
                // The base marker is labelled with the merge base's abbreviated hash.
                segments.map { if (it is ResultSegment.Conflict) it.copy(baseLabel = "") else it },
            )
            assertEquals(read("a.txt"), ConflictText.render(segments))
        }
}
