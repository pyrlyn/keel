package keel.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import keel.core.Destination
import keel.core.GitSetting
import keel.core.GitValues
import keel.core.KeyAction
import keel.core.Keymap
import keel.core.Loadable
import keel.core.Settings
import keel.core.SettingsModel
import keel.core.SettingsSection
import keel.core.Severity
import keel.core.ThemeMode
import keel.git.ConfigScope
import keel.git.GitVersion
import kotlinx.coroutines.launch

private const val INHERIT = "Inherit global"
private const val NOT_SET = "Not set"
private const val CLONE_LOCATION = "Default clone location"

/**
 * Settings: Keel's own preferences and the Git configuration it needs.
 *
 * Every Git value is shown and saved per scope, "Global" beside "This repository", so it is always
 * clear which one a change touches.
 */
@Composable
fun SettingsScreen(
    model: SettingsModel,
    modifier: Modifier = Modifier,
) {
    val section by model.section.collectAsState()
    val workspace = model.workspace
    if (workspace != null) ReloadOnChange(workspace) { model.load() } else LaunchedEffect(model) { model.load() }
    Row(modifier.fillMaxSize().background(keelColors.background)) {
        SectionList(section, model::show)
        Box(Modifier.width(Dimens.Border).fillMaxHeight().background(keelColors.border))
        Column(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(Dimens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(Dimens.SpaceMd),
        ) {
            Text(section.label, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            when (section) {
                SettingsSection.General -> General(model)
                SettingsSection.Appearance -> Appearance(model)
                SettingsSection.Identity, SettingsSection.Signing -> GitFields(model, section)
                SettingsSection.Credentials -> Credentials(model)
                SettingsSection.Integrations -> Muted(INTEGRATIONS_NOTE)
                SettingsSection.Keybindings -> Keybindings(model)
                SettingsSection.About -> About()
            }
        }
    }
}

/** One line of text for the result of the Git check, for places that state it without a banner. */
internal fun gitCheckText(check: Loadable<GitVersion>): String =
    when (check) {
        is Loadable.Loading -> "Checking"
        is Loadable.Ready -> "OK, ${check.value.raw}"
        is Loadable.Failed -> "${Severity.Error.label}, ${check.error.title}"
    }

@Composable
private fun SectionList(
    current: SettingsSection,
    onSelect: (SettingsSection) -> Unit,
) {
    Column(Modifier.width(Dimens.SidebarWidth).fillMaxHeight().background(keelColors.sidebar)) {
        SettingsSection.entries.forEach { section ->
            ListRow(section == current, "${section.label} settings", { onSelect(section) }) { Text(section.label) }
        }
    }
}

@Composable
private fun General(model: SettingsModel) {
    val settings by model.settings.collectAsState()
    val desktop = LocalDesktop.current
    val scope = rememberCoroutineScope()
    SavedTextField(
        CLONE_LOCATION,
        settings.cloneDirectory.orEmpty(),
        { model.setCloneDirectory(it) },
        hint = "Your home folder",
    ) {
        SecondaryButton(
            "Choose…",
            { scope.launch { desktop.pickFolder(CLONE_LOCATION)?.let { model.setCloneDirectory(it.toString()) } } },
        )
    }
    LabeledCheckbox("Show tips on the welcome screen", settings.showTips, model::setShowTips)
    SectionHeader("External tools")
    GitPath(model, settings.gitPath)
    SavedTextField(
        "Editor",
        settings.editor.orEmpty(),
        { model.setEditor(it) },
        hint = "The system's default application",
    )
    SectionHeader("Git")
    GitFields(model, SettingsSection.General)
}

@Composable
private fun GitPath(
    model: SettingsModel,
    stored: String?,
) {
    val errors by model.errors.collectAsState()
    val probing by model.probing.collectAsState()
    val check by model.gitCheck.collectAsState()
    SavedTextField(
        "Git binary path",
        stored.orEmpty(),
        { model.setGitPath(it) },
        error = errors[SettingsModel.GIT_PATH_FIELD],
        hint = "git, as found on PATH",
    )
    Row(
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (probing) Spinner()
        Muted(if (probing) "Trying this Git" else "Git: ${gitCheckText(check)}")
    }
}

@Composable
private fun Appearance(model: SettingsModel) {
    val settings by model.settings.collectAsState()
    val diff = settings.diff
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm), verticalAlignment = Alignment.CenterVertically) {
        Text("Theme")
        ThemeMode.entries.forEach { mode ->
            KeelChip(
                mode.label,
                settings.theme == mode,
                { model.setTheme(mode) },
                Modifier.semantics { contentDescription = "Theme: ${mode.label}" },
            )
        }
    }
    Stepper("Font size", settings.fontSize, Settings.MIN_FONT_SIZE..Settings.MAX_FONT_SIZE, model::setFontSize)
    SectionHeader("Diff defaults")
    LabeledCheckbox("Side-by-side view", diff.split, { on -> model.setDiff { it.copy(split = on) } })
    LabeledCheckbox(
        "Ignore whitespace",
        diff.ignoreWhitespace,
        { on -> model.setDiff { it.copy(ignoreWhitespace = on) } },
    )
    LabeledCheckbox("Highlight changed words", diff.wordDiff, { on -> model.setDiff { it.copy(wordDiff = on) } })
    LabeledCheckbox("Wrap long lines", diff.wrap, { on -> model.setDiff { it.copy(wrap = on) } })
    Stepper(
        "Context lines",
        diff.contextLines,
        SettingsModel.MIN_CONTEXT_LINES..SettingsModel.MAX_CONTEXT_LINES,
        { lines -> model.setDiff { it.copy(contextLines = lines) } },
    )
}

/** A whole number changed one step at a time; the buttons say what they change, not only "+" and "−". */
@Composable
private fun Stepper(
    label: String,
    value: Int,
    range: IntRange,
    onChange: (Int) -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm), verticalAlignment = Alignment.CenterVertically) {
        Text("$label: $value", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        SecondaryButton(
            "−",
            { onChange(value - 1) },
            Modifier.semantics { contentDescription = "Decrease ${label.lowercase()}" },
            enabled = value > range.first,
        )
        SecondaryButton(
            "+",
            { onChange(value + 1) },
            Modifier.semantics { contentDescription = "Increase ${label.lowercase()}" },
            enabled = value < range.last,
        )
    }
}

/** The Git settings of [section], once Git's configuration has been read. */
@Composable
private fun GitFields(
    model: SettingsModel,
    section: SettingsSection,
) {
    val git by model.git.collectAsState()
    val errors by model.errors.collectAsState()
    val settings = GitSetting.entries.filter { it.section == section }
    when (val state = git) {
        is Loadable.Loading -> {
            LoadingState("Reading Git configuration")
        }

        is Loadable.Failed -> {
            ErrorState(state.error, onRetry = { model.load() })
        }

        is Loadable.Ready -> {
            if (settings.any { it.localOverride }) RepositoryBanner(model)
            settings.forEach { GitField(model, it, state.value, errors) }
        }
    }
}

@Composable
private fun RepositoryBanner(model: SettingsModel) {
    val name = model.repositoryName
    if (name == null) {
        Banner(Severity.Info, "No repository is open", message = SettingsModel.NO_REPOSITORY)
    } else {
        Banner(
            Severity.Info,
            "${ConfigScope.Local.label} is $name",
            message = "A value set for this repository applies here only and never changes the global one.",
        )
    }
}

@Composable
private fun GitField(
    model: SettingsModel,
    setting: GitSetting,
    values: GitValues,
    errors: Map<String, String>,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.SpaceXs)) {
        Text(setting.label, style = MaterialTheme.typography.titleSmall)
        ScopeValue(model, setting, ConfigScope.Global, values, errors)
        when {
            !setting.localOverride -> Muted(SettingsModel.GLOBAL_ONLY)
            model.localAvailability.enabled -> ScopeValue(model, setting, ConfigScope.Local, values, errors)
        }
    }
}

/** One setting in one scope. The scope is part of the field's name, so it is read out with it. */
@Composable
private fun ScopeValue(
    model: SettingsModel,
    setting: GitSetting,
    scope: ConfigScope,
    values: GitValues,
    errors: Map<String, String>,
) {
    val value = values.value(setting, scope)
    val name = "${setting.label} (${scope.label})"
    val error = errors[SettingsModel.fieldId(setting, scope)]
    if (setting.options.isEmpty()) {
        SavedTextField(name, value.orEmpty(), { model.setGit(setting, scope, it) }, error = error) {
            if (scope == ConfigScope.Local) {
                SecondaryButton(
                    INHERIT,
                    { model.inherit(setting) },
                    Modifier.semantics { contentDescription = "$INHERIT for ${setting.label}" },
                    enabled = value != null,
                )
            }
        }
    } else {
        Choice(model, setting, scope, value)
        error?.let { FieldError(it) }
    }
    if (scope == ConfigScope.Local) {
        Muted(if (value == null) "$name inherits the global value." else "$name overrides the global value.")
    }
}

@Composable
private fun Choice(
    model: SettingsModel,
    setting: GitSetting,
    scope: ConfigScope,
    value: String?,
) {
    val name = "${setting.label} (${scope.label})"
    val unset = if (scope == ConfigScope.Local) INHERIT else NOT_SET
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm), verticalAlignment = Alignment.CenterVertically) {
        Text(name)
        setting.options.forEach { option ->
            KeelChip(
                option.label,
                value == option.value,
                { model.setGit(setting, scope, option.value) },
                Modifier.semantics { contentDescription = "$name: ${option.label}" },
            )
        }
        KeelChip(
            unset,
            value == null,
            { model.setGit(setting, scope, null) },
            Modifier.semantics { contentDescription = "$name: $unset" },
        )
    }
    // Git accepts values Keel does not offer; say what is stored rather than show nothing selected.
    if (value != null && setting.options.none { it.value == value }) Muted("Current value: $value")
}

@Composable
private fun FieldError(text: String) {
    Text(
        "${Severity.Error.label}: $text",
        Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
        color = keelColors.error,
        style = MaterialTheme.typography.bodySmall,
    )
}

/**
 * A text setting that is saved on request, not on every key press: a half-typed email or path must not
 * reach Git's configuration. [stored] is what is saved now; the field goes back to it when it changes.
 */
@Composable
private fun SavedTextField(
    label: String,
    stored: String,
    onSave: (String) -> Unit,
    error: String? = null,
    hint: String? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    var text by remember(stored) { mutableStateOf(stored) }
    val changed = text.trim() != stored
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm), verticalAlignment = Alignment.CenterVertically) {
        KeelTextField(
            text,
            { text = it },
            label,
            Modifier.weight(1f),
            error = error,
            hint = hint,
            onSubmit = { if (changed) onSave(text) },
        )
        SecondaryButton(
            "Save",
            { onSave(text) },
            Modifier.semantics { contentDescription = "Save $label" },
            enabled = changed,
        )
        trailing()
    }
}

@Composable
private fun Credentials(model: SettingsModel) {
    val workspace = model.workspace
    GitFields(model, SettingsSection.Credentials)
    SectionHeader("Remotes")
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm), verticalAlignment = Alignment.CenterVertically) {
        SecondaryButton(
            "Manage remotes",
            { workspace?.navigate(Destination.Remotes) },
            enabled = workspace != null,
        )
        if (workspace == null) Muted(SettingsModel.NO_REPOSITORY)
    }
}

@Composable
private fun Keybindings(model: SettingsModel) {
    val settings by model.settings.collectAsState()
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm), verticalAlignment = Alignment.CenterVertically) {
        Text("Preset")
        Keymap.presets.forEach { (id, label) ->
            KeelChip(label, settings.keymapPreset == id, { model.setKeymapPreset(id) })
        }
    }
    Muted("Shortcuts are listed for reference. This version cannot change single keys.")
    model.keymap.forEach { (context, actions) ->
        SectionHeader(context.label)
        actions.forEach { Binding(it) }
    }
}

@Composable
private fun Binding(action: KeyAction) {
    Row(
        // Read as one sentence with the keys in words; the symbols in the label are often skipped.
        Modifier.fillMaxWidth().padding(horizontal = Dimens.SpaceMd).semantics(mergeDescendants = true) {
            contentDescription = "${action.title}: ${action.shortcut.spoken()}"
        },
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
    ) {
        Text(action.title, Modifier.weight(1f))
        Text(action.shortcut.label(), style = LocalCodeStyle.current)
    }
}

/** The specification lists the section and marks host accounts as later; it says so instead of being blank. */
const val INTEGRATIONS_NOTE =
    "Accounts on Git hosts are not available in this version. Remotes on any host work through Git itself: " +
        "see Remotes and credentials."

@Composable
private fun About() {
    val desktop = LocalDesktop.current
    Text("Keel ${SettingsModel.version}")
    Text("License: ${SettingsModel.LICENSE}")
    LinkButton("Documentation", { desktop.browse(SettingsModel.DOCS_URL) })
}
