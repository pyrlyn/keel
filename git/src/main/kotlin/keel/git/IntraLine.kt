package keel.git

import com.github.difflib.DiffUtils
import com.github.difflib.patch.DeltaType

/** Character ranges of one line that differ from its counterpart, for word-level highlights. */
data class LineHighlights(
    val removed: List<IntRange>,
    val added: List<IntRange>,
)

/** Word-level comparison of a removed line with the added line that replaced it. */
object IntraLine {
    /** Lines longer than this are not compared: the highlight would cost more than it tells. */
    const val MAX_LINE_LENGTH = 2_000

    /** When more than this share of the tokens differ, the lines are unrelated and nothing is highlighted. */
    private const val MAX_CHANGED_RATIO = 0.8

    private val token = Regex("""\w+|\s+|[^\w\s]""")

    fun compare(
        removed: String,
        added: String,
    ): LineHighlights? {
        if (removed.length > MAX_LINE_LENGTH || added.length > MAX_LINE_LENGTH) return null
        val old = token.findAll(removed).toList()
        val new = token.findAll(added).toList()
        if (old.isEmpty() || new.isEmpty()) return null
        val patch = DiffUtils.diff(old.map { it.value }, new.map { it.value })
        val removedRanges = mutableListOf<IntRange>()
        val addedRanges = mutableListOf<IntRange>()
        var changedTokens = 0
        for (delta in patch.deltas) {
            if (delta.type == DeltaType.EQUAL) continue
            changedTokens += delta.source.size() + delta.target.size()
            span(old, delta.source.position, delta.source.size())?.let { removedRanges += it }
            span(new, delta.target.position, delta.target.size())?.let { addedRanges += it }
        }
        val unrelated = changedTokens > (old.size + new.size) * MAX_CHANGED_RATIO
        return if (unrelated) null else LineHighlights(removedRanges, addedRanges)
    }

    private fun span(
        tokens: List<MatchResult>,
        position: Int,
        size: Int,
    ): IntRange? {
        if (size == 0) return null
        return tokens[position].range.first..tokens[position + size - 1].range.last
    }

    /**
     * Highlights for every changed line of [hunk], keyed by the line's index in the hunk.
     *
     * The n-th removed line of a run is compared with the n-th added line of the run that follows.
     */
    fun forHunk(hunk: Hunk): Map<Int, List<IntRange>> {
        val result = mutableMapOf<Int, List<IntRange>>()
        val removed = mutableListOf<Int>()
        val added = mutableListOf<Int>()

        fun flush() {
            for ((old, new) in removed.zip(added)) {
                val highlights = compare(hunk.lines[old].text, hunk.lines[new].text) ?: continue
                result[old] = highlights.removed
                result[new] = highlights.added
            }
            removed.clear()
            added.clear()
        }
        hunk.lines.forEachIndexed { index, line ->
            when (line.kind) {
                LineKind.Removed -> {
                    if (added.isNotEmpty()) flush()
                    removed += index
                }

                LineKind.Added -> {
                    added += index
                }

                LineKind.Context -> {
                    flush()
                }
            }
        }
        flush()
        return result
    }
}
