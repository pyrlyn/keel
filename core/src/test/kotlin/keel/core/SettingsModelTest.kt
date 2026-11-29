package keel.core

import keel.core.testing.REPOSITORY_TEST_TIMEOUT
import keel.core.testing.testApp
import keel.core.testing.testContext
import keel.git.ConfigScope
import keel.git.testing.TempRepo
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingsModelTest {
    /** [inRepository] false is Settings opened from the picker, with no workspace. */
    private fun settingsTest(
        inRepository: Boolean = true,
        block: suspend TestScope.(model: SettingsModel, repo: TempRepo) -> Unit,
    ) = runTest(timeout = REPOSITORY_TEST_TIMEOUT) {
        TempRepo.create().use { repo ->
            val app = testApp(backgroundScope, repo)
            val workspace = if (inRepository) Workspace(repo.repository, app.context, backgroundScope) else null
            block(SettingsModel(app, workspace), repo)
        }
    }

    private fun TempRepo.config(
        scope: String,
        key: String,
    ): String? = runCatching { git("config", scope, "--get", key).trim() }.getOrNull()

    private fun SettingsModel.values(): GitValues = assertIs<Loadable.Ready<GitValues>>(git.value).value

    @Test
    fun appearanceIsSavedAndFontSizeStaysInRange() =
        settingsTest { model, repo ->
            model.setTheme(ThemeMode.Dark)
            model.setFontSize(Settings.MAX_FONT_SIZE + 10)
            assertEquals(Settings.MAX_FONT_SIZE, model.settings.value.fontSize)
            model.setFontSize(Settings.MIN_FONT_SIZE - 1)
            assertEquals(Settings.MIN_FONT_SIZE, model.settings.value.fontSize)
            model.setFontSize(16)

            val reopened = testContext(backgroundScope, repo).settings.current
            assertEquals(ThemeMode.Dark, reopened.theme)
            assertEquals(16, reopened.fontSize)
        }

    @Test
    fun diffDefaultsAreSavedAndContextLinesStayInRange() =
        settingsTest { model, _ ->
            model.setDiff { it.copy(split = true, wordDiff = false, contextLines = 999) }

            val diff = model.settings.value.diff
            assertTrue(diff.split)
            assertFalse(diff.wordDiff)
            assertEquals(SettingsModel.MAX_CONTEXT_LINES, diff.contextLines)

            model.setDiff { it.copy(contextLines = -4) }
            assertEquals(SettingsModel.MIN_CONTEXT_LINES, model.settings.value.diff.contextLines)
        }

    @Test
    fun blankPreferencesAreStoredAsUnset() =
        settingsTest { model, _ ->
            model.setEditor(" code ")
            model.setCloneDirectory("/tmp/clones")
            model.setShowTips(false)
            assertEquals("code", model.settings.value.editor)
            assertEquals("/tmp/clones", model.settings.value.cloneDirectory)
            assertFalse(model.settings.value.showTips)

            model.setEditor("  ")
            model.setCloneDirectory(null)
            assertNull(model.settings.value.editor)
            assertNull(model.settings.value.cloneDirectory)
        }

    @Test
    fun onlyKnownKeymapPresetsCanBeChosen() =
        settingsTest { model, _ ->
            model.setKeymapPreset("no such preset")
            assertEquals(Keymap.DEFAULT_PRESET, model.settings.value.keymapPreset)
            model.setKeymapPreset(Keymap.DEFAULT_PRESET)
            assertEquals(Keymap.DEFAULT_PRESET, model.settings.value.keymapPreset)
        }

    @Test
    fun loadReadsBothScopes() =
        settingsTest { model, repo ->
            repo.git("config", "--local", "user.name", "Local Name")
            assertIs<Loadable.Loading>(model.git.value)

            model.load().join()

            val values = model.values()
            assertEquals(TempRepo.USER_NAME, values.value(GitSetting.UserName, ConfigScope.Global))
            assertEquals("Local Name", values.value(GitSetting.UserName, ConfigScope.Local))
            assertNull(values.value(GitSetting.UserEmail, ConfigScope.Local))
            assertNull(values.value(GitSetting.PullMode, ConfigScope.Global))
        }

    @Test
    fun aLocalOverrideLeavesTheGlobalValueAloneAndCanBeInherited() =
        settingsTest { model, repo ->
            model.setGit(GitSetting.UserEmail, ConfigScope.Local, " work@example.com ").join()

            assertEquals("work@example.com", repo.config("--local", "user.email"))
            assertEquals(TempRepo.USER_EMAIL, repo.config("--global", "user.email"))
            assertEquals("work@example.com", model.values().value(GitSetting.UserEmail, ConfigScope.Local))
            assertEquals(emptyMap(), model.errors.value)

            model.inherit(GitSetting.UserEmail).join()

            assertNull(repo.config("--local", "user.email"))
            assertNull(model.values().value(GitSetting.UserEmail, ConfigScope.Local))
            assertEquals(TempRepo.USER_EMAIL, repo.config("--global", "user.email"))
        }

    @Test
    fun aGlobalValueIsWrittenGloballyAndABlankOneRemovesIt() =
        settingsTest { model, repo ->
            model.setGit(GitSetting.PullMode, ConfigScope.Global, "true").join()
            assertEquals("true", repo.config("--global", "pull.rebase"))
            assertNull(repo.config("--local", "pull.rebase"))

            model.setGit(GitSetting.PullMode, ConfigScope.Global, "").join()
            assertNull(repo.config("--global", "pull.rebase"))
            assertEquals(emptyMap(), model.errors.value)
        }

    @Test
    fun anInvalidValueIsAFieldErrorAndIsNotWritten() =
        settingsTest { model, repo ->
            val email = SettingsModel.fieldId(GitSetting.UserEmail, ConfigScope.Global)
            model.setGit(GitSetting.UserEmail, ConfigScope.Global, "not an email").join()
            assertNotNull(model.errors.value[email])
            assertEquals(TempRepo.USER_EMAIL, repo.config("--global", "user.email"))

            model.setGit(GitSetting.SignCommits, ConfigScope.Global, "maybe").join()
            assertNotNull(model.errors.value[SettingsModel.fieldId(GitSetting.SignCommits, ConfigScope.Global)])
            model.setGit(GitSetting.DefaultBranch, ConfigScope.Global, "my branch").join()
            assertNotNull(model.errors.value[SettingsModel.fieldId(GitSetting.DefaultBranch, ConfigScope.Global)])

            model.setGit(GitSetting.UserEmail, ConfigScope.Global, "fixed@example.com").join()
            assertNull(model.errors.value[email])
            assertEquals("fixed@example.com", repo.config("--global", "user.email"))
        }

    @Test
    fun signingSettingsGoToGitConfig() =
        settingsTest { model, repo ->
            model.setGit(GitSetting.SignCommits, ConfigScope.Global, "true").join()
            model.setGit(GitSetting.SigningFormat, ConfigScope.Global, "ssh").join()
            model.setGit(GitSetting.SigningKey, ConfigScope.Local, "~/.ssh/id_ed25519.pub").join()

            assertEquals("true", repo.config("--global", "commit.gpgsign"))
            assertEquals("ssh", repo.config("--global", "gpg.format"))
            assertEquals("~/.ssh/id_ed25519.pub", repo.config("--local", "user.signingkey"))
            assertNull(repo.config("--global", "user.signingkey"))
        }

    @Test
    fun machineWideSettingsHaveNoRepositoryValue() =
        settingsTest { model, repo ->
            model.setGit(GitSetting.DefaultBranch, ConfigScope.Local, "trunk").join()

            assertEquals(
                SettingsModel.GLOBAL_ONLY,
                model.errors.value[SettingsModel.fieldId(GitSetting.DefaultBranch, ConfigScope.Local)],
            )
            assertNull(repo.config("--local", "init.defaultBranch"))

            model.setGit(GitSetting.DefaultBranch, ConfigScope.Global, "trunk").join()
            assertEquals("trunk", repo.config("--global", "init.defaultBranch"))
        }

    @Test
    fun withoutARepositoryOnlyGlobalSettingsWork() =
        settingsTest(inRepository = false) { model, repo ->
            assertNull(model.repositoryName)
            assertEquals(Availability.disabled(SettingsModel.NO_REPOSITORY), model.localAvailability)

            model.load().join()
            assertNull(model.values().local)
            assertEquals(TempRepo.USER_NAME, model.values().value(GitSetting.UserName, ConfigScope.Global))

            model.setGit(GitSetting.UserName, ConfigScope.Local, "Local").join()
            assertEquals(
                SettingsModel.NO_REPOSITORY,
                model.errors.value[SettingsModel.fieldId(GitSetting.UserName, ConfigScope.Local)],
            )

            model.setGit(GitSetting.UserName, ConfigScope.Global, "Global Name").join()
            assertEquals("Global Name", repo.config("--global", "user.name"))
        }

    @Test
    fun inARepositoryLocalFieldsAreAvailable() =
        settingsTest { model, repo ->
            assertEquals(repo.root.fileName.toString(), model.repositoryName)
            assertEquals(Availability.Enabled, model.localAvailability)
        }

    @Test
    fun theGitPathIsSavedOnlyWhenItRunsAUsableGit() =
        settingsTest { model, _ ->
            model.setGitPath("/no/such/git").join()
            assertEquals(SettingsModel.CANNOT_START, model.errors.value[SettingsModel.GIT_PATH_FIELD])
            assertNull(model.settings.value.gitPath)

            model.setGitPath("/bin/echo").join()
            assertEquals(SettingsModel.NOT_GIT, model.errors.value[SettingsModel.GIT_PATH_FIELD])
            assertNull(model.settings.value.gitPath)

            model.setGitPath(" git ").join()
            assertNull(model.errors.value[SettingsModel.GIT_PATH_FIELD])
            assertEquals("git", model.settings.value.gitPath)
            assertIs<Loadable.Ready<*>>(model.gitCheck.value)
            assertFalse(model.probing.value)

            model.setGitPath("").join()
            assertNull(model.settings.value.gitPath)
        }

    @Test
    fun theKeymapViewerListsEveryContextThatHasShortcuts() =
        settingsTest { model, _ ->
            val keymap = model.keymap.toMap()
            assertTrue(KeyAction.OpenSettings in keymap.getValue(KeyContext.Global))
            assertTrue(KeyAction.PinRepository in keymap.getValue(KeyContext.Picker))
            assertEquals(KeyAction.entries.size, keymap.values.sumOf { it.size })
        }

    @Test
    fun sectionsSwitch() =
        settingsTest { model, _ ->
            assertEquals(SettingsSection.General, model.section.value)
            model.show(SettingsSection.Signing)
            assertEquals(SettingsSection.Signing, model.section.value)
        }
}
