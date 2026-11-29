package keel.core

import java.nio.file.Path

/** The desktop platform Keel runs on, for the few places where conventions differ. */
enum class Platform {
    Mac,
    Windows,
    Linux,
    ;

    companion object {
        fun of(osName: String): Platform {
            val name = osName.lowercase()
            return when {
                name.contains("mac") || name.contains("darwin") -> Mac
                name.contains("win") -> Windows
                else -> Linux
            }
        }

        val current: Platform by lazy { of(System.getProperty("os.name").orEmpty()) }
    }
}

/**
 * Where Keel keeps its own files. Nothing here is ever written inside a repository.
 *
 * [config] holds what the user chose (settings); [state] holds what Keel remembers (recents, drafts).
 * They differ only on Linux, where the XDG specification separates the two.
 */
class AppPaths(
    val config: Path,
    val state: Path,
) {
    val settings: Path get() = config.resolve("settings.json")
    val recents: Path get() = state.resolve("recents.json")
    val drafts: Path get() = state.resolve("drafts.json")
    val session: Path get() = state.resolve("session.json")

    companion object {
        /** Points every file at one directory; tests and "start from scratch" troubleshooting rely on it. */
        const val HOME_OVERRIDE = "KEEL_HOME"

        /** macOS names application data directories after the bundle identifier. */
        const val APP_ID = "io.github.pyrlyn.keel"
        private const val WINDOWS_DIR = "Keel"
        private const val XDG_DIR = "keel"

        fun resolve(
            env: Map<String, String> = System.getenv(),
            platform: Platform = Platform.current,
            home: Path = Path.of(System.getProperty("user.home")),
        ): AppPaths {
            val override = env[HOME_OVERRIDE]?.takeIf { it.isNotBlank() }
            return when {
                override != null -> {
                    single(Path.of(override))
                }

                platform == Platform.Mac -> {
                    single(home.resolve("Library/Application Support").resolve(APP_ID))
                }

                platform == Platform.Windows -> {
                    single(absolute(env["APPDATA"], home.resolve("AppData/Roaming")).resolve(WINDOWS_DIR))
                }

                else -> {
                    AppPaths(
                        config = absolute(env["XDG_CONFIG_HOME"], home.resolve(".config")).resolve(XDG_DIR),
                        state = absolute(env["XDG_STATE_HOME"], home.resolve(".local/state")).resolve(XDG_DIR),
                    )
                }
            }
        }

        private fun single(dir: Path) = AppPaths(dir, dir)

        /** The XDG specification says a relative path in these variables is invalid and must be ignored. */
        private fun absolute(
            value: String?,
            fallback: Path,
        ): Path = value?.takeIf { it.isNotBlank() }?.let(Path::of)?.takeIf { it.isAbsolute } ?: fallback
    }
}
