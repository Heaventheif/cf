package app.clipforge.core.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.abs

/**
 * ClipForge type scale: the system sans with a deliberate weight ladder — SemiBold for titles
 * and primary actions, Medium for labels and tool captions, Regular for body. Tabular figures
 * on every numeric style keep slider values and timecodes from jittering while dragging.
 */
val ClipForgeTypography = Typography(
    // Screen headers (Home title, large sheet titles).
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.2).sp,
    ),
    // App-bar / dialog / sheet titles.
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.1).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ),
    // Body copy.
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    // Buttons and labels.
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
        fontFeatureSettings = "tnum",
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp,
        fontFeatureSettings = "tnum",
    ),
    // Tool captions under toolbar icons.
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.3.sp,
        fontFeatureSettings = "tnum",
    ),
)

/** Transport / status timecodes: readable at arm's length. */
val TimecodeDisplay = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Medium,
    fontSize = 13.sp,
    lineHeight = 18.sp,
    letterSpacing = 0.sp,
    fontFeatureSettings = "tnum",
)

/** Timecodes inside dense surfaces (clip badges, project metadata). */
val TimecodeMicro = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Normal,
    fontSize = 10.sp,
    lineHeight = 13.sp,
    letterSpacing = 0.sp,
    fontFeatureSettings = "tnum",
)

/** Compatibility alias for [TimecodeMicro]. */
val MonoTimecode: TextStyle get() = TimecodeMicro

/**
 * Shape grammar: 6dp badges and pills, 10dp buttons / chips / text fields, 14dp cards and
 * swatch rings, 18dp large cards, 24dp sheets and dialogs.
 */
val ClipForgeShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

/**
 * Timecode formatting for every clock in the app. The timeline is always LTR, so timecodes use
 * Latin digits in every locale (Locale.ROOT): with a default-locale format an Arabic device
 * mixed Arabic-Indic digits in the clocks with Latin digits in the percent values beside them.
 */
object TimecodeFormat {
    /** "m:ss" (rounded to the nearest second): "0:24", "12:05". */
    fun msToMinSec(ms: Long): String {
        val totalSeconds = (ms + 500) / 1000
        return minSec(totalSeconds)
    }

    /** "m:ss" from whole seconds. */
    fun minSec(totalSeconds: Long): String =
        String.format(Locale.ROOT, "%d:%02d", totalSeconds / 60, abs(totalSeconds % 60))

    /** "m:ss.d" (tenths) from microseconds: "0:07.4". */
    fun usToTenths(us: Long): String {
        val totalSeconds = us / 1_000_000
        val tenths = (us % 1_000_000) / 100_000
        return String.format(Locale.ROOT, "%d:%02d.%d", totalSeconds / 60, totalSeconds % 60, tenths)
    }

    /** "position / duration" with tenths: "0:07.4 / 0:24.0". */
    fun usRange(positionUs: Long, durationUs: Long): String =
        "${usToTenths(positionUs)} / ${usToTenths(durationUs)}"

    /** A decimal number with up to [maxDecimals] Latin digits, trailing zeros trimmed: "1.5", "2", "29.97". */
    fun decimal(value: Double, maxDecimals: Int = 2): String {
        val pattern = StringBuilder("%.").append(maxDecimals).append('f').toString()
        val text = String.format(Locale.ROOT, pattern, value)
        return if (text.contains('.')) text.trimEnd('0').trimEnd('.') else text
    }

    /** "30 fps" / "29.97 fps". */
    fun fps(fps: Double): String = "${decimal(fps)} fps"

    /** An integer percentage with Latin digits: "45%". */
    fun percent(fraction: Float): String = "${(fraction * 100).toInt()}%"
}
