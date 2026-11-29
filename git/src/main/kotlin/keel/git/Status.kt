package keel.git

/** What changed about a path, in words the UI can show as text (never colour alone). */
enum class ChangeKind(
    val label: String,
) {
    Added("Added"),
    Modified("Modified"),
    Deleted("Deleted"),
    Renamed("Renamed"),
    Copied("Copied"),
    TypeChanged("Type changed"),
    Untracked("Untracked"),
    Conflicted("Conflicted"),
    ;

    companion object {
        internal fun of(code: Char): ChangeKind? =
            when (code) {
                'A' -> Added
                'M' -> Modified
                'D' -> Deleted
                'R' -> Renamed
                'C' -> Copied
                'T' -> TypeChanged
                else -> null
            }
    }
}

/** Where a change sits: in the index, in the working tree, not yet tracked, or stuck in a conflict. */
enum class ChangeArea(
    val label: String,
) {
    Conflicted("Conflicted"),
    Staged("Staged"),
    Unstaged("Unstaged"),
    Untracked("Untracked"),
}

/** One row of the Changes list. A path changed in both the index and the tree yields two of these. */
data class FileChange(
    val path: String,
    val area: ChangeArea,
    val kind: ChangeKind,
    val originalPath: String? = null,
    val submodule: Boolean = false,
)

data class BranchState(
    /** Null in a repository with no commits yet. */
    val commit: String?,
    /** Null when HEAD is detached. */
    val name: String?,
    val upstream: String?,
    /** Null when there is no upstream or it is gone. */
    val ahead: Int?,
    val behind: Int?,
) {
    val detached: Boolean get() = name == null
    val unborn: Boolean get() = commit == null
}

data class RepoStatus(
    val branch: BranchState,
    val changes: List<FileChange>,
) {
    val clean: Boolean get() = changes.isEmpty()

    fun inArea(area: ChangeArea): List<FileChange> = changes.filter { it.area == area }

    val hasStaged: Boolean get() = changes.any { it.area == ChangeArea.Staged }
    val hasConflicts: Boolean get() = changes.any { it.area == ChangeArea.Conflicted }
}

/** Reads the working tree and index state. Untracked files are listed one by one, not per directory. */
suspend fun Repository.status(): RepoStatus =
    StatusParser.parse(query("status", "--porcelain=v2", "-z", "--branch", "--untracked-files=all"))

/**
 * Parser for `git status --porcelain=v2 -z`, the format Git promises to keep stable for scripts.
 *
 * With `-z` every record ends in NUL, and a rename record is followed by a second NUL-terminated
 * field holding the original path.
 */
internal object StatusParser {
    private const val ORDINARY_FIELDS = 9
    private const val RENAME_FIELDS = 10
    private const val UNMERGED_FIELDS = 11
    private const val XY_FIELD = 1
    private const val SUBMODULE_FIELD = 2
    private const val SUBMODULE_MARK = 'S'
    private const val UNCHANGED = '.'
    private const val HEADER_OID = "# branch.oid "
    private const val HEADER_HEAD = "# branch.head "
    private const val HEADER_UPSTREAM = "# branch.upstream "
    private const val HEADER_AB = "# branch.ab "
    private const val INITIAL = "(initial)"
    private const val DETACHED = "(detached)"

    fun parse(output: String): RepoStatus {
        val records = output.split('\u0000')
        var commit: String? = null
        var head: String? = null
        var upstream: String? = null
        var ahead: Int? = null
        var behind: Int? = null
        val changes = mutableListOf<FileChange>()
        var index = 0
        while (index < records.size) {
            val record = records[index++]
            when {
                record.startsWith(HEADER_OID) -> {
                    commit = record.removePrefix(HEADER_OID).takeIf { it != INITIAL }
                }

                record.startsWith(HEADER_HEAD) -> {
                    head = record.removePrefix(HEADER_HEAD).takeIf { it != DETACHED }
                }

                record.startsWith(HEADER_UPSTREAM) -> {
                    upstream = record.removePrefix(HEADER_UPSTREAM)
                }

                record.startsWith(HEADER_AB) -> {
                    val parts = record.removePrefix(HEADER_AB).split(' ')
                    ahead = parts.getOrNull(0)?.removePrefix("+")?.toIntOrNull()
                    behind = parts.getOrNull(1)?.removePrefix("-")?.toIntOrNull()
                }

                record.startsWith("1 ") -> {
                    changes += ordinary(record)
                }

                record.startsWith("2 ") -> {
                    changes += renamed(record, records.getOrNull(index++))
                }

                record.startsWith("u ") -> {
                    changes += unmerged(record)
                }

                record.startsWith("? ") -> {
                    changes +=
                        FileChange(record.substring(2), ChangeArea.Untracked, ChangeKind.Untracked)
                }
            }
        }
        return RepoStatus(BranchState(commit, head, upstream, ahead, behind), changes.sortedWith(ORDER))
    }

    private val ORDER = compareBy<FileChange>({ it.area.ordinal }, { it.path })

    private fun ordinary(record: String): List<FileChange> {
        val fields = record.split(' ', limit = ORDINARY_FIELDS)
        return entries(fields, path = fields.last(), originalPath = null)
    }

    private fun renamed(
        record: String,
        originalPath: String?,
    ): List<FileChange> {
        val fields = record.split(' ', limit = RENAME_FIELDS)
        return entries(fields, path = fields.last(), originalPath = originalPath)
    }

    private fun unmerged(record: String): FileChange {
        val fields = record.split(' ', limit = UNMERGED_FIELDS)
        return FileChange(
            path = fields.last(),
            area = ChangeArea.Conflicted,
            kind = ChangeKind.Conflicted,
            submodule = isSubmodule(fields),
        )
    }

    private fun entries(
        fields: List<String>,
        path: String,
        originalPath: String?,
    ): List<FileChange> {
        val xy = fields[XY_FIELD]
        val submodule = isSubmodule(fields)
        val staged =
            ChangeKind.of(xy[0])?.let { kind ->
                FileChange(path, ChangeArea.Staged, kind, originalPath.takeIf { xy[0] != UNCHANGED }, submodule)
            }
        val unstaged =
            ChangeKind.of(xy[1])?.let { kind ->
                FileChange(path, ChangeArea.Unstaged, kind, originalPath.takeIf { xy[0] == UNCHANGED }, submodule)
            }
        return listOfNotNull(staged, unstaged)
    }

    private fun isSubmodule(fields: List<String>): Boolean = fields[SUBMODULE_FIELD].firstOrNull() == SUBMODULE_MARK
}
