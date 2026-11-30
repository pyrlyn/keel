package keel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import keel.core.KeyAction
import keel.core.KeyContext
import keel.core.Keymap
import keel.core.Keys
import keel.core.Platform
import keel.core.Shortcut

private val KEY_NAMES: Map<Key, String> =
    mapOf(
        Key.A to "A",
        Key.B to "B",
        Key.C to "C",
        Key.D to "D",
        Key.E to "E",
        Key.F to "F",
        Key.G to "G",
        Key.H to "H",
        Key.I to "I",
        Key.J to "J",
        Key.K to "K",
        Key.L to "L",
        Key.M to "M",
        Key.N to "N",
        Key.O to "O",
        Key.P to "P",
        Key.Q to "Q",
        Key.R to "R",
        Key.S to "S",
        Key.T to "T",
        Key.U to "U",
        Key.V to "V",
        Key.W to "W",
        Key.X to "X",
        Key.Y to "Y",
        Key.Z to "Z",
        Key.Zero to "0",
        Key.One to "1",
        Key.Two to "2",
        Key.Three to "3",
        Key.Four to "4",
        Key.Five to "5",
        Key.Six to "6",
        Key.Seven to "7",
        Key.Eight to "8",
        Key.Nine to "9",
        Key.Enter to Keys.ENTER,
        Key.NumPadEnter to Keys.ENTER,
        Key.Escape to Keys.ESCAPE,
        // The key labelled "delete" on a Mac keyboard is Backspace; both start a delete flow.
        Key.Delete to Keys.DELETE,
        Key.Backspace to Keys.DELETE,
        Key.DirectionUp to Keys.UP,
        Key.DirectionDown to Keys.DOWN,
        Key.DirectionLeft to Keys.LEFT,
        Key.DirectionRight to Keys.RIGHT,
        Key.Tab to Keys.TAB,
        Key.LeftBracket to "[",
        Key.RightBracket to "]",
        Key.Slash to "/",
        Key.Comma to ",",
    )

/** The Keel shortcut a key press stands for, or null for key releases and keys Keel does not bind. */
fun KeyEvent.toShortcut(platform: Platform = Platform.current): Shortcut? {
    if (type != KeyEventType.KeyDown) return null
    val name = KEY_NAMES[key] ?: return null
    val primary = if (platform == Platform.Mac) isMetaPressed else isCtrlPressed
    return Shortcut(name, primary = primary, shift = isShiftPressed, alt = isAltPressed)
}

/**
 * Routes key presses to whichever screens are on show.
 *
 * Screens register a handler for their [KeyContext] with [KeyHandler]; the most recently shown screen
 * is asked first. Bare keys are held back while a text field has focus, and everything is held back
 * while a dialog is open, because a dialog owns the keyboard.
 */
class KeyDispatcher(
    private val platform: Platform = Platform.current,
) {
    /** True while a text field has focus. */
    var typing by mutableStateOf(false)

    /** How many dialogs are open. */
    var modals by mutableIntStateOf(0)
    private val handlers = mutableListOf<Pair<KeyContext, (KeyAction) -> Boolean>>()

    fun dispatch(event: KeyEvent): Boolean = event.toShortcut(platform)?.let(::dispatch) ?: false

    fun dispatch(shortcut: Shortcut): Boolean {
        if (modals > 0) return false
        if (typing && !shortcut.worksWhileTyping) return false
        return handlers.asReversed().toList().any { (context, handler) ->
            Keymap.find(shortcut, context)?.let(handler) ?: false
        }
    }

    internal fun register(
        context: KeyContext,
        handler: (KeyAction) -> Boolean,
    ): () -> Unit {
        val entry = context to handler
        handlers += entry
        return { handlers -= entry }
    }
}

val LocalKeys = staticCompositionLocalOf { KeyDispatcher() }

/**
 * Handles the shortcuts of [context] for as long as the caller is on screen. [onAction] returns false
 * for an action it does not want (nothing selected, say), so the key can go on to another handler.
 */
@Composable
fun KeyHandler(
    context: KeyContext,
    onAction: (KeyAction) -> Boolean,
) {
    val keys = LocalKeys.current
    val current by rememberUpdatedState(onAction)
    DisposableEffect(keys, context) {
        val unregister = keys.register(context) { current(it) }
        onDispose { unregister() }
    }
}
