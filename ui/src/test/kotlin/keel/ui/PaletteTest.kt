package keel.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import keel.core.Availability
import keel.core.Command
import keel.core.KeyAction
import keel.core.PaletteModel
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class PaletteTest {
    private val ran = mutableListOf<String>()

    private fun command(
        title: String,
        action: KeyAction? = null,
        availability: Availability = Availability.Enabled,
    ) = Command(title.lowercase(), title, action = action, availability = { availability }) { ran += title }

    private fun model(vararg commands: Command) = PaletteModel({ commands.toList() })

    private fun row(title: String) = hasContentDescription(title, substring = true)

    @Test
    fun opensOnTheSearchFieldWithTheFirstResultHighlighted() =
        runComposeUiTest {
            val keys = KeyDispatcher()
            setKeelContent(keys) { PaletteDialog(model(command("Fetch", KeyAction.Fetch), command("Push")), {}) }

            onNode(hasSetTextAction()).assertIsFocused()
            onNode(row("Fetch")).assertIsSelected()
            onNodeWithText(KeyAction.Fetch.shortcut.label()).assertExists()
            onNodeWithText(PALETTE_FOOTER).assertExists()
            assertEquals(1, keys.modals)
        }

    @Test
    fun runsTheClickedCommandAndCloses() =
        runComposeUiTest {
            var closed = 0
            setKeelContent { PaletteDialog(model(command("Fetch"), command("Push")), { closed++ }) }

            onNode(row("Push")).performClick()

            assertEquals(listOf("Push"), ran)
            assertEquals(1, closed)
        }

    @Test
    fun arrowKeysMoveTheHighlightAndEnterRunsIt() =
        runComposeUiTest {
            var closed = 0
            val palette = model(command("Fetch"), command("Push"))
            setKeelContent { PaletteDialog(palette, { closed++ }) }
            val field = onNode(hasSetTextAction())

            field.performKeyInput { pressKey(Key.DirectionDown) }
            onNode(row("Push")).assertIsSelected()
            field.performKeyInput { pressKey(Key.DirectionDown) }
            onNode(row("Fetch")).assertIsSelected()
            field.performKeyInput { pressKey(Key.DirectionUp) }
            field.performKeyInput { pressKey(Key.Enter) }

            assertEquals(listOf("Push"), ran)
            assertEquals(1, closed)
        }

    @Test
    fun saysWhenNothingMatchesAndKeepsTheQuery() =
        runComposeUiTest {
            val palette = model(command("Fetch"))
            setKeelContent { PaletteDialog(palette, {}) }

            onNode(hasSetTextAction()).performTextInput("zzz")

            awaitText("$PALETTE_NO_MATCHES for \"zzz\"")
            assertEquals("zzz", palette.query.value)
        }

    @Test
    fun anUnavailableCommandIsListedWithItsReasonAndKeepsThePaletteOpen() =
        runComposeUiTest {
            var closed = 0
            val reason = "Nothing is staged."
            setKeelContent {
                PaletteDialog(model(command("Commit", availability = Availability.disabled(reason))), { closed++ })
            }
            onNodeWithText(reason).assertExists()

            onNode(row("Commit")).performClick()

            awaitText("Warning: Not available")
            assertEquals(emptyList(), ran)
            assertEquals(0, closed)
        }
}
