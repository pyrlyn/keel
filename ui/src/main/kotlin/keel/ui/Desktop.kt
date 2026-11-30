package keel.ui

import androidx.compose.runtime.staticCompositionLocalOf
import java.nio.file.Path

/**
 * What screens ask of the operating system. The application module supplies the real thing; screens
 * and their tests depend only on this, so no test opens a native dialog or a browser.
 */
interface DesktopActions {
    /** Shows the native folder picker; null when the user cancelled. */
    suspend fun pickFolder(title: String): Path?

    /** Shows [path] in the file manager. */
    fun reveal(path: Path)

    /** Opens [path] with the system's default application, or with [editor] when one is configured. */
    fun open(
        path: Path,
        editor: String? = null,
    )

    /** Opens [url] in the default browser. */
    fun browse(url: String)
}

/** Does nothing; the default outside the running application. */
object NoDesktop : DesktopActions {
    override suspend fun pickFolder(title: String): Path? = null

    override fun reveal(path: Path) = Unit

    override fun open(
        path: Path,
        editor: String?,
    ) = Unit

    override fun browse(url: String) = Unit
}

val LocalDesktop = staticCompositionLocalOf<DesktopActions> { NoDesktop }
