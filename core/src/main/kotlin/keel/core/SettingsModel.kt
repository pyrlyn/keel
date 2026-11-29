package keel.core

import keel.git.ConfigScope
import keel.git.Git
import keel.git.GitException
import keel.git.GitVersion
import keel.git.PullStrategy
import keel.git.configValue
import keel.git.isPlausibleEmail
import keel.git.setConfig
import keel.git.unsetConfig
import keel.git.version
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The pages of Settings, in sidebar order. */
enum class SettingsSection(
    val label: String,
) {
    General("General"),
    Appearance("Appearance"),
    Identity("Git identity"),
    Signing("Signing"),
    Credentials("Remotes and credentials"),
    Integrations("Integrations"),
    Keybindings("Keybindings"),
    About("About"),
}

/** One allowed value of a Git setting that is a choice rather than free text. */
data class SettingOption(
    val value: String,
    val label: String,
)

/**
 * The Git settings Keel edits. They live in Git's own config, never in Keel's files, so the command line
 * and Keel always agree.
 *
 * A setting with [options] is a choice; one without is free text. [localOverride] is false for settings
 * that only make sense for the whole machine.
 */
enum class GitSetting(
    val key: String,
    val label: String,
    val section: SettingsSection,
    val options: List<SettingOption> = emptyList(),
    val localOverride: Boolean = true,
) {
    UserName("user.name", "Name", SettingsSection.Identity),
    UserEmail("user.email", "Email", SettingsSection.Identity),
    PullMode(
        "pull.rebase",
        "Pull strategy",
        SettingsSection.General,
        listOf(SettingOption("false", PullStrategy.Merge.label), SettingOption("true", PullStrategy.Rebase.label)),
    ),
    DefaultBranch(
        "init.defaultBranch",
        "Default branch name for new repositories",
        SettingsSection.General,
        localOverride = false,
    ),
    MergeTool("merge.tool", "Merge tool", SettingsSection.General),
    SignCommits(
        "commit.gpgsign",
        "Sign commits",
        SettingsSection.Signing,
        listOf(SettingOption("true", "On"), SettingOption("false", "Off")),
    ),
    SigningFormat(
        "gpg.format",
        "Signing key type",
        SettingsSection.Signing,
        listOf(SettingOption("openpgp", "GPG key"), SettingOption("ssh", "SSH key")),
    ),
    SigningKey("user.signingkey", "Signing key", SettingsSection.Signing),
    CredentialHelper("credential.helper", "Credential helper", SettingsSection.Credentials, localOverride = false),
    ;

    /** What is wrong with [value] for this setting, or null when it can be saved. */
    fun problem(value: String): String? =
        when {
            options.isNotEmpty() && options.none { it.value == value } -> "Choose one of the listed values."
            this == UserEmail && !isPlausibleEmail(value) -> "This does not look like an email address."
            this == DefaultBranch && value.any(Char::isWhitespace) -> "A branch name cannot contain spaces."
            else -> null
        }
}

/** What each scope stores for every [GitSetting]. [local] is null when no repository is open. */
data class GitValues(
    val global: Map<GitSetting, String?> = emptyMap(),
    val local: Map<GitSetting, String?>? = null,
) {
    fun value(
        setting: GitSetting,
        scope: ConfigScope,
    ): String? = if (scope == ConfigScope.Global) global[setting] else local?.get(setting)
}

/**
 * Settings: Keel's own preferences and the Git config Keel needs, global and for one repository.
 *
 * [workspace] is null when Settings is opened with no repository; the repository-scoped fields are then
 * unavailable. Every Git field is saved on its own and only to the scope it is shown under, so a local
 * override never rewrites the global value.
 */
class SettingsModel(
    val app: AppModel,
    val workspace: Workspace?,
) {
    private val context get() = app.context
    private val scope get() = context.scope
    private val sectionFlow = MutableStateFlow(SettingsSection.General)
    private val gitFlow = MutableStateFlow<Loadable<GitValues>>(Loadable.Loading)
    private val errorFlow = MutableStateFlow<Map<String, String>>(emptyMap())
    private val probingFlow = MutableStateFlow(false)

    val section: StateFlow<SettingsSection> = sectionFlow.asStateFlow()
    val settings: StateFlow<Settings> get() = context.settings.value

    /** The Git config values, read fresh by [load]. */
    val git: StateFlow<Loadable<GitValues>> = gitFlow.asStateFlow()

    /** Problems shown under the field they belong to, keyed by [fieldId] or [GIT_PATH_FIELD]. */
    val errors: StateFlow<Map<String, String>> = errorFlow.asStateFlow()

    /** The installed Git as last probed. */
    val gitCheck: StateFlow<Loadable<GitVersion>> get() = app.gitCheck

    /** True while a newly entered Git path is being tried. */
    val probing: StateFlow<Boolean> = probingFlow.asStateFlow()

    val repositoryName: String? get() = workspace?.repository?.name

    /** Whether "this repository" fields can be edited. */
    val localAvailability: Availability get() = Availability.unless(workspace == null, NO_REPOSITORY)

    /** Every shortcut, grouped by where it applies, for the read-only keybinding viewer. */
    val keymap: List<Pair<KeyContext, List<KeyAction>>>
        get() = KeyContext.entries.map { it to Keymap.bindings(it) }.filter { it.second.isNotEmpty() }

    fun show(section: SettingsSection) {
        sectionFlow.value = section
    }

    fun load(): Job = scope.launch { gitFlow.value = readValues() }

    fun setTheme(mode: ThemeMode) = context.settings.update { it.copy(theme = mode) }

    fun setFontSize(size: Int) =
        context.settings.update { it.copy(fontSize = size.coerceIn(Settings.MIN_FONT_SIZE, Settings.MAX_FONT_SIZE)) }

    /** Changes the defaults new diff views start with. */
    fun setDiff(transform: (DiffDefaults) -> DiffDefaults) =
        context.settings.update { current ->
            val next = transform(current.diff)
            current.copy(
                diff = next.copy(contextLines = next.contextLines.coerceIn(MIN_CONTEXT_LINES, MAX_CONTEXT_LINES)),
            )
        }

    fun setShowTips(show: Boolean) = context.settings.update { it.copy(showTips = show) }

    fun setCloneDirectory(path: String?) = context.settings.update { it.copy(cloneDirectory = path.clean()) }

    fun setEditor(command: String?) = context.settings.update { it.copy(editor = command.clean()) }

    fun setKeymapPreset(preset: String) {
        if (preset in Keymap.presets) context.settings.update { it.copy(keymapPreset = preset) }
    }

    /**
     * Saves the path to the Git binary, but only after that binary answered as a usable Git; an empty
     * [path] goes back to the `git` on PATH. The application-wide Git check then runs again.
     */
    fun setGitPath(path: String): Job =
        scope.launch {
            val text = path.trim()
            probingFlow.value = true
            val problem = if (text.isEmpty()) null else gitPathProblem(text)
            probingFlow.value = false
            if (problem != null) {
                errorFlow.update { it + (GIT_PATH_FIELD to problem) }
                return@launch
            }
            errorFlow.update { it - GIT_PATH_FIELD }
            context.settings.update { it.copy(gitPath = text.ifEmpty { null }) }
            app.checkGit().join()
            gitFlow.value = readValues()
        }

    /**
     * Stores [value] for [setting] in exactly [scope]. A null or blank value removes the setting from
     * that scope, which for a repository means "inherit the global value" again.
     */
    fun setGit(
        setting: GitSetting,
        scope: ConfigScope,
        value: String?,
    ): Job =
        this.scope.launch {
            val text = value?.trim().orEmpty()
            val id = fieldId(setting, scope)
            val problem = blocked(setting, scope) ?: text.takeIf { it.isNotEmpty() }?.let(setting::problem)
            if (problem != null) {
                errorFlow.update { it + (id to problem) }
                return@launch
            }
            try {
                write(setting, scope, text)
                errorFlow.update { it - id }
            } catch (e: GitException) {
                val error = e.toUserError()
                errorFlow.update { it + (id to "${error.title}. ${error.advice}") }
            }
            gitFlow.value = readValues()
            // Other screens show the identity and the pull strategy; let them see the new values.
            if (scope == ConfigScope.Local) workspace?.refreshAsync()
        }

    /** Drops the repository's own value so the global one applies again. */
    fun inherit(setting: GitSetting): Job = setGit(setting, ConfigScope.Local, null)

    private fun blocked(
        setting: GitSetting,
        scope: ConfigScope,
    ): String? =
        when {
            scope == ConfigScope.Global -> null
            workspace == null -> NO_REPOSITORY
            !setting.localOverride -> GLOBAL_ONLY
            else -> null
        }

    private suspend fun write(
        setting: GitSetting,
        scope: ConfigScope,
        text: String,
    ) {
        val dir = workspace?.repository?.root.takeIf { scope == ConfigScope.Local }
        if (text.isEmpty()) {
            git().unsetConfig(dir, setting.key, scope)
        } else {
            git().setConfig(dir, setting.key, text, scope)
        }
    }

    private suspend fun readValues(): Loadable<GitValues> =
        loadable {
            val root = workspace?.repository?.root
            GitValues(
                global = GitSetting.entries.associateWith { git().configValue(null, it.key, ConfigScope.Global) },
                local =
                    root?.let { dir ->
                        GitSetting.entries
                            .filter { it.localOverride }
                            .associateWith { git().configValue(dir, it.key, ConfigScope.Local) }
                    },
            )
        }

    private suspend fun gitPathProblem(path: String): String? =
        try {
            val version = Git(path).version()
            when {
                version == null -> NOT_GIT
                !version.supported -> "${version.raw}. ${AppModel.TOO_OLD}"
                else -> null
            }
        } catch (_: GitException) {
            CANNOT_START
        }

    private fun git(): Git = workspace?.repository?.git ?: context.git()

    private fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotEmpty() }

    companion object {
        /** Written into the jar by the build; classes run outside a jar have none. */
        val version: String = SettingsModel::class.java.`package`.implementationVersion ?: UNPACKAGED_VERSION
        const val UNPACKAGED_VERSION = "development build"
        const val LICENSE = "Not decided yet"
        const val DOCS_URL = "https://github.com/pyrlyn/keel#readme"
        const val GIT_PATH_FIELD = "keel:gitPath"
        const val MIN_CONTEXT_LINES = 0
        const val MAX_CONTEXT_LINES = 20
        const val NO_REPOSITORY = "Open a repository to change its own settings."
        const val GLOBAL_ONLY = "This setting applies to the whole machine and has no per-repository value."
        const val NOT_GIT = "This program is not Git."
        const val CANNOT_START = "Git could not be started from this path."

        fun fieldId(
            setting: GitSetting,
            scope: ConfigScope,
        ): String = "${scope.name}:${setting.key}"
    }
}
