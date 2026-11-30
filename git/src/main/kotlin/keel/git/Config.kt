package keel.git

/** Where a Git setting is stored. Keel writes only to the scope the user is looking at. */
enum class ConfigScope(
    val flag: String,
    val label: String,
) {
    Global("--global", "Global"),
    Local("--local", "This repository"),
}

/** One setting as stored in one scope. */
data class ConfigEntry(
    val key: String,
    val value: String,
    /** `system`, `global`, `local`, `worktree` or `command`, as `git config --show-scope` prints it. */
    val scope: String,
)

/** The value Git would use for [key] in this repository, or null when it is unset. */
suspend fun Repository.configValue(key: String): String? =
    run(listOf("config", "--get", key), Repository.READ_ONLY).takeIf { it.ok }?.stdout?.trimEnd('\n')

/** The value stored in exactly [scope], or null when that scope does not set it. */
suspend fun Repository.configValue(
    key: String,
    scope: ConfigScope,
): String? = git.configValue(root, key, scope)

suspend fun Repository.setConfig(
    key: String,
    value: String,
    scope: ConfigScope,
) {
    git.setConfig(root, key, value, scope)
}

/** Removes [key] from [scope], so the next wider scope applies again. */
suspend fun Repository.unsetConfig(
    key: String,
    scope: ConfigScope,
) {
    git.unsetConfig(root, key, scope)
}

suspend fun Repository.identity(): Identity = Identity(configValue("user.name"), configValue("user.email"))

/** Global settings can be read and written with no repository open, e.g. during onboarding. */
suspend fun Git.configValue(
    dir: java.nio.file.Path?,
    key: String,
    scope: ConfigScope,
): String? =
    run(dir, listOf("config", scope.flag, "--get", key), Repository.READ_ONLY)
        .takeIf { it.ok }
        ?.stdout
        ?.trimEnd('\n')

suspend fun Git.setConfig(
    dir: java.nio.file.Path?,
    key: String,
    value: String,
    scope: ConfigScope,
) {
    exec(dir, listOf("config", scope.flag, key, value))
}

suspend fun Git.unsetConfig(
    dir: java.nio.file.Path?,
    key: String,
    scope: ConfigScope,
) {
    // Exit code 5 means the key was not set in that scope, which is the state being asked for.
    exec(dir, listOf("config", scope.flag, "--unset-all", key), RunOptions(okExitCodes = setOf(0, EXIT_UNSET)))
}

suspend fun Git.globalIdentity(): Identity =
    Identity(
        configValue(null, "user.name", ConfigScope.Global),
        configValue(null, "user.email", ConfigScope.Global),
    )

private const val EXIT_UNSET = 5

/** Loose check that catches typos without rejecting unusual but valid addresses. */
fun isPlausibleEmail(value: String): Boolean = EMAIL.matches(value.trim())

private val EMAIL = Regex("""^[^\s@]+@[^\s@]+$""")
