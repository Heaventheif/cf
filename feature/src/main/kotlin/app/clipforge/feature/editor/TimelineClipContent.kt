package app.clipforge.feature.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.dp
import app.clipforge.core.ui.theme.TimecodeMicro

/** Media visuals inside one clip: filmstrip, image strip or waveform. */
@Composable
internal fun ClipMediaContent(
    clipUi: ClipUi,
    visuals: TimelineVisuals?,
    uri: String,
    clipWidthPx: Float,
    clipHeightPx: Float,
    localStart: Float,
    localEnd: Float,
    stripScrollBusy: Boolean,
) {
    if (visuals == null || clipWidthPx <= 0f) return
    when (clipUi.kind) {
        "video" -> VideoFilmstrip(
            visuals, clipUi, uri, clipWidthPx, clipHeightPx, localStart, localEnd,
            Modifier.fillMaxWidth().fillMaxHeight(),
            scrollBusy = stripScrollBusy,
        )
        "image", "overlay" -> ImageStrip(
            visuals, uri, clipWidthPx, clipHeightPx, localStart, localEnd,
            Modifier.fillMaxWidth().fillMaxHeight(),
        )
        "audio" -> AudioClipWaveform(
            visuals, clipUi, uri, localStart, localEnd,
            Modifier.fillMaxWidth().fillMaxHeight(),
        )
    }
}

/** Label, duration/disabled badges and the keyframe/transition overlay drawn on a clip. */
@Composable
internal fun BoxScope.ClipBadgesLayer(
    clipUi: ClipUi,
    showDuration: Boolean,
    clipWidthPx: Float,
    studio: app.clipforge.core.ui.theme.StudioColors,
) {
    val onMedia = clipUi.kind == "video" || clipUi.kind == "image" ||
        clipUi.kind == "overlay" || clipUi.kind == "audio"
    // Label row with SPEED + FX pills; padded inside the trim ears while selected so the ears
    // never cover the filename.
    TimelineClipLabel(
        clipUi = clipUi,
        onMedia = onMedia,
        modifier = if (onMedia) Modifier.align(Alignment.TopStart) else Modifier.align(Alignment.Center),
    )
    // Duration badge: tiny mono pill once zoomed in.
    if (showDuration && clipWidthPx > 90f) {
        Text(
            formatTimeUs(clipUi.durationUs),
            style = TimecodeMicro,
            color = Color.White.copy(alpha = 0.75f),
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 6.dp, bottom = 2.dp)
                .alpha(if (clipUi.enabled) 1f else 0.6f),
        )
    }
    // Disabled badge: instantly recognizable.
    if (!clipUi.enabled) {
        Icon(
            Icons.Default.VisibilityOff,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .align(Alignment.Center)
                .size(18.dp),
        )
    }
    // Rich state badges drawn on the clip canvas
    val keyframes = clipUi.keyframeTimesUs
    val hasIn = clipUi.hasTransitionIn
    val hasOut = clipUi.hasTransitionOut
    if (keyframes.isNotEmpty() || hasIn || hasOut) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(),
        ) {
            val w = size.width
            val h = size.height
            // Keyframe diamonds along the BOTTOM edge (amber).
            if (clipUi.durationUs > 0) {
                val r = 4.dp.toPx()
                keyframes.forEach { kfUs ->
                    val x = (kfUs.toFloat() / clipUi.durationUs) * w
                    if (x in 0f..w) {
                        val cy = h - 5.dp.toPx()
                        drawPath(
                            Path().apply {
                                moveTo(x, cy - r)
                                lineTo(x + r, cy)
                                lineTo(x, cy + r)
                                lineTo(x - r, cy)
                                close()
                            },
                            color = studio.keyframeDiamond,
                        )
                    }
                }
            }
            // Transition bowties at the START/END corners.
            val bowR = 5.dp.toPx()
            if (hasIn) {
                drawPath(
                    Path().apply {
                        moveTo(0f, 0f)
                        lineTo(bowR, 0f)
                        lineTo(0f, bowR)
                        close()
                    },
                    color = studio.snapGuide,
                )
            }
            if (hasOut) {
                val x = w
                drawPath(
                    Path().apply {
                        moveTo(x, 0f)
                        lineTo(x - bowR, 0f)
                        lineTo(x, bowR)
                        close()
                    },
                    color = studio.snapGuide,
                )
            }
        }
    }
}
