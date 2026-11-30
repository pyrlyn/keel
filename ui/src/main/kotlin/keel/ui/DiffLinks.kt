package keel.ui

/** What the diff pane can hand off to the rest of the app. Each entry is optional. */
data class DiffLinks(
    /** Opens a file outside Keel, offered when a diff cannot be shown. */
    val openExternally: ((path: String) -> Unit)? = null,
    /** Opens blame for a path at a line; wired to line-number clicks. */
    val blame: ((path: String, line: Int) -> Unit)? = null,
    /** Asked before discarding lines, which cannot be undone; calls back with the answer. */
    val confirmDiscard: ((proceed: () -> Unit) -> Unit)? = null,
)
