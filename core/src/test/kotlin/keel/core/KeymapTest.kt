package keel.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KeymapTest {
    @Test
    fun noTwoActionsOfOneContextShareAShortcut() {
        KeyContext.entries.forEach { context ->
            val clashes = Keymap.bindings(context).groupBy { it.shortcut }.filterValues { it.size > 1 }
            assertTrue(clashes.isEmpty(), "$context: $clashes")
        }
    }

    @Test
    fun thePaletteDoesNotFightTheRepositoryPin() {
        assertNotEquals(KeyAction.PinRepository.shortcut, KeyAction.CommandPalette.shortcut)
        assertNull(Keymap.find(KeyAction.PinRepository.shortcut, KeyContext.Global))
    }

    @Test
    fun aShortcutMeansDifferentThingsInDifferentContexts() {
        val newThing = Shortcut("N", primary = true)
        assertEquals(KeyAction.CreateRepository, Keymap.find(newThing, KeyContext.Picker))
        assertEquals(KeyAction.CreateBranchAlt, Keymap.find(newThing, KeyContext.Branches))
        assertEquals(KeyAction.CreateTagAlt, Keymap.find(newThing, KeyContext.Tags))
        assertNull(Keymap.find(newThing, KeyContext.Changes))
    }

    @Test
    fun bareKeysBelongToTheTextFieldWhileTyping() {
        assertFalse(KeyAction.Stage.shortcut.worksWhileTyping)
        assertFalse(KeyAction.OpenSelectedRepository.shortcut.worksWhileTyping)
        assertFalse(KeyAction.DeleteBranch.shortcut.worksWhileTyping)
        assertTrue(KeyAction.Commit.shortcut.worksWhileTyping)
        assertTrue(KeyAction.NextBlameGroup.shortcut.worksWhileTyping)
        assertTrue(KeyAction.Dismiss.shortcut.worksWhileTyping)
    }

    @Test
    fun everyDestructiveLookingDefaultNeedsMoreThanEnter() {
        val enter = Shortcut(Keys.ENTER)
        val onEnter = KeyAction.entries.filter { it.shortcut == enter }.map { it.title.lowercase() }
        assertTrue(onEnter.none { "delete" in it || "drop" in it || "discard" in it || "reset" in it }, "$onEnter")
    }

    @Test
    fun labelsFollowThePlatformAndCanBeSpoken() {
        val push = KeyAction.Push.shortcut
        assertEquals("⇧⌘P", push.label(Platform.Mac))
        assertEquals("Ctrl+Shift+P", push.label(Platform.Linux))
        assertEquals("Command Shift P", push.spoken(Platform.Mac))
        assertEquals("Ctrl Shift P", push.spoken(Platform.Windows))
        assertEquals("⌥↓", KeyAction.NextBlameGroup.shortcut.label(Platform.Mac))
    }

    @Test
    fun theOnlyPresetIsTheDefault() {
        assertEquals(setOf(Keymap.DEFAULT_PRESET), Keymap.presets.keys)
        assertEquals(Keymap.DEFAULT_PRESET, Settings().keymapPreset)
    }
}
