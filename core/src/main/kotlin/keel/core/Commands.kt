package keel.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Whether a command can run now; a disabled one says why, so it can stay visible in the palette. */
data class Availability(
    val enabled: Boolean,
    val reason: String? = null,
) {
    companion object {
        val Enabled = Availability(true)

        fun disabled(reason: String) = Availability(false, reason)

        fun unless(
            blocked: Boolean,
            reason: String,
        ) = if (blocked) disabled(reason) else Enabled
    }
}

enum class CommandCategory(
    val label: String,
) {
    Commands("Commands"),
    Repositories("Repositories"),
    Branches("Branches"),
}

/**
 * Something the user can run from the palette, a menu or a shortcut.
 *
 * [context] is the short second line in the palette (the current branch, a path). [availability] is
 * asked each time the command is listed or run, never cached.
 */
class Command(
    val id: String,
    val title: String,
    val category: CommandCategory = CommandCategory.Commands,
    val action: KeyAction? = null,
    val context: () -> String? = { null },
    val availability: () -> Availability = { Availability.Enabled },
    val run: () -> Unit,
) {
    val shortcut: Shortcut? get() = action?.shortcut
}

/** A fuzzy match of a query inside some text. [positions] are the matched characters, for emphasis. */
data class FuzzyMatch(
    val score: Int,
    val positions: List<Int>,
)

/**
 * Subsequence matching in the style of editor palettes: every query character must appear in order,
 * and matches at word starts or in a row rank higher. Written here because no maintained JVM library
 * does this (see docs/RESEARCH.md).
 */
object Fuzzy {
    private const val MATCH = 16
    private const val CONSECUTIVE_BONUS = 12
    private const val WORD_START_BONUS = 10
    private const val GAP_PENALTY = 1
    private const val LEADING_GAP_LIMIT = 6
    private val SEPARATORS = setOf(' ', '-', '_', '/', '.', ':')

    fun match(
        query: String,
        text: String,
    ): FuzzyMatch? {
        val needle = query.trim().lowercase().filterNot { it == ' ' }
        if (needle.isEmpty()) return FuzzyMatch(0, emptyList())
        val positions = mutableListOf<Int>()
        var score = 0
        var from = 0
        for (char in needle) {
            val at = bestIndex(text, char, from, positions.lastOrNull()) ?: return null
            score += MATCH + bonus(text, at, positions.lastOrNull())
            score -= gap(at, positions.lastOrNull())
            positions += at
            from = at + 1
        }
        return FuzzyMatch(score, positions)
    }

    /** Prefers the character right after the previous match, then a word start, then the first one. */
    private fun bestIndex(
        text: String,
        char: Char,
        from: Int,
        previous: Int?,
    ): Int? {
        val candidates = (from until text.length).filter { text[it].lowercaseChar() == char }
        return candidates.firstOrNull { previous != null && it == previous + 1 }
            ?: candidates.firstOrNull { isWordStart(text, it) }
            ?: candidates.firstOrNull()
    }

    private fun bonus(
        text: String,
        at: Int,
        previous: Int?,
    ): Int =
        (if (previous != null && at == previous + 1) CONSECUTIVE_BONUS else 0) +
            (if (isWordStart(text, at)) WORD_START_BONUS else 0)

    private fun gap(
        at: Int,
        previous: Int?,
    ): Int = if (previous == null) minOf(at, LEADING_GAP_LIMIT) * GAP_PENALTY else (at - previous - 1) * GAP_PENALTY

    private fun isWordStart(
        text: String,
        at: Int,
    ): Boolean = at == 0 || text[at - 1] in SEPARATORS || (text[at].isUpperCase() && text[at - 1].isLowerCase())
}

/** One row of the palette. */
data class PaletteItem(
    val command: Command,
    val availability: Availability,
    val context: String?,
    val positions: List<Int>,
) {
    /** The second line: why the command cannot run, or else its context. */
    val subtitle: String? get() = availability.reason ?: context
}

sealed interface PaletteOutcome {
    /** The command ran; the palette closes. */
    data object Ran : PaletteOutcome

    /** The command cannot run now; the palette stays open and shows [reason]. */
    data class Unavailable(
        val reason: String,
    ) : PaletteOutcome

    data object NothingSelected : PaletteOutcome
}

/**
 * The command palette: a query, ranked results, and one highlighted row at all times.
 *
 * [commands] is asked on every query so results reflect the current repository state. [recent] holds
 * the ids of commands run lately, shown first while the query is empty.
 */
class PaletteModel(
    private val commands: () -> List<Command>,
    private val recent: () -> List<String> = { emptyList() },
    private val onRun: (String) -> Unit = {},
    /** The categories listed while the query is empty; the others need a query. */
    private val listed: Set<CommandCategory> = setOf(CommandCategory.Commands),
) {
    private val queryState = MutableStateFlow("")
    private val itemsState = MutableStateFlow<List<PaletteItem>>(emptyList())
    private val highlightState = MutableStateFlow(0)
    private val messageState = MutableStateFlow<String?>(null)
    val query: StateFlow<String> = queryState.asStateFlow()
    val items: StateFlow<List<PaletteItem>> = itemsState.asStateFlow()
    val highlight: StateFlow<Int> = highlightState.asStateFlow()

    /** Why the last invoked command could not run; cleared by the next keystroke. */
    val message: StateFlow<String?> = messageState.asStateFlow()

    /** Called when the palette opens: an empty query and fresh results. */
    fun reset() = setQuery("")

    fun setQuery(text: String) {
        queryState.value = text
        messageState.value = null
        itemsState.value = rank(text)
        highlightState.value = 0
    }

    /** Moves the highlight and wraps around, so arrow keys never reach a dead end. */
    fun move(delta: Int) {
        val size = itemsState.value.size
        if (size > 0) highlightState.value = Math.floorMod(highlightState.value + delta, size)
    }

    fun highlight(index: Int) {
        if (index in itemsState.value.indices) highlightState.value = index
    }

    fun invoke(): PaletteOutcome {
        val item = itemsState.value.getOrNull(highlightState.value) ?: return PaletteOutcome.NothingSelected
        // Asked again: the state may have changed while the palette was open.
        val availability = item.command.availability()
        if (!availability.enabled) {
            val reason = availability.reason ?: "This command is not available right now."
            messageState.value = reason
            return PaletteOutcome.Unavailable(reason)
        }
        onRun(item.command.id)
        item.command.run()
        return PaletteOutcome.Ran
    }

    private fun rank(text: String): List<PaletteItem> {
        val all = commands()
        if (text.isBlank()) return defaults(all).map { item(it, emptyList()) }
        return all
            .mapNotNull { command -> Fuzzy.match(text, command.title)?.let { command to it } }
            .sortedWith(compareByDescending<Pair<Command, FuzzyMatch>> { it.second.score }.thenBy { it.first.title })
            .take(MAX_RESULTS)
            .map { (command, match) -> item(command, match.positions) }
    }

    /** Recently run commands first, then the rest of the [listed] categories. */
    private fun defaults(all: List<Command>): List<Command> {
        val byId = all.associateBy { it.id }
        val recents = recent().mapNotNull { byId[it] }
        val rest = all.filter { it.category in listed && it !in recents }
        return (recents + rest).take(MAX_RESULTS)
    }

    private fun item(
        command: Command,
        positions: List<Int>,
    ) = PaletteItem(command, command.availability(), command.context(), positions)

    companion object {
        const val MAX_RESULTS = 50
        const val MAX_RECENT_COMMANDS = 8
    }
}
