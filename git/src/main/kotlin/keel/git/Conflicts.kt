package keel.git

import java.nio.file.Files
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists

/** The three versions Git keeps of a conflicted file. */
enum class ConflictSide(
    val stage: Int,
    val label: String,
) {
    Base(stage = 1, label = "Base"),
    Ours(stage = 2, label = "Ours"),
    Theirs(stage = 3, label = "Theirs"),
}

data class ConflictFile(
    val path: String,
    /** False while Git still lists the path as unmerged. */
    val resolved: Boolean,
    /** The sides that have this file; a missing side means it was deleted or never existed there. */
    val sides: Set<ConflictSide>,
)

/**
 * Files of the current operation that conflicted, including the ones already marked resolved.
 *
 * Resolved files come from Git's resolve-undo records, so the list survives an app restart and a
 * resolution can still be taken back.
 */
suspend fun Repository.conflictFiles(): List<ConflictFile> {
    val unmerged = StageParser.parse(query("ls-files", "--unmerged", "-z"))
    // Resolve-undo records outlive the commit that concludes an operation; by then they describe the past.
    if (unmerged.isEmpty() && operationState() == null) return emptyList()
    val undone = StageParser.parse(query("ls-files", "--resolve-undo", "-z")).filterKeys { it !in unmerged }
    val files =
        unmerged.map { (path, sides) -> ConflictFile(path, resolved = false, sides) } +
            undone.map { (path, sides) -> ConflictFile(path, resolved = true, sides) }
    return files.sortedBy { it.path }
}

/** One side's version of [path] as text; null when that side has no such file. */
suspend fun Repository.conflictSide(
    path: String,
    side: ConflictSide,
): String? = run(listOf("show", ":${side.stage}:$path"), Repository.READ_ONLY).takeIf { it.ok }?.stdout

/**
 * Makes the working-tree file equal to one side's version. A side that lacks the file deletes it.
 * The file stays unresolved until [markResolved].
 */
suspend fun Repository.takeSide(
    file: ConflictFile,
    side: ConflictSide,
) {
    if (side in file.sides) {
        // checkout-index copies the blob byte for byte, so this is safe for binary files too.
        exec("checkout-index", "--stage=${side.stage}", "--force", Repository.PATH_SEPARATOR, file.path)
    } else {
        root.resolve(file.path).deleteIfExists()
    }
}

/** Writes the resolver's result text to the working-tree file. */
fun Repository.writeResolution(
    path: String,
    text: String,
) {
    Files.writeString(root.resolve(path), text)
}

/** Stages the working-tree file as the resolution; a file that no longer exists is staged as deleted. */
suspend fun Repository.markResolved(path: String) {
    if (root.resolve(path).exists()) {
        exec("add", Repository.PATH_SEPARATOR, Repository.literal(path))
    } else {
        exec(
            "rm",
            "--quiet",
            "--cached",
            "--ignore-unmatch",
            Repository.PATH_SEPARATOR,
            Repository.literal(path),
        )
    }
}

/** Takes a resolution back: the path is unmerged again and the working-tree file is left as it is. */
suspend fun Repository.markUnresolved(path: String) {
    exec("update-index", "--unresolve", Repository.PATH_SEPARATOR, path)
}

/** The name of the merge tool Git is configured to launch, or null when there is none. */
suspend fun Repository.configuredMergeTool(): String? = configValue("merge.tool")?.takeIf { it.isNotBlank() }

/** Opens the user's configured merge tool on [path] and waits until it closes. */
suspend fun Repository.runMergeTool(path: String) {
    exec("mergetool", "--no-prompt", Repository.PATH_SEPARATOR, Repository.literal(path))
}

/** Parser for `ls-files --unmerged -z` records: `<mode> <object> <stage>\t<path>`. */
internal object StageParser {
    fun parse(output: String): Map<String, Set<ConflictSide>> {
        val result = linkedMapOf<String, MutableSet<ConflictSide>>()
        for (record in output.split('\u0000')) {
            val path = record.substringAfter('\t', "")
            val stage = record.substringBefore('\t').substringAfterLast(' ').toIntOrNull()
            val side = ConflictSide.entries.firstOrNull { it.stage == stage }
            if (path.isNotEmpty() && side != null) result.getOrPut(path) { mutableSetOf() } += side
        }
        return result
    }
}

/** A piece of a conflicted file: text both sides agree on, or a region where they differ. */
sealed interface ResultSegment {
    data class Text(
        val lines: List<String>,
    ) : ResultSegment

    data class Conflict(
        val ours: List<String>,
        /** Present only with the `diff3` or `zdiff3` conflict style. */
        val base: List<String>?,
        val theirs: List<String>,
        val oursLabel: String = "",
        val theirsLabel: String = "",
        val baseLabel: String = "",
    ) : ResultSegment {
        fun lines(side: ConflictSide): List<String> =
            when (side) {
                ConflictSide.Ours -> ours
                ConflictSide.Theirs -> theirs
                ConflictSide.Base -> base.orEmpty()
            }
    }
}

/** Reads and writes the conflict markers Git leaves in a file. */
object ConflictText {
    private const val MARKER_LENGTH = 7
    private val OURS_MARKER = "<".repeat(MARKER_LENGTH)
    private val BASE_MARKER = "|".repeat(MARKER_LENGTH)
    private val SEPARATOR = "=".repeat(MARKER_LENGTH)
    private val THEIRS_MARKER = ">".repeat(MARKER_LENGTH)

    private enum class Part { Text, Ours, Base, Theirs }

    fun hasMarkers(text: String): Boolean = parse(text).any { it is ResultSegment.Conflict }

    fun conflictCount(text: String): Int = parse(text).count { it is ResultSegment.Conflict }

    fun parse(text: String): List<ResultSegment> {
        val lines = text.split('\n')
        val reader = SegmentReader()
        lines.forEach(reader::accept)
        // An unterminated marker is not a conflict Git wrote; hand its lines back as ordinary text.
        return reader.finish() ?: listOf(ResultSegment.Text(lines))
    }

    private class SegmentReader {
        private val segments = mutableListOf<ResultSegment>()
        private var plain = mutableListOf<String>()
        private var ours = mutableListOf<String>()
        private var base: MutableList<String>? = null
        private var theirs = mutableListOf<String>()
        private var oursLabel = ""
        private var baseLabel = ""
        private var part = Part.Text

        fun accept(line: String) {
            when (part) {
                Part.Text -> if (isMarker(line, OURS_MARKER)) open(line) else plain += line
                Part.Ours -> acceptOurs(line)
                Part.Base -> if (isSeparator(line)) part = Part.Theirs else base?.add(line)
                Part.Theirs -> if (isMarker(line, THEIRS_MARKER)) close(line) else theirs += line
            }
        }

        private fun acceptOurs(line: String) {
            when {
                isMarker(line, BASE_MARKER) -> {
                    base = mutableListOf()
                    baseLabel = label(line)
                    part = Part.Base
                }

                isSeparator(line) -> {
                    part = Part.Theirs
                }

                else -> {
                    ours += line
                }
            }
        }

        private fun open(marker: String) {
            if (plain.isNotEmpty()) segments += ResultSegment.Text(plain)
            plain = mutableListOf()
            oursLabel = label(marker)
            part = Part.Ours
        }

        private fun close(marker: String) {
            segments += ResultSegment.Conflict(ours, base, theirs, oursLabel, label(marker), baseLabel)
            ours = mutableListOf()
            base = null
            baseLabel = ""
            theirs = mutableListOf()
            part = Part.Text
        }

        /** The segments read so far, or null while a conflict block is still open. */
        fun finish(): List<ResultSegment>? {
            if (part != Part.Text) return null
            if (plain.isNotEmpty()) segments += ResultSegment.Text(plain)
            return segments
        }
    }

    /** The file text for [segments], with markers written back for every conflict still open. */
    fun render(segments: List<ResultSegment>): String =
        segments
            .flatMap { segment ->
                when (segment) {
                    is ResultSegment.Text -> segment.lines
                    is ResultSegment.Conflict -> markers(segment)
                }
            }.joinToString("\n")

    /** Replaces the [index]-th conflict (counting conflicts only) with the lines of the chosen [sides]. */
    fun choose(
        segments: List<ResultSegment>,
        index: Int,
        sides: List<ConflictSide>,
    ): List<ResultSegment> {
        var seen = -1
        return segments.map { segment ->
            if (segment is ResultSegment.Conflict && ++seen == index) {
                ResultSegment.Text(sides.flatMap { segment.lines(it) })
            } else {
                segment
            }
        }
    }

    private fun markers(conflict: ResultSegment.Conflict): List<String> =
        buildList {
            add(withLabel(OURS_MARKER, conflict.oursLabel))
            addAll(conflict.ours)
            conflict.base?.let {
                add(withLabel(BASE_MARKER, conflict.baseLabel))
                addAll(it)
            }
            add(SEPARATOR)
            addAll(conflict.theirs)
            add(withLabel(THEIRS_MARKER, conflict.theirsLabel))
        }

    private fun withLabel(
        marker: String,
        label: String,
    ): String = if (label.isEmpty()) marker else "$marker $label"

    private fun isMarker(
        line: String,
        marker: String,
    ): Boolean =
        line.startsWith(marker) &&
            (line.length == MARKER_LENGTH || line[MARKER_LENGTH] == ' ' || line[MARKER_LENGTH] == '\r')

    private fun isSeparator(line: String): Boolean = line.trimEnd('\r') == SEPARATOR

    private fun label(line: String): String = line.drop(MARKER_LENGTH).trim()
}
