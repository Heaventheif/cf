package app.clipforge.feature.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.clipforge.core.ui.theme.TimecodeFormat
import app.clipforge.core.model.project.TextStyle

@Composable
internal fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** A titled block inside a tool panel ("Chroma key", "Background removal"): a caption in the accent. */
@Composable
internal fun PanelSectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 4.dp),
    )
}

internal val TextColors = listOf(
    "#FFFFFF", "#000000", "#FFEB3B", "#FF5252", "#40C4FF", "#69F0AE", "#FF9800", "#E040FB",
)

// Text rendering shared by the preview overlay and the Text panel

internal fun parseColorOr(hex: String, fallback: Color): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(fallback)

private fun fontFamilyFor(id: String?): FontFamily = when (id) {
    "serif" -> FontFamily.Serif
    "monospace" -> FontFamily.Monospace
    "cursive" -> FontFamily.Cursive
    "sans" -> FontFamily.SansSerif
    else -> FontFamily.Default
}

@Composable
internal fun StyledText(
    text: String,
    textStyle: TextStyle,
    scale: Float,
    modifier: Modifier = Modifier,
) {
    val background = textStyle.backgroundColorHex?.let { hex ->
        runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrNull()
    }
    Text(
        text = text,
        color = parseColorOr(textStyle.colorHex, Color.White),
        fontSize = (textStyle.fontSizeSp * scale).sp,
        fontWeight = if (textStyle.bold) FontWeight.Bold else FontWeight.Normal,
        fontFamily = fontFamilyFor(textStyle.fontFamily),
        textAlign = when (textStyle.alignment) {
            TextStyle.TextAlignment.START -> TextAlign.Start
            TextStyle.TextAlignment.CENTER -> TextAlign.Center
            TextStyle.TextAlignment.END -> TextAlign.End
        },
        style = if (background == null) {
            androidx.compose.ui.text.TextStyle(
                shadow = Shadow(Color.Black, Offset(2f, 2f), 4f)
            )
        } else {
            androidx.compose.ui.text.TextStyle.Default
        },
        modifier = if (background != null) {
            modifier
                .background(background, RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp)
        } else {
            modifier
        },
    )
}

/** Draws the text/subtitle clips active at the playhead over the preview. */
@Composable
internal fun PreviewTextOverlay(
    texts: List<ActiveText>,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.padding(12.dp), contentAlignment = Alignment.Center) {
        texts.forEach { item ->
            Box(
                modifier = Modifier.align(
                    if (item.subtitle) Alignment.BottomCenter else Alignment.Center
                ),
            ) {
                StyledText(item.text, item.style, 0.7f)
            }
        }
    }
}

/** "m:ss.d" with Latin digits in every locale (the timeline is always LTR). */
internal fun formatTimeUs(us: Long): String = TimecodeFormat.usToTenths(us)

/**
 * Thin slider used EVERYWHERE in the editor: a 2dp line with a small round thumb instead of
 * Material's thick bar track + pill handle.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ThinSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val active = MaterialTheme.colorScheme.primary
    val inactive = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)
    Slider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        valueRange = valueRange,
        onValueChangeFinished = onValueChangeFinished,
        thumb = {
            Box(
                Modifier
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(if (enabled) active else inactive),
            )
        },
        track = { state ->
            val span = (state.valueRange.endInclusive - state.valueRange.start).takeIf { it > 0f } ?: 1f
            val frac = ((state.value - state.valueRange.start) / span).coerceIn(0f, 1f)
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .clip(CircleShape)
                    .background(inactive),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(frac)
                        .fillMaxHeight()
                        .background(if (enabled) active else inactive),
                )
            }
        },
    )
}
