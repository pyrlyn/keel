package keel.core

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class AppPathsTest {
    private val home = Path.of("/home/someone")

    @Test
    fun theOverrideWinsOnEveryPlatform() {
        Platform.entries.forEach { platform ->
            val paths =
                AppPaths.resolve(
                    mapOf(AppPaths.HOME_OVERRIDE to "/tmp/keel", "APPDATA" to "/x"),
                    platform,
                    home,
                )
            assertEquals(Path.of("/tmp/keel"), paths.config)
            assertEquals(Path.of("/tmp/keel"), paths.state)
        }
    }

    @Test
    fun macUsesApplicationSupportUnderTheBundleId() {
        val paths = AppPaths.resolve(emptyMap(), Platform.Mac, home)
        assertEquals(home.resolve("Library/Application Support/io.github.pyrlyn.keel"), paths.config)
        assertEquals(paths.config, paths.state)
        assertEquals(paths.config.resolve("settings.json"), paths.settings)
    }

    @Test
    fun windowsUsesRoamingAppData() {
        val set = AppPaths.resolve(mapOf("APPDATA" to "/users/someone/roaming"), Platform.Windows, home)
        assertEquals(Path.of("/users/someone/roaming/Keel"), set.config)
        val unset = AppPaths.resolve(emptyMap(), Platform.Windows, home)
        assertEquals(home.resolve("AppData/Roaming/Keel"), unset.config)
    }

    @Test
    fun linuxSeparatesConfigFromState() {
        val env = mapOf("XDG_CONFIG_HOME" to "/cfg", "XDG_STATE_HOME" to "/state")
        val paths = AppPaths.resolve(env, Platform.Linux, home)
        assertEquals(Path.of("/cfg/keel/settings.json"), paths.settings)
        assertEquals(Path.of("/state/keel/recents.json"), paths.recents)
        assertEquals(Path.of("/state/keel/drafts.json"), paths.drafts)
        assertEquals(Path.of("/state/keel/session.json"), paths.session)
    }

    @Test
    fun linuxIgnoresRelativeAndBlankXdgValues() {
        val paths =
            AppPaths.resolve(
                mapOf("XDG_CONFIG_HOME" to "relative/dir", "XDG_STATE_HOME" to " "),
                Platform.Linux,
                home,
            )
        assertEquals(home.resolve(".config/keel"), paths.config)
        assertEquals(home.resolve(".local/state/keel"), paths.state)
    }

    @Test
    fun recognisesThePlatformFromTheOsName() {
        assertEquals(Platform.Mac, Platform.of("Mac OS X"))
        assertEquals(Platform.Windows, Platform.of("Windows 11"))
        assertEquals(Platform.Linux, Platform.of("Linux"))
        assertEquals(Platform.Linux, Platform.of(""))
    }
}
