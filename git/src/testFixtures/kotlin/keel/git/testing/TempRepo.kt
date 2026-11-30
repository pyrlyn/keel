package keel.git.testing

import keel.git.Git
import keel.git.Repository
import keel.git.RunOptions
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong

/**
 * A throwaway repository for tests, driven by the system `git`.
 *
 * Everything lives in one temp directory, the [sandbox]: the repository itself, any bare remotes and
 * clones made from it, and a Git config that replaces the user's own, so a test never reads or changes
 * the machine's Git settings. Commits made through this class get fixed, strictly increasing dates in
 * the past, which keeps history order stable and earlier than anything the code under test commits.
 */
class TempRepo private constructor(
    /** The temp directory holding this repository and everything created next to it. */
    val sandbox: Path,
    val root: Path,
    /** A `git` runner isolated from the user's and the system's configuration. */
    val git: Git,
    private val clock: AtomicLong,
    private val ownsSandbox: Boolean,
) : AutoCloseable {
    val repository: Repository = Repository(root, git)

    /** Writes [text] to [path] (relative to the repository root), creating parent directories. */
    fun write(
        path: String,
        text: String,
    ): Path {
        val file = root.resolve(path)
        file.parent?.let { Files.createDirectories(it) }
        return Files.writeString(file, text)
    }

    fun read(path: String): String = Files.readString(root.resolve(path))

    fun delete(path: String) {
        Files.delete(root.resolve(path))
    }

    /** Runs `git` in the repository and returns its stdout; a failing command throws. */
    fun git(vararg args: String): String = runBlocking { git.exec(root, args.toList(), RunOptions(env = nextDates())) }

    /** Writes [files] (path to content), stages everything and commits. Returns the new commit's hash. */
    fun commit(
        message: String,
        vararg files: Pair<String, String>,
    ): String {
        files.forEach { (path, text) -> write(path, text) }
        git("add", "--all")
        git("commit", "--allow-empty", "--message", message)
        return head()
    }

    fun head(): String = git("rev-parse", "HEAD").trim()

    /** Creates an empty bare repository in the sandbox and registers it here as remote [name]. */
    fun addBareRemote(name: String = "origin"): Path {
        val path = sandbox.resolve("$name.git")
        runBlocking { git.exec(sandbox, listOf("init", "--bare", path.toString())) }
        git("remote", "add", name, path.toString())
        return path
    }

    /** Clones [source] into the sandbox as [directory]: a second working copy, e.g. another contributor. */
    fun cloneOf(
        source: Path,
        directory: String,
    ): TempRepo {
        val target = sandbox.resolve(directory)
        runBlocking { git.exec(sandbox, listOf("clone", source.toString(), target.toString())) }
        return TempRepo(sandbox, target, git, clock, ownsSandbox = false)
    }

    /** Deletes the sandbox. Clones made by [cloneOf] share it and need no close of their own. */
    override fun close() {
        if (ownsSandbox) sandbox.toFile().deleteRecursively()
    }

    private fun nextDates(): Map<String, String> {
        val date = "@${clock.incrementAndGet()} +0000"
        return mapOf("GIT_AUTHOR_DATE" to date, "GIT_COMMITTER_DATE" to date)
    }

    companion object {
        const val USER_NAME = "Test User"
        const val USER_EMAIL = "test@example.com"
        const val DEFAULT_BRANCH = "main"

        /** 2024-01-01T00:00:00Z: safely before "now", so commits by the code under test sort last. */
        private const val FIRST_COMMIT_EPOCH_SECONDS = 1_704_067_200L

        private val CONFIG =
            """
            [user]
                name = $USER_NAME
                email = $USER_EMAIL
            [init]
                defaultBranch = $DEFAULT_BRANCH
            [commit]
                gpgsign = false
            [tag]
                gpgsign = false
            """.trimIndent()

        /** Creates a sandbox with an initialised repository on [DEFAULT_BRANCH] and no commits. */
        fun create(): TempRepo {
            // The real path: Git reports resolved paths, and macOS temp directories sit behind a symlink.
            val sandbox = Files.createTempDirectory("keel-git-").toRealPath()
            val config = Files.writeString(sandbox.resolve("gitconfig"), CONFIG)
            val home = Files.createDirectories(sandbox.resolve("home"))
            val git =
                Git(
                    environment =
                        mapOf(
                            "GIT_CONFIG_GLOBAL" to config.toString(),
                            "GIT_CONFIG_NOSYSTEM" to "1",
                            // Global ignore and attributes files are looked up under these two.
                            "HOME" to home.toString(),
                            "XDG_CONFIG_HOME" to home.resolve(".config").toString(),
                        ),
                )
            val root = Files.createDirectories(sandbox.resolve("repo"))
            runBlocking { git.exec(root, listOf("init")) }
            return TempRepo(sandbox, root, git, AtomicLong(FIRST_COMMIT_EPOCH_SECONDS), ownsSandbox = true)
        }
    }
}
