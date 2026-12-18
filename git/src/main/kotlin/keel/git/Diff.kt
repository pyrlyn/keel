package keel.git

enum class LineKind(
    /** The patch prefix, which doubles as the typographic marker next to colour. */
    val prefix: Char,
    val label: String,
) {
    Context(' ', "unchanged"),
    Added('+', "added"),
    Removed('-', "removed"),
}

data class DiffLine(
    val kind: LineKind,
    val text: String,
    val oldNumber: Int?,
    val newNumber: Int?,
    /** True when Git printed "\ No newline at end of file" after this line. */
    val noNewline: Boolean = false,
)

data class Hunk(
    val oldStart: Int,
    val oldCount: Int,
    val newStart: Int,
    val newCount: Int,
    /** The function or section text Git prints after the second `@@`. */
    val section: String,
    val lines: List<DiffLine>,
) {
    val header: String
        get() = "@@ -$oldStart,$oldCount +$newStart,$newCount @@" + if (section.isEmpty()) "" else " $section"

    /** Indexes into [lines] of every added or removed line. */
    val changedIndexes: Set<Int>
        get() = lines.indices.filterTo(mutableSetOf()) { lines[it].kind != LineKind.Context }
}

enum class DiffStatus(
    val label: String,
) {
    Added("Added"),
    Deleted("Deleted"),
    Modified("Modified"),
    Renamed("Renamed"),
    Copied("Copied"),
}

data class FileDiff(
    val oldPath: String?,
    val newPath: String?,
    val status: DiffStatus,
    val oldMode: String? = null,
    val newMode: String? = null,
    val binary: Boolean = false,
    /** A combined diff (`diff --cc`) of a conflicted file: shown as a pointer to the resolver, not as hunks. */
    val combined: Boolean = false,
    val hunks: List<Hunk> = emptyList(),
) {
    val path: String get() = newPath ?: oldPath.orEmpty()
    val changedLineCount: Int get() = hunks.sumOf { it.changedIndexes.size }
}

/** What to compare. Each target maps to one Git command in [Repository.diff]. */
sealed interface DiffTarget {
    /** Working tree against the index: what is not staged yet. */
    data class Worktree(
        val path: String,
    ) : DiffTarget

    /** Index against HEAD: what the next commit will record. */
    data class Index(
        val path: String,
    ) : DiffTarget

    /** A file Git does not track, shown as all-added. */
    data class Untracked(
        val path: String,
    ) : DiffTarget

    /** One commit against its first parent, for the whole commit or a single path. */
    data class Commit(
        val hash: String,
        val path: String? = null,
    ) : DiffTarget

    data class Range(
        val from: String,
        val to: String,
        val path: String? = null,
    ) : DiffTarget

    data class Stash(
        val ref: String,
    ) : DiffTarget
}

data class DiffOptions(
    val ignoreWhitespace: Boolean = false,
    val contextLines: Int = DEFAULT_CONTEXT_LINES,
    /** Skips the size check after the user chose to open a very large diff anyway. */
    val allowLarge: Boolean = false,
) {
    companion object {
        const val DEFAULT_CONTEXT_LINES = 3

        /** Above this many changed lines the viewer warns before rendering. */
        const val LARGE_DIFF_LINES = 5_000
    }
}

sealed interface DiffResult {
    data class Loaded(
        val files: List<FileDiff>,
    ) : DiffResult

    /** The diff has [changedLines] changed lines; the viewer asks before loading it. */
    data class TooLarge(
        val changedLines: Int,
    ) : DiffResult
}

/** Computes the diff for [target]. A very large diff comes back as [DiffResult.TooLarge] unless allowed. */
suspend fun Repository.diff(
    target: DiffTarget,
    options: DiffOptions = DiffOptions(),
): DiffResult {
    if (!options.allowLarge) {
        val changed = NumstatParser.changedLines(runDiff(target, options, listOf("--numstat")))
        if (changed > DiffOptions.LARGE_DIFF_LINES) return DiffResult.TooLarge(changed)
    }
    return DiffResult.Loaded(PatchParser.parse(runDiff(target, options, listOf("--patch"))))
}

private suspend fun Repository.runDiff(
    target: DiffTarget,
    options: DiffOptions,
    output: List<String>,
): String {
    val common =
        buildList {
            addAll(output)
            add("--no-ext-diff")
            add("--find-renames")
            add("--unified=${options.contextLines}")
            if (options.ignoreWhitespace) add("--ignore-all-space")
        }
    val pathArgs = { path: String? ->
        path?.let { listOf(Repository.PATH_SEPARATOR, Repository.literal(it)) }.orEmpty()
    }
    val args =
        when (target) {
            is DiffTarget.Worktree -> {
                listOf("diff") + common + pathArgs(target.path)
            }

            is DiffTarget.Index -> {
                listOf("diff", "--cached") + common + pathArgs(target.path)
            }

            is DiffTarget.Untracked -> {
                // --no-index takes file names, not pathspecs, so the path is already literal.
                listOf("diff", "--no-index") + common +
                    listOf(Repository.PATH_SEPARATOR, NULL_DEVICE, target.path)
            }

            is DiffTarget.Commit -> {
                listOf("show", "--format=", "--diff-merges=first-parent") + common +
                    listOf(Repository.END_OF_OPTIONS, target.hash) + pathArgs(target.path)
            }

            is DiffTarget.Range -> {
                listOf("diff") + common + listOf(Repository.END_OF_OPTIONS, target.from, target.to) +
                    pathArgs(target.path)
            }

            is DiffTarget.Stash -> {
                listOf("stash", "show", "--include-untracked") + common + listOf(target.ref)
            }
        }
    // `--no-index` exits 1 when the files differ, which is the only case it is used for.
    return exec(args, RunOptions(readOnly = true, okExitCodes = setOf(Git.EXIT_OK, Git.EXIT_DIFFERENCES)))
}

internal const val NULL_DEVICE = "/dev/null"

internal object NumstatParser {
    /** Sums added and removed counts; binary files print `-` and count as zero. */
    fun changedLines(numstat: String): Int =
        numstat.lineSequence().sumOf { line ->
            val fields = line.split('\t')
            (fields.getOrNull(0)?.toIntOrNull() ?: 0) + (fields.getOrNull(1)?.toIntOrNull() ?: 0)
        }
}

/** Parser for the patch text `git diff` and `git show` print. */
object PatchParser {
    private const val FILE_HEADER = "diff --git "
    private const val COMBINED_HEADER_CC = "diff --cc "
    private const val COMBINED_HEADER = "diff --combined "
    private const val NO_NEWLINE = "\\ No newline at end of file"
    private val hunkHeader = Regex("""^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@ ?(.*)$""")

    fun parse(patch: String): List<FileDiff> {
        val files = mutableListOf<FileDiff>()
        var current: FileBuilder? = null
        // Only a line feed ends a patch line: a carriage return belongs to the file's own content.
        for (line in patch.removeSuffix("\n").split('\n')) {
            val startsFile =
                line.startsWith(FILE_HEADER) || line.startsWith(COMBINED_HEADER_CC) || line.startsWith(COMBINED_HEADER)
            if (startsFile) {
                current?.let { files += it.build() }
                current = FileBuilder(line)
            } else {
                current?.accept(line)
            }
        }
        current?.let { files += it.build() }
        return files
    }

    private class FileBuilder(
        header: String,
    ) {
        private val combined = !header.startsWith(FILE_HEADER)
        private var oldPath: String? = null
        private var newPath: String? = null
        private var status = DiffStatus.Modified
        private var oldMode: String? = null
        private var newMode: String? = null
        private var binary = false
        private val hunks = mutableListOf<Hunk>()
        private var hunk: HunkBuilder? = null

        init {
            if (combined) {
                newPath = header.substringAfter(' ').substringAfter(' ')
                oldPath = newPath
            } else {
                headerPaths(header.removePrefix(FILE_HEADER))?.let { (old, new) ->
                    oldPath = old
                    newPath = new
                }
            }
        }

        fun accept(line: String) {
            val open = hunk
            when {
                combined -> Unit
                open != null && !open.complete -> open.accept(line)
                line == NO_NEWLINE -> open?.markNoNewline()
                line.startsWith("@@ ") -> startHunk(line)
                else -> acceptHeader(line)
            }
        }

        private fun startHunk(line: String) {
            closeHunk()
            val match = hunkHeader.find(line) ?: return
            val (oldStart, oldCount, newStart) = match.destructured
            val newCount = match.groupValues[4]
            val section = match.groupValues[5]
            hunk =
                HunkBuilder(
                    oldStart = oldStart.toInt(),
                    oldCount = oldCount.toIntOrNull() ?: 1,
                    newStart = newStart.toInt(),
                    newCount = newCount.toIntOrNull() ?: 1,
                    section = section,
                )
        }

        private fun acceptHeader(line: String) {
            when {
                line.startsWith("new file mode ") -> {
                    status = DiffStatus.Added
                    newMode = line.removePrefix("new file mode ")
                }

                line.startsWith("deleted file mode ") -> {
                    status = DiffStatus.Deleted
                    oldMode = line.removePrefix("deleted file mode ")
                }

                line.startsWith("old mode ") -> {
                    oldMode = line.removePrefix("old mode ")
                }

                line.startsWith("new mode ") -> {
                    newMode = line.removePrefix("new mode ")
                }

                line.startsWith("Binary files ") || line == "GIT binary patch" -> {
                    binary = true
                }

                line.startsWith("--- ") -> {
                    sidePath(line.removePrefix("--- "))?.let { oldPath = it }
                }

                line.startsWith("+++ ") -> {
                    sidePath(line.removePrefix("+++ "))?.let { newPath = it }
                }

                else -> {
                    acceptMove(line)
                }
            }
        }

        /** The `rename` and `copy` lines carry both paths of a file that changed its name. */
        private fun acceptMove(line: String) {
            when {
                line.startsWith("rename from ") -> {
                    status = DiffStatus.Renamed
                    oldPath = unquote(line.removePrefix("rename from "))
                }

                line.startsWith("rename to ") -> {
                    newPath = unquote(line.removePrefix("rename to "))
                }

                line.startsWith("copy from ") -> {
                    status = DiffStatus.Copied
                    oldPath = unquote(line.removePrefix("copy from "))
                }

                line.startsWith("copy to ") -> {
                    newPath = unquote(line.removePrefix("copy to "))
                }
            }
        }

        private fun closeHunk() {
            hunk?.let { hunks += it.build() }
            hunk = null
        }

        fun build(): FileDiff {
            closeHunk()
            return FileDiff(
                oldPath = oldPath.takeIf { status != DiffStatus.Added },
                newPath = newPath.takeIf { status != DiffStatus.Deleted },
                status = status,
                oldMode = oldMode,
                newMode = newMode,
                binary = binary,
                combined = combined,
                hunks = hunks,
            )
        }
    }

    private class HunkBuilder(
        private val oldStart: Int,
        private val oldCount: Int,
        private val newStart: Int,
        private val newCount: Int,
        private val section: String,
    ) {
        private val lines = mutableListOf<DiffLine>()
        private var oldSeen = 0
        private var newSeen = 0

        /** Line counts in the header say where the hunk ends; a following line may start with any character. */
        val complete: Boolean get() = oldSeen >= oldCount && newSeen >= newCount

        fun accept(line: String) {
            if (line == NO_NEWLINE) {
                markNoNewline()
                return
            }
            val text = line.drop(1)
            when (line.firstOrNull()) {
                '+' -> lines += DiffLine(LineKind.Added, text, null, newStart + newSeen++)

                '-' -> lines += DiffLine(LineKind.Removed, text, oldStart + oldSeen++, null)

                // An empty line is a context line whose single space was stripped by a mail-style tool.
                else -> lines += DiffLine(LineKind.Context, text, oldStart + oldSeen++, newStart + newSeen++)
            }
        }

        fun markNoNewline() {
            lines.lastOrNull()?.let { lines[lines.lastIndex] = it.copy(noNewline = true) }
        }

        fun build() = Hunk(oldStart, oldCount, newStart, newCount, section, lines.toList())
    }

    /** `a/x b/x` from a `diff --git` line. Only used for diffs with no `---`/`+++` or rename lines. */
    private fun headerPaths(rest: String): Pair<String, String>? {
        if (rest.startsWith('"')) return null
        // Both sides name the same path here, so the line splits exactly in the middle.
        val middle = rest.length / 2
        if (rest.getOrNull(middle) != ' ') return null
        val old = rest.substring(0, middle).substringAfter('/')
        val new = rest.substring(middle + 1).substringAfter('/')
        return (old to new).takeIf { old == new }
    }

    private fun sidePath(raw: String): String? {
        val value = unquote(raw.substringBefore('\t'))
        return if (value == NULL_DEVICE) null else value.substringAfter('/')
    }

    /**
     * [prefix] + [path] as Git writes it in a patch header: C-quoted when it holds a quote, a
     * backslash or a control character such as a tab or newline, which would break the header.
     */
    internal fun quotePath(
        prefix: String,
        path: String,
    ): String {
        val value = prefix + path
        val special = value.any { it == '"' || it == '\\' || it.code < SPACE || it.code == DELETE }
        if (!special) return value
        val quoted = StringBuilder("\"")
        for (char in value) {
            val escape = QUOTED[char]
            when {
                escape != null -> quoted.append('\\').append(escape)
                char.code < SPACE || char.code == DELETE -> quoted.append(octal(char.code))
                else -> quoted.append(char)
            }
        }
        return quoted.append('"').toString()
    }

    private fun octal(code: Int): String {
        val digits = code.toString(OCTAL_RADIX).padStart(OCTAL_ESCAPE_LENGTH, '0')
        return "\\" + digits
    }

    private val QUOTED = mapOf('"' to '"', '\\' to '\\', '\t' to 't', '\n' to 'n', '\r' to 'r')
    private const val SPACE = 0x20
    private const val DELETE = 0x7f

    private const val OCTAL_RADIX = 8
    private const val OCTAL_ESCAPE_LENGTH = 3

    /** Undoes Git's C-style quoting of paths that hold quotes, backslashes or control characters. */
    internal fun unquote(value: String): String {
        if (value.length < 2 || !value.startsWith('"') || !value.endsWith('"')) return value
        val bytes = java.io.ByteArrayOutputStream()
        val body = value.substring(1, value.length - 1)
        var index = 0
        while (index < body.length) {
            val char = body[index]
            if (char != '\\' || index == body.lastIndex) {
                bytes.write(char.toString().toByteArray())
                index++
                continue
            }
            val next = body[index + 1]
            if (next.isDigit() && index + OCTAL_ESCAPE_LENGTH < body.length) {
                bytes.write(body.substring(index + 1, index + 1 + OCTAL_ESCAPE_LENGTH).toInt(OCTAL_RADIX))
                index += 1 + OCTAL_ESCAPE_LENGTH
            } else {
                bytes.write(ESCAPES[next]?.code ?: next.code)
                index += 2
            }
        }
        return bytes.toString(Charsets.UTF_8)
    }

    private val ESCAPES = mapOf('n' to '\n', 't' to '\t', 'r' to '\r', '"' to '"', '\\' to '\\')
}
