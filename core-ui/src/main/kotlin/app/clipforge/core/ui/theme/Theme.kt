package app.clipforge.core.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** Theme modes persisted in DataStore: follow system, force dark, or force light. */
enum class ThemeMode { AUTO, DARK, LIGHT }

/**
 * Studio semantic NLE colors. NOT a Material scheme: these are functional
 * signals (playhead, snap, keyframes, per-kind clip bodies, lane tints) that must survive
 * independent of the M3 roles while still following the chosen accent (playhead).
 */
val LocalStudioColors = staticCompositionLocalOf { StudioColorsDark }

/** The theme variant of [LocalStudioColors]: accent playhead + fixed signals. */
@Composable
fun studioColors(dark: Boolean, accent: AccentPalette): StudioColors =
    if (dark) StudioColorsDark.copy(playhead = accent.darkPrimary)
    else StudioColorsLight.copy(playhead = accent.lightPrimary)

/**
 * Dark scheme (the editor's primary identity). Every Material component reads its tonal role
 * from here, so the ladder below IS the look of every bar, card, sheet, menu, dialog and chip:
 *  background 0B0D10 < surface 0F1216 < containerLow 151A21 < container 1C222B <
 *  containerHigh 232B35 < containerHighest 2B3542.
 */
private fun darkScheme(accent: AccentPalette) = darkColorScheme(
    primary = accent.darkPrimary,
    onPrimary = accent.darkOnPrimary,
    primaryContainer = accent.darkPrimaryContainer,
    onPrimaryContainer = accent.darkOnPrimaryContainer,
    // Secondary: muted companion of the accent (NOT the accent itself) so chips and icons that
    // use it read as subordinate, never as primary actions.
    secondary = accent.darkPrimary.copy(alpha = 0.74f).compositeOver(NeutralSurfaceDark),
    onSecondary = accent.darkOnPrimary,
    secondaryContainer = SurfaceDarkOverlay,
    onSecondaryContainer = TextPrimaryDark,
    // Tertiary: the cool counterpart family, distinct from both primary and secondary.
    tertiary = Color(0xFF38BDF8),
    onTertiary = Color(0xFF04222F),
    tertiaryContainer = Color(0xFF153A4A),
    onTertiaryContainer = Color(0xFFC5E7FF),
    surface = SurfaceDarkBase,
    onSurface = TextPrimaryDark,
    surfaceVariant = SurfaceDarkOverlay,
    onSurfaceVariant = TextSecondaryDark,
    surfaceContainerLowest = SurfaceDarkWell,
    surfaceContainerLow = SurfaceDarkRaised,
    surfaceContainer = SurfaceDarkOverlay,
    surfaceContainerHigh = Color(0xFF232B35),
    surfaceContainerHighest = Color(0xFF2B3542),
    surfaceDim = NeutralSurfaceDark,
    surfaceBright = Color(0xFF36414E),
    inverseSurface = Color(0xFFE8ECF1),
    inverseOnSurface = Color(0xFF14181D),
    inversePrimary = accent.lightPrimary,
    background = NeutralSurfaceDark,
    onBackground = TextPrimaryDark,
    error = Color(0xFFFF7A70),
    onError = Color(0xFF3B0A08),
    errorContainer = Color(0xFF4A1C1A),
    onErrorContainer = Color(0xFFFFD9D6),
    outline = OutlineStrongDark,
    outlineVariant = OutlineDark,
    scrim = Color.Black,
)

/** Light counterpart: the same roles on a cool paper-white ladder. */
private fun lightScheme(accent: AccentPalette) = lightColorScheme(
    primary = accent.lightPrimary,
    onPrimary = accent.lightOnPrimary,
    primaryContainer = accent.lightPrimaryContainer,
    onPrimaryContainer = accent.lightOnPrimaryContainer,
    secondary = accent.lightPrimary.copy(alpha = 0.74f).compositeOver(NeutralSurfaceLight),
    onSecondary = accent.lightOnPrimary,
    secondaryContainer = SurfaceLightOverlay,
    onSecondaryContainer = TextPrimaryLight,
    tertiary = Color(0xFF0284C7),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFDCEFFB),
    onTertiaryContainer = Color(0xFF04222F),
    surface = SurfaceLightBase,
    onSurface = TextPrimaryLight,
    surfaceVariant = SurfaceLightOverlay,
    onSurfaceVariant = TextSecondaryLight,
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF8F9FB),
    surfaceContainer = SurfaceLightRaised,
    surfaceContainerHigh = SurfaceLightOverlay,
    surfaceContainerHighest = SurfaceLightPeak,
    surfaceDim = Color(0xFFE3E6EB),
    surfaceBright = Color(0xFFFFFFFF),
    inverseSurface = Color(0xFF1E242B),
    inverseOnSurface = Color(0xFFF2F4F7),
    inversePrimary = accent.darkPrimary,
    background = NeutralSurfaceLight,
    onBackground = TextPrimaryLight,
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
    outline = Color(0xFF7A8592),
    outlineVariant = Color(0xFFD0D6DE),
    scrim = Color.Black,
)

/** Blends a translucent color over [background]; keeps the secondary role in the accent hue family but tonally below primary. */
private fun Color.compositeOver(background: Color): Color {
    val a = alpha
    if (a >= 1f) return this
    return Color(
        red = red * a + background.red * (1f - a),
        green = green * a + background.green * (1f - a),
        blue = blue * a + background.blue * (1f - a),
        alpha = 1f,
    )
}

/** True when the device runs dark (used by callers outside the composable theme). */
@Composable
fun isDarkTheme(themeMode: ThemeMode): Boolean = when (themeMode) {
    ThemeMode.AUTO -> isSystemInDarkTheme()
    ThemeMode.DARK -> true
    ThemeMode.LIGHT -> false
}

@Composable
fun ClipForgeTheme(
    themeMode: ThemeMode = ThemeMode.AUTO,
    accentId: String = EmeraldAccent.id,
    content: @Composable () -> Unit,
) {
    val dark = isDarkTheme(themeMode)
    val accent = accentById(accentId)
    val scheme = if (dark) darkScheme(accent) else lightScheme(accent)
    CompositionLocalProvider(
        LocalStudioColors provides studioColors(dark, accent),
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = ClipForgeTypography,
            shapes = ClipForgeShapes,
            content = content,
        )
    }
}
