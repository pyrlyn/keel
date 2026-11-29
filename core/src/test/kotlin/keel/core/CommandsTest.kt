package keel.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CommandsTest {
    private val ran = mutableListOf<String>()
    private var staged = false

    private fun command(
        title: String,
        category: CommandCategory = CommandCategory.Commands,
        availability: () -> Availability = { Availability.Enabled },
    ) = Command(title, title, category, context = { "main" }, availability = availability) { ran += title }

    private val all =
        listOf(
            command("Create branch"),
            command("Commit") { Availability.unless(!staged, "Nothing is staged.") },
            command("Fetch"),
            command("Open keel", CommandCategory.Repositories),
            command("Switch to feature/login", CommandCategory.Branches),
        )

    @Test
    fun fuzzyMatchesASubsequenceAndPrefersWordStarts() {
        assertNull(Fuzzy.match("xyz", "Create branch"))
        assertEquals(listOf(0, 7), Fuzzy.match("cb", "Create branch")?.positions)
        assertEquals(listOf(0, 7), Fuzzy.match("C B", "Create branch")?.positions)
        val wordStarts = assertNotNull(Fuzzy.match("cb", "Create branch"))
        val buried = assertNotNull(Fuzzy.match("cb", "xxcxxb"))
        assertTrue(wordStarts.score > buried.score)
        assertEquals(FuzzyMatch(0, emptyList()), Fuzzy.match("  ", "anything"))
    }

    @Test
    fun anEmptyQueryListsRecentCommandsFirstAndLeavesOutRepositoriesAndBranches() {
        val model = PaletteModel({ all }, recent = { listOf("Fetch", "Gone") })
        model.reset()

        assertEquals(listOf("Fetch", "Create branch", "Commit"), model.items.value.map { it.command.title })
        assertEquals(0, model.highlight.value)
    }

    @Test
    fun aQueryRanksAcrossEveryCategory() {
        val model = PaletteModel({ all })

        model.setQuery("feat")
        assertEquals(listOf("Switch to feature/login"), model.items.value.map { it.command.title })

        model.setQuery("keel")
        assertEquals(listOf("Open keel"), model.items.value.map { it.command.title })

        model.setQuery("zzz")
        assertTrue(model.items.value.isEmpty())
        assertEquals(PaletteOutcome.NothingSelected, model.invoke())
        assertEquals("zzz", model.query.value)
    }

    @Test
    fun theHighlightWrapsAroundInBothDirections() {
        val model = PaletteModel({ all })
        model.reset()

        model.move(-1)
        assertEquals(2, model.highlight.value)
        model.move(1)
        assertEquals(0, model.highlight.value)
        model.highlight(1)
        assertEquals(1, model.highlight.value)
        model.highlight(99)
        assertEquals(1, model.highlight.value)
    }

    @Test
    fun enterRunsTheHighlightedCommandAndRemembersIt() {
        val remembered = mutableListOf<String>()
        val model = PaletteModel({ all }, onRun = { remembered += it })
        model.setQuery("fetch")

        assertEquals(PaletteOutcome.Ran, model.invoke())

        assertEquals(listOf("Fetch"), ran)
        assertEquals(listOf("Fetch"), remembered)
    }

    @Test
    fun anUnavailableCommandStaysListedWithItsReasonAndDoesNotRun() {
        val model = PaletteModel({ all })
        model.setQuery("commit")
        val item = model.items.value.first()
        assertEquals("Nothing is staged.", item.subtitle)

        assertEquals(PaletteOutcome.Unavailable("Nothing is staged."), model.invoke())
        assertEquals("Nothing is staged.", model.message.value)
        assertTrue(ran.isEmpty())

        model.setQuery("commi")
        assertNull(model.message.value)

        // Asked again at run time: the state may have changed while the palette was open.
        staged = true
        assertEquals(PaletteOutcome.Ran, model.invoke())
        assertEquals(listOf("Commit"), ran)
    }

    @Test
    fun anAvailableCommandShowsItsContext() {
        val model = PaletteModel({ all })
        model.setQuery("create")
        assertEquals(
            "main",
            model.items.value
                .single()
                .subtitle,
        )
    }

    @Test
    fun theBranchSwitcherListsBranchesWithoutAQuery() {
        val model = PaletteModel({ all }, listed = setOf(CommandCategory.Branches))
        model.reset()
        assertEquals(listOf("Switch to feature/login"), model.items.value.map { it.command.title })
    }
}
