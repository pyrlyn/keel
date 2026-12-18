package keel.git

import java.time.OffsetDateTime

enum class RefKind { Head, LocalBranch, RemoteBranch, Tag }

/** A ref label shown on a commit row. */
data class RefLabel(
    val name: String,
    val kind: RefKind,
)

data class Commit(
    val hash: String,
    val parents: List<String>,
    val authorName: String,
    val authorEmail: String,
    val authorDate: OffsetDateTime,
    val committerName: String,
    val committerEmail: String,
    val commitDate: OffsetDateTime,
    val subject: String,
    val refs: List<RefLabel> = emptyList(),
) {
    val shortHash: String get() = hash.take(SHORT_HASH_LENGTH)
    val isMerge: Boolean get() = parents.size > 1

    companion object {
        const val SHORT_HASH_LENGTH = 8
    }
}

/** Filters of the History toolbar. All of them combine. */
data class LogQuery(
    /** A branch, tag or commit to start from; null walks every ref. */
    val ref: String? = null,
    /** Matched against the message, the author and, when it looks like one, a commit hash. */
    val search: String = "",
    val path: String = "",
    /** Dates in any format `git log --since` accepts, usually `YYYY-MM-DD`. */
    val since: String = "",
    val until: String = "",
) {
    /** A search hides commits between the matches, so parent links can no longer be drawn. */
    val keepsGraph: Boolean get() = search.isBlank() && path.isBlank()
}

data class ChangedFile(
    val path: String,
    val status: DiffStatus,
    val originalPath: String? = null,
)

data class CommitDetail(
    val commit: Commit,
    val body: String,
    val files: List<ChangedFile>,
)

/**
 * One page of history, newest first.
 *
 * A text search runs once against messages and once against authors, because `git log` can only
 * require both, and the two result sets are merged by commit date.
 */
suspend fun Repository.log(
    query: LogQuery = LogQuery(),
    skip: Int = 0,
    limit: Int = LOG_PAGE_SIZE,
): List<Commit> {
    if (resolve(HEAD) == null) return emptyList()
    val search = query.search.trim()
    if (search.isEmpty()) return logPage(query, emptyList(), skip, limit)
    val byHash = if (LogParser.looksLikeHash(search)) resolve(search) else null
    val exact = byHash?.let { logPage(LogQuery(ref = it), listOf("--max-count=1"), 0, 1) }.orEmpty()
    val insensitive = "--regexp-ignore-case"
    val fixed = "--fixed-strings"
    val byMessage = logPage(query, listOf("--grep=$search", insensitive, fixed), 0, skip + limit)
    val byAuthor = logPage(query, listOf("--author=$search", insensitive, fixed), 0, skip + limit)
    return (exact + (byMessage + byAuthor).sortedByDescending { it.commitDate })
        .distinctBy { it.hash }
        .drop(skip)
        .take(limit)
}

private suspend fun Repository.logPage(
    query: LogQuery,
    filters: List<String>,
    skip: Int,
    limit: Int,
): List<Commit> {
    val args =
        buildList {
            add("log")
            add("--topo-order")
            addAll(LogParser.OUTPUT)
            add("--skip=$skip")
            add("--max-count=$limit")
            addAll(filters)
            if (query.since.isNotBlank()) add("--since=${query.since}")
            if (query.until.isNotBlank()) add("--until=${query.until}")
            if (query.ref == null) addAll(EVERY_REF) else addAll(listOf(Repository.END_OF_OPTIONS, query.ref))
            if (query.path.isNotBlank()) {
                addAll(listOf(Repository.PATH_SEPARATOR, Repository.literal(query.path)))
            }
        }
    return LogParser.parse(query(args))
}

/** The commits reachable from [to] and not from [from], newest first: what a merge or pull would bring in. */
suspend fun Repository.commitsBetween(
    from: String,
    to: String,
    limit: Int = LOG_PAGE_SIZE,
): List<Commit> =
    LogParser.parse(
        query(listOf("log", "--topo-order") + LogParser.OUTPUT + listOf("--max-count=$limit", "$from..$to")),
    )

/** Full message and changed files of one commit. A merge is compared with its first parent. */
suspend fun Repository.commitDetail(hash: String): CommitDetail {
    val commit =
        LogParser.parse(query(listOf("log", "-1") + LogParser.OUTPUT + listOf(Repository.END_OF_OPTIONS, hash))).first()
    val body = query("log", "-1", "--format=%b", Repository.END_OF_OPTIONS, hash).trim()
    val names =
        query(
            "show",
            "--format=",
            "--name-status",
            "-z",
            "--find-renames",
            "--diff-merges=first-parent",
            Repository.END_OF_OPTIONS,
            hash,
        )
    return CommitDetail(commit, body, NameStatusParser.parse(names))
}

/** The files that differ between two commits, for compare mode. */
suspend fun Repository.changedFiles(
    from: String,
    to: String,
): List<ChangedFile> =
    NameStatusParser.parse(
        query("diff", "--name-status", "-z", "--find-renames", Repository.END_OF_OPTIONS, from, to),
    )

const val LOG_PAGE_SIZE = 200

/** `--all` would also walk `refs/stash`, whose bookkeeping commits ("index on ...") are not history. */
private val EVERY_REF = listOf(HEAD, "--branches", "--tags", "--remotes")

internal object LogParser {
    private const val FIELD = '\u0000'
    private const val RECORD = '\u001e'
    private const val FIELD_COUNT = 10
    private const val MIN_HASH_QUERY = 4
    private const val MAX_HASH_LENGTH = 64
    private val hex = Regex("^[0-9a-fA-F]+$")

    /** Hash, parents, author name/email/date, committer name/email/date, decorations, subject. */
    const val FORMAT = "%H%x00%P%x00%an%x00%ae%x00%aI%x00%cn%x00%ce%x00%cI%x00%D%x00%s%x1e"

    /** Full ref names tell a local `feature/login` from a remote-tracking `origin/login`. */
    val OUTPUT = listOf("--decorate=full", "--format=$FORMAT")

    fun looksLikeHash(text: String): Boolean = text.length in MIN_HASH_QUERY..MAX_HASH_LENGTH && hex.matches(text)

    fun parse(output: String): List<Commit> =
        output.split(RECORD).mapNotNull { record ->
            val fields = record.trimStart('\n').split(FIELD)
            if (fields.size < FIELD_COUNT) return@mapNotNull null
            // Read in the order FORMAT prints them.
            val field = fields.iterator()
            Commit(
                hash = field.next(),
                parents = field.next().split(' ').filter { it.isNotEmpty() },
                authorName = field.next(),
                authorEmail = field.next(),
                authorDate = OffsetDateTime.parse(field.next()),
                committerName = field.next(),
                committerEmail = field.next(),
                commitDate = OffsetDateTime.parse(field.next()),
                refs = decorations(field.next()),
                subject = field.next(),
            )
        }

    private const val HEAD_ARROW = "HEAD -> "
    private const val TAG_PREFIX = "tag: "
    private val NAMESPACES =
        listOf(
            "refs/heads/" to RefKind.LocalBranch,
            "refs/remotes/" to RefKind.RemoteBranch,
            "refs/tags/" to RefKind.Tag,
        )

    /** `%D` prints e.g. `HEAD -> refs/heads/main, tag: refs/tags/v1, refs/remotes/origin/main`. */
    private fun decorations(text: String): List<RefLabel> =
        text.split(", ").filter { it.isNotBlank() }.flatMap { item ->
            when {
                item.startsWith(HEAD_ARROW) -> {
                    listOf(RefLabel(HEAD, RefKind.Head)) + listOfNotNull(label(item.removePrefix(HEAD_ARROW)))
                }

                item == HEAD -> {
                    listOf(RefLabel(HEAD, RefKind.Head))
                }

                else -> {
                    listOfNotNull(label(item.removePrefix(TAG_PREFIX)))
                }
            }
        }

    /** Refs outside branches and tags (the stash, notes, bisect marks) get no label. */
    private fun label(ref: String): RefLabel? =
        NAMESPACES.firstNotNullOfOrNull { (prefix, kind) ->
            if (ref.startsWith(prefix)) RefLabel(ref.removePrefix(prefix), kind) else null
        }
}

/** Parser for `--name-status -z`: status, NUL, path, NUL, and a second path after a rename or copy. */
internal object NameStatusParser {
    fun parse(output: String): List<ChangedFile> {
        val fields = output.split('\u0000').filter { it.isNotEmpty() }
        val files = mutableListOf<ChangedFile>()
        var index = 0
        while (index < fields.size) {
            val code = fields[index++].trimStart('\n')
            val first = fields.getOrNull(index++) ?: break
            files +=
                when (code.firstOrNull()) {
                    'R' -> ChangedFile(fields.getOrNull(index++) ?: first, DiffStatus.Renamed, first)
                    'C' -> ChangedFile(fields.getOrNull(index++) ?: first, DiffStatus.Copied, first)
                    'A' -> ChangedFile(first, DiffStatus.Added)
                    'D' -> ChangedFile(first, DiffStatus.Deleted)
                    else -> ChangedFile(first, DiffStatus.Modified)
                }
        }
        return files
    }
}
