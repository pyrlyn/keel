package keel.git

import keel.git.testing.TempRepo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfigTest {
    @Test
    fun readsWritesAndUnsetsPerScope() =
        repoTest {
            assertEquals(TempRepo.USER_NAME, repository.configValue("user.name"))
            assertEquals(TempRepo.USER_NAME, repository.configValue("user.name", ConfigScope.Global))
            assertNull(repository.configValue("user.name", ConfigScope.Local))
            assertNull(repository.configValue("keel.missing"))

            repository.setConfig("user.name", "Local Name", ConfigScope.Local)
            assertEquals("Local Name", repository.configValue("user.name"))
            assertEquals("Local Name", repository.configValue("user.name", ConfigScope.Local))
            assertEquals(TempRepo.USER_NAME, repository.configValue("user.name", ConfigScope.Global))
            assertEquals(Identity("Local Name", TempRepo.USER_EMAIL), repository.identity())

            repository.unsetConfig("user.name", ConfigScope.Local)
            assertEquals(TempRepo.USER_NAME, repository.configValue("user.name"))
            // Unsetting what is not set is the state being asked for, not an error.
            repository.unsetConfig("user.name", ConfigScope.Local)
        }

    @Test
    fun readsAndWritesGlobalSettingsWithoutARepository() =
        repoTest {
            assertEquals(Identity(TempRepo.USER_NAME, TempRepo.USER_EMAIL), git.globalIdentity())

            git.setConfig(null, "user.email", "new@example.com", ConfigScope.Global)
            assertEquals("new@example.com", git.configValue(null, "user.email", ConfigScope.Global))

            git.unsetConfig(null, "user.email", ConfigScope.Global)
            assertEquals(Identity(TempRepo.USER_NAME, null), git.globalIdentity())
            assertFalse(git.globalIdentity().complete)
        }

    @Test
    fun keepsValuesWithSpacesAndEmptyValues() =
        repoTest {
            repository.setConfig("keel.sample", "two words  ", ConfigScope.Local)
            assertEquals("two words  ", repository.configValue("keel.sample"))
            repository.setConfig("keel.sample", "", ConfigScope.Local)
            assertEquals("", repository.configValue("keel.sample"))
        }

    @Test
    fun checksEmailShape() {
        assertTrue(isPlausibleEmail("ada@example.com"))
        assertTrue(isPlausibleEmail("  12345+ada@users.noreply.example.com "))
        assertFalse(isPlausibleEmail("ada"))
        assertFalse(isPlausibleEmail("ada@"))
        assertFalse(isPlausibleEmail("ada lovelace@example.com"))
        assertFalse(isPlausibleEmail("a@b@c"))
    }

    @Test
    fun scopesCarryTheirFlags() {
        assertEquals(listOf("--global", "--local"), ConfigScope.entries.map { it.flag })
    }
}
