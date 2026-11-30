package keel.core

/**
 * A key combination, independent of any UI toolkit.
 *
 * [primary] is Command on macOS and Control elsewhere. [key] is an upper-case letter, a digit, a symbol,
 * or one of the names in [Keys].
 */
data class Shortcut(
    val key: String,
    val primary: Boolean = false,
    val shift: Boolean = false,
    val alt: Boolean = false,
) {
    /**
     * False for bare keys (a letter, Enter, Delete), which belong to the text field while the user is
     * typing in one; combinations with Command, Control or Alt, and Escape, always reach Keel.
     */
    val worksWhileTyping: Boolean get() = primary || alt || key == Keys.ESCAPE

    /** Compact form for menus and buttons: "⌘⇧F" on macOS, "Ctrl+Shift+F" elsewhere. */
    fun label(platform: Platform = Platform.current): String =
        if (platform == Platform.Mac) {
            buildString {
                if (alt) append("⌥")
                if (shift) append("⇧")
                if (primary) append("⌘")
                append(MAC_SYMBOLS[key] ?: key)
            }
        } else {
            (modifierWords(platform) + key).joinToString("+")
        }

    /** Words a screen reader can say; the symbols in [label] are often skipped. */
    fun spoken(platform: Platform = Platform.current): String = (modifierWords(platform) + key).joinToString(" ")

    private fun modifierWords(platform: Platform): List<String> =
        listOfNotNull(
            (if (platform == Platform.Mac) "Command" else "Ctrl").takeIf { primary },
            (if (platform == Platform.Mac) "Option" else "Alt").takeIf { alt },
            "Shift".takeIf { shift },
        )

    private companion object {
        val MAC_SYMBOLS =
            mapOf(Keys.ENTER to "↩", Keys.ESCAPE to "⎋", Keys.DELETE to "⌫", Keys.UP to "↑", Keys.DOWN to "↓")
    }
}

object Keys {
    const val ENTER = "Enter"
    const val ESCAPE = "Escape"
    const val DELETE = "Delete"
    const val UP = "Up"
    const val DOWN = "Down"
    const val LEFT = "Left"
    const val RIGHT = "Right"
    const val TAB = "Tab"
}

/** Where a shortcut applies; the same key can mean different things on different screens. */
enum class KeyContext(
    val label: String,
) {
    Global("Everywhere"),
    Picker("Repository picker"),
    Changes("Changes"),
    Diff("Diff viewer"),
    Composer("Commit composer"),
    History("History"),
    Branches("Branches"),
    Resolver("Conflict resolver"),
    Blame("Blame"),
    Stash("Stash"),
    Tags("Tags"),
    Palette("Command palette"),
}

/**
 * Every keyboard shortcut Keel has, in one table, so the Settings viewer, the menus, the palette and the
 * key handlers cannot disagree. The bindings are the ones the design specifications propose.
 */
enum class KeyAction(
    val title: String,
    val context: KeyContext,
    val shortcut: Shortcut,
) {
    OpenRepository("Open repository", KeyContext.Global, Shortcut("O", primary = true)),
    CloneRepository("Clone repository", KeyContext.Global, Shortcut("O", primary = true, shift = true)),
    CreateRepository("Create repository", KeyContext.Picker, Shortcut("N", primary = true)),
    OpenSettings("Open Settings", KeyContext.Global, Shortcut(",", primary = true)),
    CommandPalette("Open command palette", KeyContext.Global, Shortcut("K", primary = true)),
    ActivityHistory("Show activity history", KeyContext.Global, Shortcut("A", primary = true, shift = true)),
    ShowChanges("Show Changes", KeyContext.Global, Shortcut("1", primary = true)),
    ShowHistory("Show History", KeyContext.Global, Shortcut("2", primary = true)),
    ShowBranches("Show Branches", KeyContext.Global, Shortcut("3", primary = true)),
    Refresh("Refresh status", KeyContext.Global, Shortcut("R", primary = true)),
    BranchSwitcher("Switch branch", KeyContext.Global, Shortcut("B", primary = true)),
    Fetch("Fetch", KeyContext.Global, Shortcut("F", primary = true, shift = true)),
    Pull("Pull", KeyContext.Global, Shortcut("L", primary = true, shift = true)),
    Push("Push", KeyContext.Global, Shortcut("P", primary = true, shift = true)),
    CreateStash("Create stash", KeyContext.Global, Shortcut("S", primary = true, shift = true)),
    Find("Search in the current view", KeyContext.Global, Shortcut("F", primary = true)),
    Dismiss("Dismiss the top notification or close a panel", KeyContext.Global, Shortcut(Keys.ESCAPE)),

    PinRepository("Pin or unpin repository", KeyContext.Picker, Shortcut("P", primary = true)),
    OpenSelectedRepository("Open the selected repository", KeyContext.Picker, Shortcut(Keys.ENTER)),
    NextRepository("Next repository", KeyContext.Picker, Shortcut(Keys.DOWN)),
    PreviousRepository("Previous repository", KeyContext.Picker, Shortcut(Keys.UP)),

    Stage("Stage selection", KeyContext.Changes, Shortcut("S")),
    Unstage("Unstage selection", KeyContext.Changes, Shortcut("U")),
    NextFile("Next file", KeyContext.Changes, Shortcut("J")),
    PreviousFile("Previous file", KeyContext.Changes, Shortcut("K")),

    NextHunk("Next hunk", KeyContext.Diff, Shortcut("]")),
    PreviousHunk("Previous hunk", KeyContext.Diff, Shortcut("[")),
    ToggleWhitespace("Toggle ignore whitespace", KeyContext.Diff, Shortcut("W")),
    ToggleSplit("Toggle unified or split view", KeyContext.Diff, Shortcut("D")),

    Commit("Commit", KeyContext.Composer, Shortcut(Keys.ENTER, primary = true)),
    Amend("Amend last commit", KeyContext.Composer, Shortcut(Keys.ENTER, primary = true, shift = true)),
    CollapseComposer("Collapse the composer", KeyContext.Composer, Shortcut(Keys.ESCAPE)),

    NextCommit("Next commit", KeyContext.History, Shortcut("J")),
    PreviousCommit("Previous commit", KeyContext.History, Shortcut("K")),
    NextCommitArrow("Next commit", KeyContext.History, Shortcut(Keys.DOWN)),
    PreviousCommitArrow("Previous commit", KeyContext.History, Shortcut(Keys.UP)),
    SearchHistory("Search commits", KeyContext.History, Shortcut("/")),
    CheckoutCommit("Check out commit", KeyContext.History, Shortcut("C")),
    BranchFromCommit("Create branch from commit", KeyContext.History, Shortcut("B")),
    RevertCommit("Revert commit", KeyContext.History, Shortcut("R")),
    CopyHash("Copy commit hash", KeyContext.History, Shortcut("C", primary = true)),

    CreateBranch("Create branch", KeyContext.Branches, Shortcut("C")),
    CreateBranchAlt("Create branch", KeyContext.Branches, Shortcut("N", primary = true)),
    CheckoutBranch("Check out branch", KeyContext.Branches, Shortcut(Keys.ENTER)),
    SearchBranches("Search branches", KeyContext.Branches, Shortcut("/")),
    DeleteBranch("Delete branch", KeyContext.Branches, Shortcut(Keys.DELETE)),

    ContinueOperation("Continue", KeyContext.Resolver, Shortcut(Keys.ENTER, primary = true)),
    TakeOurs("Take ours for the selected conflict", KeyContext.Resolver, Shortcut("O")),
    TakeTheirs("Take theirs for the selected conflict", KeyContext.Resolver, Shortcut("T")),
    FocusAbort("Move focus to Abort", KeyContext.Resolver, Shortcut(Keys.ESCAPE)),
    NextConflictFile("Next conflicted file", KeyContext.Resolver, Shortcut(Keys.DOWN)),
    PreviousConflictFile("Previous conflicted file", KeyContext.Resolver, Shortcut(Keys.UP)),
    NextConflict("Next conflict in the file", KeyContext.Resolver, Shortcut(Keys.RIGHT)),
    PreviousConflict("Previous conflict in the file", KeyContext.Resolver, Shortcut(Keys.LEFT)),

    NextBlameGroup("Next blame group", KeyContext.Blame, Shortcut(Keys.DOWN, alt = true)),
    PreviousBlameGroup("Previous blame group", KeyContext.Blame, Shortcut(Keys.UP, alt = true)),
    NextBlameLine("Next line", KeyContext.Blame, Shortcut(Keys.DOWN)),
    PreviousBlameLine("Previous line", KeyContext.Blame, Shortcut(Keys.UP)),
    OpenBlameCommit("Open commit in History", KeyContext.Blame, Shortcut(Keys.ENTER)),
    OlderRevision("Older revision for this line", KeyContext.Blame, Shortcut("[")),

    ApplyStash("Apply stash", KeyContext.Stash, Shortcut(Keys.ENTER)),
    DropStash("Drop stash", KeyContext.Stash, Shortcut(Keys.DELETE)),
    NextStash("Next stash", KeyContext.Stash, Shortcut("J")),
    PreviousStash("Previous stash", KeyContext.Stash, Shortcut("K")),

    SearchTags("Search tags", KeyContext.Tags, Shortcut("/")),
    CreateTag("Create tag", KeyContext.Tags, Shortcut("C")),
    CreateTagAlt("Create tag", KeyContext.Tags, Shortcut("N", primary = true)),
    OpenTagCommit("Open target commit in History", KeyContext.Tags, Shortcut(Keys.ENTER)),
    DeleteTag("Delete tag", KeyContext.Tags, Shortcut(Keys.DELETE)),

    RunCommand("Run the highlighted command", KeyContext.Palette, Shortcut(Keys.ENTER)),
    ClosePalette("Close the palette", KeyContext.Palette, Shortcut(Keys.ESCAPE)),
}

/** Keybinding presets. Version 1 ships one; the Settings page shows it and cannot edit single keys. */
object Keymap {
    const val DEFAULT_PRESET = "default"
    val presets: Map<String, String> = mapOf(DEFAULT_PRESET to "Keel default")

    fun bindings(context: KeyContext): List<KeyAction> = KeyAction.entries.filter { it.context == context }

    /** The action bound to [shortcut] in [context], if any. */
    fun find(
        shortcut: Shortcut,
        context: KeyContext,
    ): KeyAction? = KeyAction.entries.firstOrNull { it.context == context && it.shortcut == shortcut }
}
