package keel.git

import java.time.OffsetDateTime

data class Tag(
    val name: String,
    /** True for a tag object with its own message and tagger; false for a plain pointer to a commit. */
    val annotated: Boolean,
    val signed: Boolean,
    /** The commit the tag points at, through the tag object when there is one. */
    val target: String,
    val targetSubject: String,
    val taggerName: String?,
    val taggerEmail: String?,
    /** The tagger date for an annotated tag, the commit date for a lightweight one. */
    val date: OffsetDateTime?,
    val message: String,
) {
    val typeLabel: String get() = if (annotated) "Annotated" else "Lightweight"
    val dateLabel: String get() = if (annotated) "Tag date" else "Commit date"
}

data class TagRequest(
    val name: String,
    /** A commit, branch or tag to point at; null means HEAD. */
    val target: String? = null,
    val annotated: Boolean = true,
    val message: String = "",
    val sign: Boolean = false,
)

suspend fun Repository.tags(): List<Tag> =
    TagParser.parse(query("for-each-ref", "--sort=-creatordate", "--format=${TagParser.FORMAT}", "refs/tags"))

/** Git's own verdict on a tag name, or null when it is legal. */
suspend fun Repository.tagNameError(name: String): String? {
    if (name.isBlank()) return "Enter a tag name."
    val result = run(listOf("check-ref-format", "refs/tags/$name"), Repository.READ_ONLY)
    return if (result.ok && !name.startsWith('-')) null else "\"$name\" is not a valid tag name."
}

suspend fun Repository.createTag(request: TagRequest) {
    val args =
        buildList {
            add("tag")
            if (request.sign) {
                add("--sign")
            } else if (request.annotated) {
                add("--annotate")
            }
            if (request.annotated || request.sign) add("--file=-")
            add(Repository.END_OF_OPTIONS)
            add(request.name)
            request.target?.takeIf { it.isNotBlank() }?.let { add(it) }
        }
    val message = request.message.takeIf { request.annotated || request.sign }
    try {
        exec(args, RunOptions(stdin = message))
    } catch (e: GitException) {
        // Tag signing fails with gpg's own wording, which the generic classifier may not know.
        throw if (request.sign && e.kind == GitErrorKind.Unknown) {
            GitException(e.failure.copy(kind = GitErrorKind.SigningFailed), e)
        } else {
            e
        }
    }
}

suspend fun Repository.deleteTag(name: String) {
    exec("tag", "--delete", Repository.END_OF_OPTIONS, name)
}

/** True when [remote] has a tag called [name]; asks the remote, so it needs the network. */
suspend fun Repository.remoteHasTag(
    remote: String,
    name: String,
): Boolean = exec("ls-remote", "--tags", remote, "refs/tags/$name").isNotBlank()

suspend fun Repository.deleteRemoteTag(
    remote: String,
    name: String,
) {
    exec("push", remote, "--delete", Repository.END_OF_OPTIONS, "refs/tags/$name")
}

suspend fun Repository.pushTag(
    remote: String,
    name: String,
) {
    exec("push", remote, Repository.END_OF_OPTIONS, "refs/tags/$name")
}

suspend fun Repository.pushAllTags(remote: String) {
    exec("push", remote, "--tags")
}

internal object TagParser {
    private const val FIELD = "%00"
    private const val RECORD = '\u001e'
    private const val FIELD_COUNT = 11
    private const val TAG_OBJECT = "tag"

    val FORMAT =
        listOf(
            "%(refname:short)",
            "%(objecttype)",
            "%(objectname)",
            "%(*objectname)",
            "%(taggername)",
            "%(taggeremail:trim)",
            "%(creatordate:iso-strict)",
            "%(contents:signature)",
            "%(subject)",
            "%(*subject)",
            "%(contents)",
        ).joinToString(FIELD) + "%1e"

    fun parse(output: String): List<Tag> =
        output.split(RECORD).mapNotNull { record ->
            val fields = record.trimStart('\n').split('\u0000', limit = FIELD_COUNT)
            if (fields.size < FIELD_COUNT) return@mapNotNull null
            val annotated = fields[1] == TAG_OBJECT
            val signature = fields[7]
            Tag(
                name = fields[0],
                annotated = annotated,
                signed = signature.isNotBlank(),
                target = if (annotated) fields[3] else fields[2],
                targetSubject = if (annotated) fields[9] else fields[8],
                taggerName = fields[4].takeIf { annotated && it.isNotEmpty() },
                taggerEmail = fields[5].takeIf { annotated && it.isNotEmpty() },
                date = fields[6].takeIf { it.isNotEmpty() }?.let(OffsetDateTime::parse),
                message = if (annotated) fields[10].removeSuffix(signature).trim() else "",
            )
        }
}
