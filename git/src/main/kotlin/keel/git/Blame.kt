package keel.git

import java.time.Instant

data class BlameLine(
    /** 1-based line number in the blamed revision. */
    val number: Int,
    val text: String,
    val hash: String,
    val author: String,
    val authorEmail: String,
    val authorTime: Instant,
    val summary: String,
    /** The commit and path this line's commit changed from; null when the line was born in [hash]. */
    val previousHash: String?,
    val previousPath: String?,
    /** The file's path in [hash], which differs from the blamed path after a rename. */
    val path: String,
) {
    val shortHash: String get() = hash.take(Commit.SHORT_HASH_LENGTH)

    /** Lines of the working tree that are not committed yet carry an all-zero hash. */
    val uncommitted: Boolean get() = hash.all { it == '0' }
}

/** Adjacent lines from one commit, shown with a single gutter label. */
data class BlameGroup(
    val hash: String,
    val lines: List<BlameLine>,
) {
    val first: BlameLine get() = lines.first()
}

data class BlameResult(
    val path: String,
    val revision: String,
    val lines: List<BlameLine>,
) {
    val groups: List<BlameGroup>
        get() {
            val groups = mutableListOf<MutableList<BlameLine>>()
            for (line in lines) {
                val last = groups.lastOrNull()
                if (last != null && last.first().hash == line.hash) last += line else groups += mutableListOf(line)
            }
            return groups.map { BlameGroup(it.first().hash, it) }
        }
}

class BinaryFileException(
    val path: String,
) : Exception("$path is a binary file")

/**
 * Line-by-line authorship of [path] at [revision].
 *
 * Git always follows a whole-file rename. [detectMoves] additionally credits lines moved or copied from
 * other files to the commit that originally wrote them, which is slower.
 */
suspend fun Repository.blame(
    path: String,
    revision: String = HEAD,
    detectMoves: Boolean = false,
): BlameResult {
    val moves = if (detectMoves) listOf("-M", "-C") else emptyList()
    // `git blame` does not honour `--end-of-options`, so the revision is pinned to a hash before it is passed.
    val commit = query("rev-parse", "--verify", Repository.END_OF_OPTIONS, "$revision^{commit}").trim()
    val output = query(listOf("blame", "--porcelain") + moves + listOf(commit, Repository.PATH_SEPARATOR, path))
    if (output.contains('\u0000')) throw BinaryFileException(path)
    return BlameResult(path, revision, BlameParser.parse(output, path))
}

/** The file's text at [revision], for showing a file whose blame failed. */
suspend fun Repository.fileAt(
    revision: String,
    path: String,
): String {
    val text = query("show", Repository.END_OF_OPTIONS, "$revision:$path")
    if (text.contains('\u0000')) throw BinaryFileException(path)
    return text
}

/** Parser for `git blame --porcelain`: a header per line, commit details only the first time it appears. */
internal object BlameParser {
    private val header = Regex("""^([0-9a-f]{40,64}) (\d+) (\d+)(?: (\d+))?$""")

    private class CommitInfo {
        var author = ""
        var mail = ""
        var time = 0L
        var summary = ""
        var previousHash: String? = null
        var previousPath: String? = null
        var filename: String? = null
    }

    fun parse(
        output: String,
        path: String,
    ): List<BlameLine> {
        val commits = mutableMapOf<String, CommitInfo>()
        val lines = mutableListOf<BlameLine>()
        var hash = ""
        var number = 0
        // Only a line feed ends a record: a carriage return belongs to the blamed line's own text.
        for (line in output.split('\n')) {
            val match = header.find(line)
            when {
                line.startsWith('\t') -> {
                    val info = commits.getValue(hash)
                    lines +=
                        BlameLine(
                            number = number,
                            text = line.substring(1),
                            hash = hash,
                            author = info.author,
                            authorEmail = info.mail,
                            authorTime = Instant.ofEpochSecond(info.time),
                            summary = info.summary,
                            previousHash = info.previousHash,
                            previousPath = info.previousPath,
                            path = info.filename ?: path,
                        )
                }

                match != null -> {
                    val (commit, _, finalLine) = match.destructured
                    hash = commit
                    number = finalLine.toInt()
                    commits.getOrPut(hash) { CommitInfo() }
                }

                else -> {
                    commits[hash]?.let { field(it, line) }
                }
            }
        }
        return lines
    }

    private fun field(
        info: CommitInfo,
        line: String,
    ) {
        val value = line.substringAfter(' ', "")
        when (line.substringBefore(' ')) {
            "author" -> {
                info.author = value
            }

            "author-mail" -> {
                info.mail = value.removeSurrounding("<", ">")
            }

            "author-time" -> {
                info.time = value.toLongOrNull() ?: 0L
            }

            "summary" -> {
                info.summary = value
            }

            "previous" -> {
                info.previousHash = value.substringBefore(' ')
                info.previousPath = value.substringAfter(' ', "").ifEmpty { null }
            }

            "filename" -> {
                info.filename = value
            }
        }
    }
}
