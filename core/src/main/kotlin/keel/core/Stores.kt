package keel.core

import keel.git.DiffOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * One JSON file kept in memory and written back on every change.
 *
 * A file that cannot be read or parsed is reported through [onWarning] and replaced by the default:
 * a damaged preferences file must never keep Keel from starting.
 */
class Store<T>(
    private val path: Path,
    private val serializer: KSerializer<T>,
    default: T,
    private val onWarning: (String) -> Unit = {},
) {
    private val state = MutableStateFlow(load(default))
    val value: StateFlow<T> = state.asStateFlow()
    val current: T get() = state.value

    fun update(transform: (T) -> T) {
        save(state.updateAndGet(transform))
    }

    private fun load(default: T): T {
        if (!path.exists()) return default
        return try {
            FORMAT.decodeFromString(serializer, path.readText())
        } catch (e: SerializationException) {
            onWarning("${path.fileName} could not be read and was reset: ${e.message.orEmpty().lineSequence().first()}")
            default
        } catch (e: IOException) {
            onWarning("${path.fileName} could not be read: ${e.message}")
            default
        }
    }

    private fun save(value: T) {
        try {
            path.parent?.let { Files.createDirectories(it) }
            // Written beside the target and moved over it, so a crash mid-write cannot leave half a file.
            val temp = path.resolveSibling(path.fileName.toString() + TEMP_SUFFIX)
            Files.writeString(temp, FORMAT.encodeToString(serializer, value))
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            onWarning("${path.fileName} could not be saved: ${e.message}")
        }
    }

    private companion object {
        const val TEMP_SUFFIX = ".tmp"
        val FORMAT =
            Json {
                prettyPrint = true
                // A file written by a newer Keel must still load in an older one.
                ignoreUnknownKeys = true
                encodeDefaults = true
            }
    }
}

enum class ThemeMode(
    val label: String,
) {
    System("System"),
    Light("Light"),
    Dark("Dark"),
}

/** What a diff looks like when it is first opened; each viewer can still be toggled on its own. */
@Serializable
data class DiffDefaults(
    val split: Boolean = false,
    val ignoreWhitespace: Boolean = false,
    val wordDiff: Boolean = true,
    val wrap: Boolean = false,
    val contextLines: Int = DiffOptions.DEFAULT_CONTEXT_LINES,
)

/** Keel's own preferences. Git settings stay in Git config and are edited there through Settings. */
@Serializable
data class Settings(
    val theme: ThemeMode = ThemeMode.System,
    val fontSize: Int = DEFAULT_FONT_SIZE,
    val diff: DiffDefaults = DiffDefaults(),
    /** Null means "the `git` found on PATH". */
    val gitPath: String? = null,
    /** The program files are opened with; null means the system's default application. */
    val editor: String? = null,
    val cloneDirectory: String? = null,
    val keymapPreset: String = Keymap.DEFAULT_PRESET,
    val showTips: Boolean = true,
) {
    companion object {
        const val DEFAULT_FONT_SIZE = 13
        const val MIN_FONT_SIZE = 10
        const val MAX_FONT_SIZE = 24
    }
}

@Serializable
data class RecentRepository(
    val path: String,
    val pinned: Boolean = false,
    val lastOpened: Long = 0,
) {
    val name: String get() = Path.of(path).fileName?.toString() ?: path
}

@Serializable
data class Draft(
    val subject: String = "",
    val body: String = "",
) {
    val blank: Boolean get() = subject.isBlank() && body.isBlank()
}

/** Small things remembered between launches that are not preferences. */
@Serializable
data class Session(
    val firstRunDone: Boolean = false,
    val recentCommands: List<String> = emptyList(),
)

fun settingsStore(
    paths: AppPaths,
    onWarning: (String) -> Unit = {},
): Store<Settings> = Store(paths.settings, Settings.serializer(), Settings(), onWarning)

fun sessionStore(
    paths: AppPaths,
    onWarning: (String) -> Unit = {},
): Store<Session> = Store(paths.session, Session.serializer(), Session(), onWarning)

/** The repositories Keel knows about. Removing one here never touches the folder on disk. */
class RecentsStore(
    paths: AppPaths,
    onWarning: (String) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val store = Store(paths.recents, ListSerializer(RecentRepository.serializer()), emptyList(), onWarning)
    val value: StateFlow<List<RecentRepository>> get() = store.value

    /** Records that [path] was just opened, keeping its pin. */
    fun touch(path: String) =
        store.update { list ->
            val known = list.firstOrNull { it.path == path }
            val entry = (known ?: RecentRepository(path)).copy(lastOpened = now())
            (listOf(entry) + list.filter { it.path != path }).sortedByDescending { it.lastOpened }
        }

    fun setPinned(
        path: String,
        pinned: Boolean,
    ) = store.update { list -> list.map { if (it.path == path) it.copy(pinned = pinned) else it } }

    fun remove(path: String) = store.update { list -> list.filter { it.path != path } }

    /** Re-points an entry whose folder moved, keeping its pin and position. */
    fun relocate(
        from: String,
        to: String,
    ) = store.update { list ->
        list.filter { it.path != to }.map { if (it.path == from) it.copy(path = to) else it }
    }
}

/** Unsent commit messages, one per repository, so closing a window or the app never loses one. */
class DraftStore(
    paths: AppPaths,
    onWarning: (String) -> Unit = {},
) {
    private val store =
        Store(paths.drafts, MapSerializer(String.serializer(), Draft.serializer()), emptyMap(), onWarning)

    fun get(repository: String): Draft = store.current[repository] ?: Draft()

    fun set(
        repository: String,
        draft: Draft,
    ) = store.update { drafts -> if (draft.blank) drafts - repository else drafts + (repository to draft) }
}
