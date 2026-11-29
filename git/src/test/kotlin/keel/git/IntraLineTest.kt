package keel.git

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class IntraLineTest {
    private fun String.cut(ranges: List<IntRange>): List<String> = ranges.map { substring(it) }

    @Test
    fun highlightsTheWordsThatChanged() {
        val removed = "val total = price * count"
        val added = "val total = price * quantity"
        val highlights = assertNotNull(IntraLine.compare(removed, added))
        assertEquals(listOf("count"), removed.cut(highlights.removed))
        assertEquals(listOf("quantity"), added.cut(highlights.added))
    }

    @Test
    fun highlightsInsertionsAndDeletionsOnOneSideOnly() {
        val removed = "call(a, b)"
        val added = "call(a, b, c)"
        val highlights = assertNotNull(IntraLine.compare(removed, added))
        assertEquals(emptyList(), highlights.removed)
        assertEquals(listOf(", c"), added.cut(highlights.added))

        val back = assertNotNull(IntraLine.compare(added, removed))
        assertEquals(listOf(", c"), added.cut(back.removed))
        assertEquals(emptyList(), back.added)
    }

    @Test
    fun reportsSeveralSeparateChanges() {
        val removed = "fun load(path: String): Data"
        val added = "fun read(path: Path): Data"
        val highlights = assertNotNull(IntraLine.compare(removed, added))
        assertEquals(listOf("load", "String"), removed.cut(highlights.removed))
        assertEquals(listOf("read", "Path"), added.cut(highlights.added))
    }

    @Test
    fun identicalLinesHaveNoHighlights() {
        assertEquals(LineHighlights(emptyList(), emptyList()), IntraLine.compare("same text", "same text"))
    }

    @Test
    fun givesUpOnUnrelatedEmptyOrHugeLines() {
        assertNull(IntraLine.compare("alpha beta gamma", "one-two-three-four"))
        assertNull(IntraLine.compare("", "added"))
        assertNull(IntraLine.compare("removed", ""))
        val huge = "x ".repeat(IntraLine.MAX_LINE_LENGTH)
        assertNull(IntraLine.compare(huge, huge + "y"))
    }

    @Test
    fun pairsRemovedAndAddedLinesOfAHunk() {
        val patch =
            lines(
                "diff --git a/a.kt b/a.kt",
                "--- a/a.kt",
                "+++ b/a.kt",
                "@@ -1,7 +1,7 @@",
                " keep",
                "-val a = first()",
                "-val b = second()",
                "-dropped entirely here",
                "+val a = primary()",
                "+val b = backup()",
                " middle",
                "+brand new line",
                " end",
                "-old tail = 1",
                "+old tail = 2",
            )
        val hunk =
            PatchParser
                .parse(patch)
                .single()
                .hunks
                .single()

        val highlights = IntraLine.forHunk(hunk)

        assertEquals(setOf(1, 2, 4, 5, 9, 10), highlights.keys)
        assertEquals(listOf("first"), highlights.getValue(1).map { hunk.lines[1].text.substring(it) })
        assertEquals(listOf("primary"), highlights.getValue(4).map { hunk.lines[4].text.substring(it) })
        assertEquals(listOf("second"), highlights.getValue(2).map { hunk.lines[2].text.substring(it) })
        assertEquals(listOf("backup"), highlights.getValue(5).map { hunk.lines[5].text.substring(it) })
        assertEquals(listOf("1"), highlights.getValue(9).map { hunk.lines[9].text.substring(it) })
        assertEquals(listOf("2"), highlights.getValue(10).map { hunk.lines[10].text.substring(it) })
    }
}
