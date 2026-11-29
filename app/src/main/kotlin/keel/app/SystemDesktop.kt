package keel.app

import io.github.vinceglb.filekit.FileKit
import io.github.vinceglb.filekit.dialogs.FileKitDialogSettings
import io.github.vinceglb.filekit.dialogs.openDirectoryPicker
import io.github.vinceglb.filekit.path
import keel.core.Platform
import keel.ui.DesktopActions
import kotlinx.coroutines.CancellationException
import java.awt.Desktop
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.nio.file.Files
import java.nio.file.Path

/** Splits the editor setting into a program and its arguments. Nothing here goes through a shell. */
internal object EditorCommand {
    private val whitespace = Regex("""\s+""")

    /**
     * A setting that names an existing file is that program, spaces included; anything else is a
     * program followed by arguments, such as `code --wait`.
     */
    fun parse(
        setting: String,
        exists: (String) -> Boolean = { Files.exists(Path.of(it)) },
    ): List<String> {
        val text = setting.trim()
        return when {
            text.isEmpty() -> emptyList()
            exists(text) -> listOf(text)
            else -> text.split(whitespace)
        }
    }
}

/**
 * Only web addresses go to the browser. The address is built from a remote URL, which the repository
 * controls, so a `file:` or custom-scheme address must never reach the system's URL handler.
 */
internal fun webUri(url: String): URI? =
    try {
        URI(url).takeIf { it.scheme?.lowercase() in WEB_SCHEMES && !it.host.isNullOrBlank() }
    } catch (_: URISyntaxException) {
        null
    }

private val WEB_SCHEMES = setOf("http", "https")

/**
 * The real [DesktopActions]: the native folder dialog, the file manager, the editor and the browser.
 * A failure is reported through [warn] and never thrown: none of these is worth losing the window for.
 */
class SystemDesktop(
    private val platform: Platform = Platform.current,
    /** The editor chosen in Settings, used when a caller names none. */
    private val editor: () -> String? = { null },
    private val warn: (title: String, message: String) -> Unit,
) : DesktopActions {
    // A native dialog can fail in ways the library does not declare (no desktop portal on Linux, say).
    @Suppress("TooGenericExceptionCaught")
    override suspend fun pickFolder(title: String): Path? =
        try {
            FileKit.openDirectoryPicker(dialogSettings = FileKitDialogSettings(title = title))?.let { Path.of(it.path) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            warn("The folder dialog could not be opened", e.message.orEmpty())
            null
        }

    override fun reveal(path: Path) {
        val target = path.toAbsolutePath()
        if (platform == Platform.Mac) {
            start(listOf(MAC_OPEN, MAC_REVEAL, target.toString()))
        } else {
            // Only macOS can select a file in its file manager; elsewhere the containing folder opens.
            openWithSystem(if (Files.isDirectory(target)) target else target.parent ?: target)
        }
    }

    override fun open(
        path: Path,
        editor: String?,
    ) {
        val command = EditorCommand.parse((editor ?: this.editor()).orEmpty())
        if (command.isEmpty()) openWithSystem(path) else start(command + path.toAbsolutePath().toString())
    }

    override fun browse(url: String) {
        val uri = webUri(url)
        if (uri == null) {
            warn("This address cannot be opened", "Only http and https addresses are opened in the browser.")
            return
        }
        desktop(Desktop.Action.BROWSE, "The browser could not be opened") { it.browse(uri) }
    }

    private fun openWithSystem(path: Path) =
        desktop(Desktop.Action.OPEN, "${path.fileName ?: path} could not be opened") { it.open(path.toFile()) }

    private fun desktop(
        action: Desktop.Action,
        failure: String,
        block: (Desktop) -> Unit,
    ) {
        if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(action)) {
            warn(failure, "This system does not support it.")
            return
        }
        try {
            block(Desktop.getDesktop())
        } catch (e: IOException) {
            warn(failure, e.message.orEmpty())
        } catch (e: IllegalArgumentException) {
            // Thrown for a file that is gone by the time it is opened.
            warn(failure, e.message.orEmpty())
        }
    }

    private fun start(command: List<String>) {
        try {
            ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start()
        } catch (e: IOException) {
            warn("${command.first()} could not be started", e.message.orEmpty())
        }
    }

    private companion object {
        const val MAC_OPEN = "open"
        const val MAC_REVEAL = "-R"
    }
}
