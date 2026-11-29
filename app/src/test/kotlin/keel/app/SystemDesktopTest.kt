package keel.app

import keel.core.Platform
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SystemDesktopTest {
    @Test
    fun anEditorSettingIsAProgramWithArguments() {
        assertEquals(listOf("code", "--wait"), EditorCommand.parse("  code   --wait ") { false })
    }

    @Test
    fun anEditorSettingThatIsAnExistingFileKeepsItsSpaces() {
        val program = "/Applications/Sublime Text.app/Contents/SharedSupport/bin/subl"
        assertEquals(listOf(program), EditorCommand.parse(program) { it == program })
    }

    @Test
    fun anEmptyEditorSettingMeansTheSystemDefault() {
        assertEquals(emptyList(), EditorCommand.parse("   "))
    }

    @Test
    fun onlyWebAddressesReachTheBrowser() {
        assertNotNull(webUri("https://example.com/owner/repo/commit/abc"))
        assertNotNull(webUri("HTTP://example.com"))
        assertNull(webUri("file:///etc/passwd"))
        assertNull(webUri("javascript:alert(1)"))
        assertNull(webUri("ssh://git@example.com/repo.git"))
        assertNull(webUri("https:///no-host"))
        assertNull(webUri("not a url"))
    }

    @Test
    fun aRefusedAddressIsReportedAndNothingIsOpened() {
        val warnings = mutableListOf<String>()
        val desktop = SystemDesktop(Platform.Linux) { title, _ -> warnings += title }

        desktop.browse("file:///etc/passwd")

        assertEquals(1, warnings.size)
    }

    @Test
    fun aMissingEditorIsReportedInsteadOfThrown() {
        val warnings = mutableListOf<String>()
        val desktop = SystemDesktop(Platform.Linux) { title, _ -> warnings += title }

        desktop.open(Path.of("a.txt"), "/nonexistent/keel-test-editor --flag")

        assertTrue(warnings.single().contains("keel-test-editor"))
    }
}
