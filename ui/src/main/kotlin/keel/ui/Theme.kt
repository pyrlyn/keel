package keel.ui

import androidx.compose.foundation.DarkDefaultContextMenuRepresentation
import androidx.compose.foundation.LightDefaultContextMenuRepresentation
import androidx.compose.foundation.LocalContextMenuRepresentation
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import keel.core.Settings
import keel.core.Severity
import keel.core.ThemeMode

/**
 * Keel's colour tokens. Material's scheme is derived from these; screens use them directly for what
 * Material has no role for (diff lines, severities, borders).
 */
@Immutable
data class KeelColors(
    val dark: Boolean,
    val background: Color,
    val surface: Color,
    val sidebar: Color,
    val border: Color,
    val text: Color,
    val textMuted: Color,
    val accent: Color,
    val onAccent: Color,
    val selection: Color,
    val added: Color,
    val addedBackground: Color,
    val addedEmphasis: Color,
    val removed: Color,
    val removedBackground: Color,
    val removedEmphasis: Color,
    val success: Color,
    val warning: Color,
    val error: Color,
) {
    fun of(severity: Severity): Color =
        when (severity) {
            Severity.Info -> accent
            Severity.Success -> success
            Severity.Warning -> warning
            Severity.Error -> error
        }
}

/** The brand colours from brand/README.md, and the neutrals and signal colours built around them. */
private object Palette {
    val Ink = Color(0xFF0C0E11)
    val Paper = Color(0xFFF4F2ED)
    val AccentOnLight = Color(0xFF0B7A70)
    val AccentOnDark = Color(0xFF2EC4B6)
    val White = Color(0xFFFFFFFF)

    val LightSidebar = Color(0xFFECE9E2)
    val LightBorder = Color(0xFFD6D2C8)
    val LightMuted = Color(0xFF575C63)
    val LightGreen = Color(0xFF1A7F37)
    val LightGreenBackground = Color(0xFFDDF3E4)
    val LightGreenEmphasis = Color(0xFFA6E3B8)
    val LightRed = Color(0xFFB42318)
    val LightRedBackground = Color(0xFFFDE2E0)
    val LightRedEmphasis = Color(0xFFF7B4AE)
    val LightAmber = Color(0xFF8A5A00)

    val DarkSurface = Color(0xFF14171C)
    val DarkSidebar = Color(0xFF101317)
    val DarkBorder = Color(0xFF2A3038)
    val DarkMuted = Color(0xFF9BA1AA)
    val DarkGreen = Color(0xFF56D364)
    val DarkGreenBackground = Color(0xFF12301F)
    val DarkGreenEmphasis = Color(0xFF1F5A36)
    val DarkRed = Color(0xFFFF7B72)
    val DarkRedBackground = Color(0xFF3A1A1A)
    val DarkRedEmphasis = Color(0xFF6B2A2A)
    val DarkAmber = Color(0xFFE3B341)

    const val SELECTION_ALPHA = 0.16f
}

private val LightColors =
    KeelColors(
        dark = false,
        background = Palette.Paper,
        surface = Palette.White,
        sidebar = Palette.LightSidebar,
        border = Palette.LightBorder,
        text = Palette.Ink,
        textMuted = Palette.LightMuted,
        accent = Palette.AccentOnLight,
        onAccent = Palette.White,
        selection = Palette.AccentOnLight.copy(alpha = Palette.SELECTION_ALPHA),
        added = Palette.LightGreen,
        addedBackground = Palette.LightGreenBackground,
        addedEmphasis = Palette.LightGreenEmphasis,
        removed = Palette.LightRed,
        removedBackground = Palette.LightRedBackground,
        removedEmphasis = Palette.LightRedEmphasis,
        success = Palette.LightGreen,
        warning = Palette.LightAmber,
        error = Palette.LightRed,
    )

private val DarkColors =
    KeelColors(
        dark = true,
        background = Palette.Ink,
        surface = Palette.DarkSurface,
        sidebar = Palette.DarkSidebar,
        border = Palette.DarkBorder,
        text = Palette.Paper,
        textMuted = Palette.DarkMuted,
        accent = Palette.AccentOnDark,
        onAccent = Palette.Ink,
        selection = Palette.AccentOnDark.copy(alpha = Palette.SELECTION_ALPHA),
        added = Palette.DarkGreen,
        addedBackground = Palette.DarkGreenBackground,
        addedEmphasis = Palette.DarkGreenEmphasis,
        removed = Palette.DarkRed,
        removedBackground = Palette.DarkRedBackground,
        removedEmphasis = Palette.DarkRedEmphasis,
        success = Palette.DarkGreen,
        warning = Palette.DarkAmber,
        error = Palette.DarkRed,
    )

val LocalKeelColors = staticCompositionLocalOf { LightColors }

/** The font size of code: diffs, blame and file text. It follows the "font size" setting. */
val LocalCodeStyle = staticCompositionLocalOf { TextStyle(fontFamily = FontFamily.Monospace) }

/** Spacing and sizes shared by every screen, so the app keeps one rhythm. */
object Dimens {
    val SpaceXs = 4.dp
    val SpaceSm = 8.dp
    val SpaceMd = 12.dp
    val SpaceLg = 16.dp
    val SpaceXl = 24.dp
    val Border = 1.dp
    val FocusRing = 2.dp
    val Corner = 6.dp
    val RowHeight = 30.dp
    val SidebarWidth = 168.dp
    val ListPaneWidth = 340.dp
    val DetailPaneWidth = 360.dp
    val DialogWidth = 460.dp
    val WideDialogWidth = 620.dp
    val ToastWidth = 380.dp
    val GutterWidth = 44.dp
    val FieldMinWidth = 220.dp
    val ProgressSize = 16.dp
    val ProgressStroke = 2.dp
}

private object TypeScale {
    const val SMALL_DELTA = -2
    const val LABEL_DELTA = -1
    const val TITLE_DELTA = 2
    const val HEADLINE_DELTA = 7
    const val LINE_HEIGHT_FACTOR = 1.45f
}

private fun typography(base: Int): Typography {
    fun style(
        delta: Int,
        weight: FontWeight = FontWeight.Normal,
    ) = TextStyle(
        fontSize = (base + delta).sp,
        lineHeight = ((base + delta) * TypeScale.LINE_HEIGHT_FACTOR).sp,
        fontWeight = weight,
    )
    return Typography(
        headlineSmall = style(TypeScale.HEADLINE_DELTA, FontWeight.SemiBold),
        titleMedium = style(TypeScale.TITLE_DELTA, FontWeight.SemiBold),
        titleSmall = style(0, FontWeight.SemiBold),
        bodyLarge = style(0),
        bodyMedium = style(0),
        bodySmall = style(TypeScale.SMALL_DELTA),
        labelLarge = style(0, FontWeight.Medium),
        labelMedium = style(TypeScale.LABEL_DELTA, FontWeight.Medium),
        labelSmall = style(TypeScale.SMALL_DELTA, FontWeight.Medium),
    )
}

/** Applies Keel's theme. [mode] System follows the operating system and changes with it. */
@Composable
fun KeelTheme(
    mode: ThemeMode = ThemeMode.System,
    fontSize: Int = Settings.DEFAULT_FONT_SIZE,
    content: @Composable () -> Unit,
) {
    val dark =
        when (mode) {
            ThemeMode.System -> isSystemInDarkTheme()
            ThemeMode.Light -> false
            ThemeMode.Dark -> true
        }
    val colors = if (dark) DarkColors else LightColors
    val scheme =
        if (dark) {
            darkColorScheme(
                primary = colors.accent,
                onPrimary = colors.onAccent,
                background = colors.background,
                onBackground = colors.text,
                surface = colors.surface,
                onSurface = colors.text,
                surfaceVariant = colors.sidebar,
                onSurfaceVariant = colors.textMuted,
                outline = colors.border,
                outlineVariant = colors.border,
                error = colors.error,
            )
        } else {
            lightColorScheme(
                primary = colors.accent,
                onPrimary = colors.onAccent,
                background = colors.background,
                onBackground = colors.text,
                surface = colors.surface,
                onSurface = colors.text,
                surfaceVariant = colors.sidebar,
                onSurfaceVariant = colors.textMuted,
                outline = colors.border,
                outlineVariant = colors.border,
                error = colors.error,
            )
        }
    val type = typography(fontSize)
    // Context menus do not follow the Material theme on their own.
    val menus = if (dark) DarkDefaultContextMenuRepresentation else LightDefaultContextMenuRepresentation
    MaterialTheme(colorScheme = scheme, typography = type) {
        CompositionLocalProvider(
            LocalKeelColors provides colors,
            // Text outside a Surface would otherwise be drawn in Material's default black, on any theme.
            LocalContentColor provides colors.text,
            LocalCodeStyle provides type.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            LocalContextMenuRepresentation provides menus,
            content = content,
        )
    }
}

/** Shorthand for the current colour tokens. */
val keelColors: KeelColors
    @Composable get() = LocalKeelColors.current
