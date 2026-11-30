package keel.git

import java.nio.file.Files
import java.time.Instant
import kotlin.io.path.exists

data class Remote(
    val name: String,
    val fetchUrl: String,
    val pushUrl: String,
) {
    /** The URLs with any embedded credentials masked, for display and logs. */
    val safeFetchUrl: String get() = Redactor.redact(fetchUrl)
    val safePushUrl: String get() = Redactor.redact(pushUrl)
}

/** How `pull` joins the remote's commits with local ones. */
enum class PullStrategy(
    val flag: String,
    val label: String,
) {
    Merge("--no-rebase", "Merge"),
    Rebase("--rebase", "Rebase"),
}

data class FetchOptions(
    /** Null fetches every remote. */
    val remote: String? = null,
    val prune: Boolean = false,
)

data class PushOptions(
    val remote: String,
    val branch: String,
    val setUpstream: Boolean = false,
    /** Overwrites the remote branch only if it is still where the last fetch saw it. Confirmed in the UI. */
    val forceWithLease: Boolean = false,
    val tags: Boolean = false,
)

suspend fun Repository.remotes(): List<Remote> = RemoteParser.parse(query("remote", "--verbose"))

suspend fun Repository.addRemote(
    name: String,
    url: String,
) {
    exec("remote", "add", Repository.END_OF_OPTIONS, name, url)
}

/** Changes a remote's URLs; a blank [pushUrl] makes pushes use the fetch URL again. */
suspend fun Repository.setRemoteUrls(
    name: String,
    fetchUrl: String,
    pushUrl: String,
) {
    exec("remote", "set-url", Repository.END_OF_OPTIONS, name, fetchUrl)
    if (pushUrl.isBlank() || pushUrl == fetchUrl) {
        // Unsetting a key that is not set exits with 5; either way the push URL is gone afterwards.
        run(listOf("config", "--unset-all", "remote.$name.pushurl"))
    } else {
        exec("remote", "set-url", "--push", Repository.END_OF_OPTIONS, name, pushUrl)
    }
}

/** Removes a remote and its remote-tracking branches. Local branches are untouched. */
suspend fun Repository.removeRemote(name: String) {
    exec("remote", "remove", Repository.END_OF_OPTIONS, name)
}

suspend fun Repository.fetch(
    options: FetchOptions = FetchOptions(),
    onProgress: (String) -> Unit = {},
): String {
    val args =
        buildList {
            add("fetch")
            add("--progress")
            if (options.prune) add("--prune")
            add(options.remote ?: "--all")
        }
    return run(args, RunOptions(onProgress = onProgress)).orThrow(args)
}

/** Pulls the current branch from its upstream with an explicit [strategy], never Git's unset default. */
suspend fun Repository.pull(
    strategy: PullStrategy,
    onProgress: (String) -> Unit = {},
): String {
    val args = listOf("pull", "--progress", strategy.flag)
    return run(args, RunOptions(onProgress = onProgress, env = NO_EDITOR)).orThrow(args)
}

suspend fun Repository.push(
    options: PushOptions,
    onProgress: (String) -> Unit = {},
): String {
    val args =
        buildList {
            add("push")
            add("--progress")
            if (options.setUpstream) add("--set-upstream")
            if (options.forceWithLease) add(lease(options))
            if (options.tags) add("--tags")
            add(Repository.END_OF_OPTIONS)
            add(options.remote)
            add(options.branch)
        }
    return run(args, RunOptions(onProgress = onProgress)).orThrow(args)
}

/**
 * Names the commit the remote branch must still be at. The bare flag trusts the remote-tracking ref,
 * which Git documents as unsafe when anything fetches in the background.
 */
private suspend fun Repository.lease(options: PushOptions): String {
    val expected = resolve("refs/remotes/${options.remote}/${options.branch}") ?: return "--force-with-lease"
    return "--force-with-lease=${options.branch}:$expected"
}

/** Git reports transfers on stderr even when they succeed, so the activity log shows both streams. */
private fun GitResult.orThrow(args: List<String>): String {
    if (!ok) throw GitException(Git.failureOf(args, this))
    return Redactor.redact((stdout + stderr).trim())
}

/** When this repository last fetched, read from `FETCH_HEAD`; null if it never has. */
suspend fun Repository.lastFetched(): Instant? {
    val file = gitDir().resolve("FETCH_HEAD")
    return if (file.exists()) Files.getLastModifiedTime(file).toInstant() else null
}

/** The pull strategy from `pull.rebase`, or null when the user never chose one. */
suspend fun Repository.configuredPullStrategy(): PullStrategy? =
    when (configValue("pull.rebase")?.lowercase()) {
        null -> null
        "false" -> PullStrategy.Merge
        else -> PullStrategy.Rebase
    }

/** Merge and rebase steps would open an editor for a message Keel did not ask for; `true` accepts it. */
internal val NO_EDITOR = mapOf("GIT_EDITOR" to "true", "GIT_SEQUENCE_EDITOR" to "true")

internal object RemoteParser {
    private val line = Regex("""^(\S+)\t(.+) \((fetch|push)\)$""")

    fun parse(output: String): List<Remote> {
        val fetch = linkedMapOf<String, String>()
        val push = mutableMapOf<String, String>()
        for (match in output.lineSequence().mapNotNull { line.find(it) }) {
            val (name, url, direction) = match.destructured
            if (direction == "fetch") fetch[name] = url else push[name] = url
        }
        return fetch.map { (name, url) -> Remote(name, url, push[name] ?: url) }
    }
}

/** Turns a remote URL into the web address of the repository, for "Open on host". */
object HostUrl {
    private val scp = Regex("""^(?:[^@/\s]+@)?([^:/\s]+):(?!/)(.+?)(?:\.git)?/?$""")
    private val url = Regex("""^(?:https?|ssh|git)://(?:[^@/\s]+@)?([^:/\s]+)(?::\d+)?/(.+?)(?:\.git)?/?$""")

    /** `https://host/owner/repo` for HTTPS, SSH and scp-style URLs; null for local paths. */
    fun web(remoteUrl: String): String? {
        val match = url.find(remoteUrl.trim()) ?: scp.find(remoteUrl.trim()) ?: return null
        val (host, path) = match.destructured
        return "https://$host/$path"
    }

    fun commit(
        remoteUrl: String,
        hash: String,
    ): String? = web(remoteUrl)?.let { "$it/commit/$hash" }

    fun branch(
        remoteUrl: String,
        branch: String,
    ): String? = web(remoteUrl)?.let { "$it/tree/$branch" }
}
