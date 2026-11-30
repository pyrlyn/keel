package keel.git

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.nio.file.Path
import kotlin.concurrent.thread

/** What one `git` invocation printed and how it ended. */
data class GitResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
) {
    val ok: Boolean get() = exitCode == Git.EXIT_OK
}

/**
 * Extra knobs for one invocation.
 *
 * [onProgress] receives stderr as it arrives, one call per line or carriage-return update, which is how
 * Git reports transfer progress.
 */
data class RunOptions(
    val stdin: String? = null,
    val env: Map<String, String> = emptyMap(),
    val okExitCodes: Set<Int> = setOf(Git.EXIT_OK),
    val onProgress: ((String) -> Unit)? = null,
    val readOnly: Boolean = false,
)

/**
 * Runs the system `git` binary.
 *
 * Every Keel feature goes through here, so the behaviour users get (hooks, signing, credential helpers,
 * config) is exactly their own Git's. See docs/RESEARCH.md for why a library backend was not chosen.
 */
class Git(
    val executable: String = DEFAULT_EXECUTABLE,
    private val environment: Map<String, String> = emptyMap(),
) {
    /** Runs `git` and returns whatever happened; only a missing or unstartable binary throws. */
    suspend fun run(
        dir: Path?,
        args: List<String>,
        options: RunOptions = RunOptions(),
    ): GitResult =
        withContext(Dispatchers.IO) {
            val process = start(dir, args, options)
            // A thread blocked on the process's pipe ignores interruption, so cancellation has to end the
            // process itself; otherwise a cancelled fetch or clone would run on unseen until Git finished.
            val killOnCancel =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        if (process.isAlive) process.destroyTree()
                    }
                }
            try {
                runInterruptible { collect(process, options) }
            } finally {
                killOnCancel.cancel()
                if (process.isAlive) process.destroyTree()
            }
        }

    /** Runs `git` and returns stdout, throwing [GitException] when the exit code is not accepted. */
    suspend fun exec(
        dir: Path?,
        args: List<String>,
        options: RunOptions = RunOptions(),
    ): String {
        val result = run(dir, args, options)
        if (result.exitCode !in options.okExitCodes) throw GitException(failureOf(args, result))
        return result.stdout
    }

    private fun start(
        dir: Path?,
        args: List<String>,
        options: RunOptions,
    ): Process {
        val builder = ProcessBuilder(listOf(executable) + FIXED_CONFIG + args)
        dir?.let { builder.directory(it.toFile()) }
        val env = builder.environment()
        env.putAll(BASE_ENV)
        // A status refresh in the background must not take the index lock away from the user's own commands.
        if (options.readOnly) env[ENV_OPTIONAL_LOCKS] = "0"
        env.putAll(environment)
        env.putAll(options.env)
        return try {
            builder.start()
        } catch (e: IOException) {
            throw GitException(
                GitFailure(
                    kind = GitErrorKind.GitMissing,
                    command = describe(args),
                    exitCode = EXIT_NOT_STARTED,
                    stderr = e.message.orEmpty(),
                ),
                e,
            )
        }
    }

    private fun collect(
        process: Process,
        options: RunOptions,
    ): GitResult {
        val stderr = StringBuilder()
        val errReader =
            thread(name = "git-stderr", isDaemon = true) {
                readProgress(process.errorStream, stderr, options.onProgress)
            }
        process.outputStream.use { out -> options.stdin?.let { out.write(it.toByteArray()) } }
        val stdout = process.inputStream.readBytes().toString(Charsets.UTF_8)
        val exitCode = process.waitFor()
        errReader.join()
        return GitResult(exitCode, stdout, stderr.toString())
    }

    private fun readProgress(
        stream: InputStream,
        sink: StringBuilder,
        onProgress: ((String) -> Unit)?,
    ) {
        val line = StringBuilder()
        stream.reader().use { reader ->
            while (true) {
                val code = reader.read()
                if (code < 0) break
                val char = code.toChar()
                sink.append(char)
                if (char == '\n' || char == '\r') {
                    if (line.isNotBlank()) onProgress?.invoke(line.toString())
                    line.clear()
                } else {
                    line.append(char)
                }
            }
        }
        if (line.isNotBlank()) onProgress?.invoke(line.toString())
    }

    private fun Process.destroyTree() {
        descendants().forEach { it.destroy() }
        destroy()
    }

    companion object {
        const val DEFAULT_EXECUTABLE = "git"
        const val EXIT_OK = 0

        /** `git diff --no-index` and `git merge-tree` use 1 for "differences found", not for failure. */
        const val EXIT_DIFFERENCES = 1
        const val EXIT_NOT_STARTED = -1
        private const val ENV_OPTIONAL_LOCKS = "GIT_OPTIONAL_LOCKS"

        // Paths are parsed, so they must arrive unquoted and uncoloured whatever the user's config says.
        private val FIXED_CONFIG = listOf("-c", "core.quotepath=false", "-c", "color.ui=false")

        private val BASE_ENV =
            mapOf(
                // Keel has no terminal: a prompt would hang forever, so make Git fail fast instead.
                "GIT_TERMINAL_PROMPT" to "0",
                // Error classification matches English messages.
                "LC_ALL" to "C",
                "LANGUAGE" to "C",
                "GIT_PAGER" to "cat",
            )

        fun describe(args: List<String>): String = Redactor.redact("git " + args.joinToString(" "))

        internal fun failureOf(
            args: List<String>,
            result: GitResult,
        ): GitFailure {
            val text = result.stderr.ifBlank { result.stdout }
            return GitFailure(
                kind = GitErrorKind.classify(result.stderr + "\n" + result.stdout),
                command = describe(args),
                exitCode = result.exitCode,
                stderr = Redactor.redact(text.trim()),
            )
        }
    }
}
