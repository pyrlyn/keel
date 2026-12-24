package keel.git

/** What a partial patch is for; it decides how the lines the user did not select are rewritten. */
enum class PatchUse {
    /** Working-tree diff applied forward to the index. */
    Stage,

    /** Index diff applied in reverse to the index. */
    Unstage,

    /** Working-tree diff applied in reverse to the working tree. */
    Discard,
    ;

    val reverse: Boolean get() = this != Stage
}

class UnsupportedPatchException(
    message: String,
) : Exception(message)

/**
 * Builds the patch that stages, unstages or discards part of a file.
 *
 * This is the edit `git add -p` makes to a hunk: an unselected change must look as if it were not part of
 * the patch. Applied forward, an unselected removal becomes context and an unselected addition is dropped;
 * applied in reverse it is the other way round.
 */
object PatchBuilder {
    /**
     * @param selected indexes into [hunk]'s lines; null takes the whole hunk.
     * @return the patch text, or null when no changed line is selected.
     */
    fun build(
        file: FileDiff,
        hunk: Hunk,
        selected: Set<Int>?,
        use: PatchUse,
    ): String? {
        requireSupported(file, use)
        val picked = selected ?: hunk.changedIndexes
        if (picked.none { it in hunk.changedIndexes }) return null
        val lines = rewrite(hunk, picked, use)
        val oldCount = lines.count { it.kind != LineKind.Added }
        val newCount = lines.count { it.kind != LineKind.Removed }
        val lastOld = lines.indexOfLast { it.kind != LineKind.Added }
        val lastNew = lines.indexOfLast { it.kind != LineKind.Removed }
        return buildString {
            append(fileHeader(file, use, oldCount, newCount))
            append("@@ -${hunk.oldStart},$oldCount +${hunk.newStart},$newCount @@\n")
            lines.forEachIndexed { index, line ->
                // Only the last line of a side can lack its newline. An unselected line turned into context may
                // now be followed by other lines on one side; there it gets its newline back, and Git would
                // otherwise glue the next line onto it.
                val oldEnds = line.noNewline && index == lastOld
                val newEnds = line.noNewline && index == lastNew
                when {
                    line.kind == LineKind.Removed -> {
                        patchLine(LineKind.Removed, line.text, oldEnds)
                    }

                    line.kind == LineKind.Added -> {
                        patchLine(LineKind.Added, line.text, newEnds)
                    }

                    oldEnds == newEnds -> {
                        patchLine(LineKind.Context, line.text, oldEnds)
                    }

                    // A context line can carry the marker for both sides or neither, so it is split in two.
                    else -> {
                        patchLine(LineKind.Removed, line.text, oldEnds)
                        patchLine(LineKind.Added, line.text, newEnds)
                    }
                }
            }
        }
    }

    private fun StringBuilder.patchLine(
        kind: LineKind,
        text: String,
        noNewline: Boolean,
    ) {
        append(kind.prefix).append(text).append('\n')
        if (noNewline) append(NO_NEWLINE_MARKER).append('\n')
    }

    /**
     * Taking every line of a new file out of the index, or staging every line of a deleted one, is the
     * file-level change itself; without the mode headers Git would leave an empty file staged instead.
     */
    private fun fileHeader(
        file: FileDiff,
        use: PatchUse,
        oldCount: Int,
        newCount: Int,
    ): String {
        val path = file.path
        val oldSide = PatchParser.quotePath("a/", path)
        val newSide = PatchParser.quotePath("b/", path)
        val creates = file.status == DiffStatus.Added && use == PatchUse.Unstage && oldCount == 0
        val deletes = file.status == DiffStatus.Deleted && use == PatchUse.Stage && newCount == 0
        return buildString {
            append("diff --git $oldSide $newSide\n")
            if (creates) append("new file mode ${file.newMode ?: REGULAR_FILE_MODE}\n")
            if (deletes) append("deleted file mode ${file.oldMode ?: REGULAR_FILE_MODE}\n")
            append(if (creates) "--- $NULL_DEVICE\n" else "--- $oldSide\n")
            append(if (deletes) "+++ $NULL_DEVICE\n" else "+++ $newSide\n")
        }
    }

    private fun rewrite(
        hunk: Hunk,
        picked: Set<Int>,
        use: PatchUse,
    ): List<DiffLine> {
        // The side that already exists where the patch lands: its unselected lines stay, as context.
        val keptAsContext = if (use.reverse) LineKind.Added else LineKind.Removed
        return hunk.lines.mapIndexedNotNull { index, line ->
            when {
                line.kind == LineKind.Context || index in picked -> line
                line.kind == keptAsContext -> line.copy(kind = LineKind.Context)
                else -> null
            }
        }
    }

    private fun requireSupported(
        file: FileDiff,
        use: PatchUse,
    ) {
        val reason =
            when {
                file.binary -> {
                    "Binary files can only be changed as a whole file."
                }

                file.status == DiffStatus.Renamed || file.status == DiffStatus.Copied -> {
                    "A renamed file can only be staged or unstaged as a whole file."
                }

                file.status == DiffStatus.Added && use == PatchUse.Stage -> {
                    "A new file can only be staged as a whole file."
                }

                file.status == DiffStatus.Deleted && use.reverse -> {
                    "A deleted file can only be restored as a whole file."
                }

                else -> {
                    return
                }
            }
        throw UnsupportedPatchException(reason)
    }

    private const val NO_NEWLINE_MARKER = "\\ No newline at end of file"
    private const val REGULAR_FILE_MODE = "100644"
}

/** One row of the split (side-by-side) view; a side is null where the other side has no counterpart. */
data class SplitRow(
    val left: DiffLine?,
    val right: DiffLine?,
)

/** Pairs each run of removed lines with the run of added lines that follows it. */
fun Hunk.splitRows(): List<SplitRow> {
    val rows = mutableListOf<SplitRow>()
    val removed = ArrayDeque<DiffLine>()
    val added = ArrayDeque<DiffLine>()

    fun flush() {
        while (removed.isNotEmpty() || added.isNotEmpty()) {
            rows += SplitRow(removed.removeFirstOrNull(), added.removeFirstOrNull())
        }
    }
    for (line in lines) {
        when (line.kind) {
            LineKind.Removed -> {
                if (added.isNotEmpty()) flush()
                removed += line
            }

            LineKind.Added -> {
                added += line
            }

            LineKind.Context -> {
                flush()
                rows += SplitRow(line, line)
            }
        }
    }
    flush()
    return rows
}
