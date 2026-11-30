package keel.core

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StoresTest {
    private fun paths(): AppPaths {
        val dir = Files.createTempDirectory("keel-stores-")
        dir.toFile().deleteOnExit()
        return AppPaths(dir.resolve("config"), dir.resolve("state"))
    }

    @Test
    fun settingsSurviveARestart() {
        val paths = paths()
        settingsStore(paths).update { it.copy(theme = ThemeMode.Dark, fontSize = 16, gitPath = "/opt/git") }

        val reloaded = settingsStore(paths).current

        assertEquals(Settings(theme = ThemeMode.Dark, fontSize = 16, gitPath = "/opt/git"), reloaded)
        assertEquals(listOf("settings.json"), paths.config.listDirectoryEntries().map { it.fileName.toString() })
    }

    @Test
    fun aCorruptFileFallsBackToDefaultsWithAWarning() {
        val paths = paths()
        Files.createDirectories(paths.config)
        paths.settings.writeText("{ not json")
        val warnings = mutableListOf<String>()

        val store = settingsStore(paths) { warnings += it }

        assertEquals(Settings(), store.current)
        assertTrue(warnings.single().startsWith("settings.json could not be read"))
    }

    @Test
    fun keysFromANewerVersionAreIgnored() {
        val paths = paths()
        Files.createDirectories(paths.config)
        paths.settings.writeText("""{"fontSize": 15, "somethingNew": true}""")

        assertEquals(15, settingsStore(paths).current.fontSize)
    }

    @Test
    fun anUnwritableLocationWarnsInsteadOfThrowing() {
        val blocker = Files.createTempFile("keel-blocker-", "")
        blocker.toFile().deleteOnExit()
        val warnings = mutableListOf<String>()
        // A file where the directory should be: creating the directory fails.
        val store = settingsStore(AppPaths(blocker.resolve("config"), blocker.resolve("state"))) { warnings += it }

        store.update { it.copy(fontSize = 18) }

        assertEquals(18, store.current.fontSize)
        assertTrue(warnings.single().startsWith("settings.json could not be saved"))
    }

    @Test
    fun recentsAreOrderedByLastOpenedAndKeepTheirPin() {
        var clock = 0L
        val recents = RecentsStore(paths(), now = { ++clock })
        recents.touch("/a")
        recents.touch("/b")
        recents.setPinned("/a", true)

        recents.touch("/a")

        assertEquals(listOf("/a", "/b"), recents.value.value.map { it.path })
        assertTrue(
            recents.value.value
                .first()
                .pinned,
        )
        assertEquals(
            "a",
            recents.value.value
                .first()
                .name,
        )
    }

    @Test
    fun forgettingARepositoryOnlyRemovesTheEntry() {
        val paths = paths()
        val folder = Files.createTempDirectory("keel-repo-")
        folder.toFile().deleteOnExit()
        val recents = RecentsStore(paths)
        recents.touch(folder.toString())

        recents.remove(folder.toString())

        assertTrue(recents.value.value.isEmpty())
        assertTrue(folder.exists())
    }

    @Test
    fun relocatingKeepsThePinAndDropsADuplicate() {
        var clock = 0L
        val recents = RecentsStore(paths(), now = { ++clock })
        recents.touch("/old")
        recents.setPinned("/old", true)
        recents.touch("/new")

        recents.relocate("/old", "/new")

        assertEquals(listOf(RecentRepository("/new", pinned = true, lastOpened = 1)), recents.value.value)
    }

    @Test
    fun draftsAreKeptPerRepositoryAndABlankOneIsDropped() {
        val paths = paths()
        val drafts = DraftStore(paths)
        drafts.set("/a", Draft("Subject", "Body"))
        drafts.set("/b", Draft("Other"))

        assertEquals(Draft("Subject", "Body"), DraftStore(paths).get("/a"))
        assertEquals(Draft(), drafts.get("/missing"))

        drafts.set("/a", Draft("  ", ""))
        assertEquals(Draft(), DraftStore(paths).get("/a"))
        assertFalse(paths.drafts.readText().contains("Subject"))
    }

    @Test
    fun nothingIsLeftBehindBesideTheSavedFile() {
        val paths = paths()
        sessionStore(paths).update { it.copy(firstRunDone = true) }

        assertEquals(listOf<Path>(paths.session), paths.state.listDirectoryEntries())
        assertTrue(sessionStore(paths).current.firstRunDone)
    }
}
