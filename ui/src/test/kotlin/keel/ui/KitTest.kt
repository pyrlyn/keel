package keel.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import keel.core.KeyAction
import keel.core.ThemeMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

@OptIn(ExperimentalTestApi::class)
class KitTest {
    @Test
    fun destructiveConfirmationStartsOnCancel() =
        runComposeUiTest {
            var confirmed = 0
            setContent {
                KeelTheme {
                    ConfirmDialog("Discard changes?", "This cannot be undone.", "Discard", { confirmed++ }, {})
                }
            }
            onNodeWithText("Cancel").assertIsFocused()
            onNodeWithText("Discard").performClick()
            assertEquals(1, confirmed)
        }

    @Test
    fun textOutsideASurfaceTakesTheTextColourOfTheTheme() =
        runComposeUiTest {
            val modes = listOf(ThemeMode.Light, ThemeMode.Dark)
            val defaults = mutableMapOf<ThemeMode, Color>()
            val tokens = mutableMapOf<ThemeMode, Color>()
            setContent {
                modes.forEach { mode ->
                    KeelTheme(mode) {
                        defaults[mode] = LocalContentColor.current
                        tokens[mode] = keelColors.text
                    }
                }
            }
            waitForIdle()

            modes.forEach { assertEquals(tokens.getValue(it), defaults.getValue(it), "$it") }
            assertNotEquals(defaults.getValue(ThemeMode.Light), defaults.getValue(ThemeMode.Dark))
        }

    @Test
    fun aButtonWithAShortcutIsNamedByItsLabelAndItsKeysInWords() =
        runComposeUiTest {
            val action = KeyAction.CloneRepository
            setContent { KeelTheme { PrimaryButton(action.title, {}, shortcut = action.shortcut) } }

            onNodeWithContentDescription("${action.title}: ${action.shortcut.spoken()}").assertExists()
            onNodeWithText(action.title).assertExists()
        }
}
