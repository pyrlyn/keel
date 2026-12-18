package keel.git

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

/** One working tree on disk. Feature areas add their commands as extension functions in their own files. */
class Repository(
    val root: Path,
    val git: Git = Git(),
) {
    val name: String get() = root.fileName?.toString() ?: root.toString()

    internal suspend fun exec(
        vararg args: String,
        options: RunOptions = RunOptions(),
    ): String = git.exec(root, args.toList(), options)

    internal suspend fun exec(
        args: List<String>,
        options: RunOptions = RunOptions(),
    ): String = git.exec(root, args, options)

    internal suspend fun run(
        args: List<String>,
        options: RunOptions = RunOptions(),
    ): GitResult = git.run(root, args, options)

    /** Reads without taking optional locks, for refreshes that run while the user may be typing commands. */
    internal suspend fun query(vararg args: String): String = git.exec(root, args.toList(), READ_ONLY)

    internal suspend fun query(args: List<String>): String = git.exec(root, args, READ_ONLY)

    /** The repository's `.git` directory, which is elsewhere for worktrees and submodules. */
    suspend fun gitDir(): Path = Path.of(query("rev-parse", "--absolute-git-dir").trim())

    /** True when [rev] names an existing commit. */
    suspend fun commitExists(rev: String): Boolean =
        run(listOf("rev-parse", "--verify", "--quiet", "$rev^{commit}"), READ_ONLY).ok

    suspend fun resolve(rev: String): String? =
        run(listOf("rev-parse", "--verify", "--quiet", "$rev^{commit}"), READ_ONLY)
            .takeIf { it.ok }
            ?.stdout
            ?.trim()

    companion object {
        internal val READ_ONLY = RunOptions(readOnly = true)

        /** Marks the end of options so a ref or path that starts with `-` is never read as a flag. */
        internal const val END_OF_OPTIONS = "--end-of-options"
        internal const val PATH_SEPARATOR = "--"

        /**
         * [path] as a pathspec that matches only that path. Git reads a plain pathspec as a glob,
         * so a file named `[ab].txt` would also match `a.txt`; a leading `:` is pathspec magic.
         */
        internal fun literal(path: String): String = ":(literal)$path"

        /**
         * Opens the repository that contains [path], or explains why it cannot be opened.
         *
         * The picker shows the three failures differently (missing, not a repository, no access).
         */
        suspend fun open(
            path: Path,
            git: Git = Git(),
        ): OpenResult {
            if (!path.exists()) return OpenResult.Missing(path)
            if (!path.isDirectory()) return OpenResult.NotARepository(path)
            if (!Files.isReadable(path)) return OpenResult.PermissionDenied(path)
            val result = git.run(path, listOf("rev-parse", "--show-toplevel"), READ_ONLY)
            return when {
                result.ok -> {
                    OpenResult.Opened(Repository(Path.of(result.stdout.trim()), git))
                }

                GitErrorKind.classify(result.stderr) == GitErrorKind.PermissionDenied -> {
                    OpenResult.PermissionDenied(path)
                }

                else -> {
                    OpenResult.NotARepository(path)
                }
            }
        }

        /** Creates a repository at [path]; [initialBranch] overrides `init.defaultBranch` when given. */
        suspend fun init(
            path: Path,
            initialBranch: String? = null,
            git: Git = Git(),
        ): Repository {
            Files.createDirectories(path)
            val branch = initialBranch?.takeIf { it.isNotBlank() }?.let { listOf("--initial-branch=$it") }.orEmpty()
            git.exec(path, listOf("init") + branch)
            return Repository(path.toRealPath(), git)
        }

        /** Clones [url] into [destination], reporting Git's progress lines as they arrive. */
        suspend fun clone(
            url: String,
            destination: Path,
            git: Git = Git(),
            onProgress: (String) -> Unit = {},
        ): Repository {
            destination.parent?.let { Files.createDirectories(it) }
            git.exec(
                destination.parent,
                listOf("clone", "--progress", END_OF_OPTIONS, url, destination.toString()),
                RunOptions(onProgress = onProgress),
            )
            return Repository(destination.toRealPath(), git)
        }
    }
}

sealed interface OpenResult {
    data class Opened(
        val repository: Repository,
    ) : OpenResult

    data class Missing(
        val path: Path,
    ) : OpenResult

    data class NotARepository(
        val path: Path,
    ) : OpenResult

    data class PermissionDenied(
        val path: Path,
    ) : OpenResult
}

/** The installed Git, as the onboarding check and Settings show it. */
data class GitVersion(
    val raw: String,
    val major: Int,
    val minor: Int,
) {
    val supported: Boolean
        get() = major > MIN_MAJOR || (major == MIN_MAJOR && minor >= MIN_MINOR)

    companion object {
        /** `git merge-tree --write-tree`, used for the merge preview, arrived in Git 2.38. */
        const val MIN_MAJOR = 2
        const val MIN_MINOR = 38
        private val pattern = Regex("""git version (\d+)\.(\d+)""")

        fun parse(output: String): GitVersion? =
            pattern.find(output)?.let { match ->
                GitVersion(output.trim(), match.groupValues[1].toInt(), match.groupValues[2].toInt())
            }
    }
}

/** Asks the binary for its version; null when the output is not Git's. Throws when it cannot start. */
suspend fun Git.version(): GitVersion? = GitVersion.parse(exec(null, listOf("--version")))
