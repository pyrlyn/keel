package keel.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import keel.core.AppModel
import keel.core.Destination
import keel.core.GitSetting
import keel.core.KeyAction
import keel.core.Settings
import keel.core.SettingsModel
import keel.core.SettingsSection
import keel.core.Severity
import keel.core.ThemeMode
import keel.core.Workspace
import keel.git.ConfigScope
import keel.git.testing.TempRepo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class SettingsScreenTest {
    private val desktop = RecordingDesktop()

    /** [inRepository] false is Settings opened from the picker, with no workspace. */
    private fun ComposeUiTest.show(
        app: AppModel,
        repo: TempRepo,
        section: SettingsSection,
        inRepository: Boolean = true,
    ): SettingsModel {
        val workspace = if (inRepository) Workspace(repo.repository, app.context) else null
        val model = SettingsModel(app, workspace)
        model.show(section)
        setKeelContent {
            CompositionLocalProvider(LocalDesktop provides desktop) { SettingsScreen(model) }
        }
        return model
    }

    private fun TempRepo.config(
        scope: ConfigScope,
        setting: GitSetting,
    ): String? = runCatching { git("config", scope.flag, "--get", setting.key).trim() }.getOrNull()

    private fun name(
        setting: GitSetting,
        scope: ConfigScope,
    ) = "${setting.label} (${scope.label})"

    @Test
    fun theSidebarSwitchesSections() =
        appModelUiTest { app, repo ->
            val model = show(app, repo, SettingsSection.General)
            awaitText(CLONE_LOCATION)
            onNodeWithContentDescription("General settings").assertIsSelected()

            onNodeWithContentDescription("About settings").performClick()

            await { model.section.value == SettingsSection.About }
            awaitText("Keel ${SettingsModel.version}")
            onNodeWithText("Documentation").performClick()
            assertEquals(listOf(SettingsModel.DOCS_URL), desktop.browsed)
        }

    @Test
    fun aGlobalValueIsSavedToGlobalGitConfig() =
        appModelUiTest { app, repo ->
            show(app, repo, SettingsSection.Identity)
            val field = name(GitSetting.UserName, ConfigScope.Global)
            awaitText(field)
            awaitText("${Severity.Info.label}: ${ConfigScope.Local.label} is ${repo.repository.name}")
            onNodeWithContentDescription("Save $field").assertIsNotEnabled()

            onNodeWithText(field).performTextReplacement("New Name")
            onNodeWithContentDescription("Save $field").performClick()

            await { repo.config(ConfigScope.Global, GitSetting.UserName) == "New Name" }
            assertNull(repo.config(ConfigScope.Local, GitSetting.UserName))
        }

    @Test
    fun aRepositoryOverrideLeavesGlobalAloneAndCanBeInherited() =
        appModelUiTest { app, repo ->
            show(app, repo, SettingsSection.Identity)
            val field = name(GitSetting.UserEmail, ConfigScope.Local)
            awaitText("$field inherits the global value.")

            onNodeWithText(field).performTextReplacement("work@example.com")
            onNodeWithContentDescription("Save $field").performClick()
            awaitText("$field overrides the global value.")
            assertEquals("work@example.com", repo.config(ConfigScope.Local, GitSetting.UserEmail))
            assertEquals(TempRepo.USER_EMAIL, repo.config(ConfigScope.Global, GitSetting.UserEmail))

            onNodeWithContentDescription("Inherit global for ${GitSetting.UserEmail.label}").performClick()
            awaitText("$field inherits the global value.")
            assertNull(repo.config(ConfigScope.Local, GitSetting.UserEmail))
            assertEquals(TempRepo.USER_EMAIL, repo.config(ConfigScope.Global, GitSetting.UserEmail))
        }

    @Test
    fun anInvalidEmailIsReportedOnItsField() =
        appModelUiTest { app, repo ->
            show(app, repo, SettingsSection.Identity)
            val field = name(GitSetting.UserEmail, ConfigScope.Global)
            awaitText(field)

            onNodeWithText(field).performTextReplacement("not an email")
            onNodeWithContentDescription("Save $field").performClick()

            awaitText("Error: This does not look like an email address.")
            assertEquals(TempRepo.USER_EMAIL, repo.config(ConfigScope.Global, GitSetting.UserEmail))
        }

    @Test
    fun withoutARepositoryOnlyGlobalFieldsAreOffered() =
        appModelUiTest { app, repo ->
            val model = show(app, repo, SettingsSection.Identity, inRepository = false)

            awaitText(name(GitSetting.UserName, ConfigScope.Global))
            awaitText("${Severity.Info.label}: No repository is open")
            onNodeWithText(name(GitSetting.UserName, ConfigScope.Local)).assertDoesNotExist()

            runOnIdle { model.show(SettingsSection.Credentials) }
            awaitText("Manage remotes")
            onNodeWithText("Manage remotes").assertIsNotEnabled()
            awaitText(SettingsModel.GLOBAL_ONLY)
        }

    @Test
    fun aChoiceIsSetPerScopeAndInheritedExplicitly() =
        appModelUiTest { app, repo ->
            show(app, repo, SettingsSection.Signing)
            val setting = GitSetting.SigningFormat
            val global = name(setting, ConfigScope.Global)
            val local = name(setting, ConfigScope.Local)
            awaitText(global)
            onNodeWithContentDescription("$global: Not set").assertIsSelected()

            onNodeWithContentDescription("$global: SSH key").performClick()
            await { repo.config(ConfigScope.Global, setting) == "ssh" }
            onNodeWithContentDescription("$local: GPG key").performClick()
            await { repo.config(ConfigScope.Local, setting) == "openpgp" }
            awaitText("$local overrides the global value.")
            onNodeWithContentDescription("$global: SSH key").assertIsSelected()

            onNodeWithContentDescription("$local: Inherit global").performClick()
            awaitText("$local inherits the global value.")
            assertNull(repo.config(ConfigScope.Local, setting))
            assertEquals("ssh", repo.config(ConfigScope.Global, setting))
        }

    @Test
    fun appearanceChoicesAreSaved() =
        appModelUiTest { app, repo ->
            val model = show(app, repo, SettingsSection.Appearance)
            awaitText("Font size: ${Settings.DEFAULT_FONT_SIZE}")

            onNodeWithContentDescription("Theme: ${ThemeMode.Dark.label}").performClick()
            onNodeWithContentDescription("Increase font size").performClick()
            onNodeWithContentDescription("Side-by-side view").performClick()
            onNodeWithContentDescription("Decrease context lines").performScrollTo().performClick()

            awaitText("Font size: ${Settings.DEFAULT_FONT_SIZE + 1}")
            val settings = model.settings.value
            assertEquals(ThemeMode.Dark, settings.theme)
            assertTrue(settings.diff.split)
            assertEquals(Settings().diff.contextLines - 1, settings.diff.contextLines)
        }

    @Test
    fun aGitPathThatDoesNotRunIsRejectedOnItsField() =
        appModelUiTest { app, repo ->
            // The application probes Git when it starts; the picker does it on its first load.
            app.checkGit()
            val model = show(app, repo, SettingsSection.General)
            awaitText("Git: OK", substring = true)

            onNodeWithText("Git binary path").performTextReplacement("/no/such/git")
            onNodeWithContentDescription("Save Git binary path").performClick()

            awaitText("Error: ${SettingsModel.CANNOT_START}")
            assertNull(model.settings.value.gitPath)
        }

    @Test
    fun keelPreferencesAreSavedFromGeneral() =
        appModelUiTest { app, repo ->
            val model = show(app, repo, SettingsSection.General)
            desktop.folder = repo.sandbox
            awaitText(CLONE_LOCATION)

            onNodeWithText("Choose…").performClick()
            await { model.settings.value.cloneDirectory == repo.sandbox.toString() }
            onNodeWithText("Editor").performTextReplacement("code")
            onNodeWithContentDescription("Save Editor").performClick()
            onNodeWithContentDescription("Show tips on the welcome screen").performClick()

            await { model.settings.value.editor == "code" && !model.settings.value.showTips }
            assertEquals(listOf(CLONE_LOCATION), desktop.asked)
        }

    @Test
    fun keybindingsAreListedWithTheKeysInWords() =
        appModelUiTest { app, repo ->
            show(app, repo, SettingsSection.Keybindings)
            val action = KeyAction.OpenSettings

            awaitText("Keel default")
            onNodeWithContentDescription("${action.title}: ${action.shortcut.spoken()}").assertExists()
        }

    @Test
    fun integrationsSayThatHostAccountsAreNotAvailable() =
        appModelUiTest { app, repo ->
            show(app, repo, SettingsSection.Integrations)

            awaitText(INTEGRATIONS_NOTE)
        }

    @Test
    fun remotesAreReachedFromCredentials() =
        appModelUiTest { app, repo ->
            val model = show(app, repo, SettingsSection.Credentials)
            awaitText(name(GitSetting.CredentialHelper, ConfigScope.Global))

            onNodeWithText("Manage remotes").performClick()

            assertEquals(Destination.Remotes, model.workspace?.destination?.value)
        }

    private companion object {
        const val CLONE_LOCATION = "Default clone location"
    }
}
