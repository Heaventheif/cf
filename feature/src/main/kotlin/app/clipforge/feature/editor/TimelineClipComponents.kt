package app.clipforge.feature.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.clipforge.core.ui.theme.LocalStudioColors
import app.clipforge.core.ui.theme.TimecodeMicro

/** Small spacer between label pills. */
@Composable
internal fun Spacer0() {
    androidx.compose.foundation.layout.Spacer(
        androidx.compose.ui.Modifier.width(5.dp),
    )
}

/**
 * One trim ear: invisible touch zone (≤ 20dp, shrunk on short clips), 9dp visual pill + grip
 * notch. [hitWidth] carries the short-clip ear budget so ≥ 24dp of centre body stays draggable.
 */
@Composable
internal fun BoxScope.TrimHandle(
    alignLeft: Boolean,
    hitWidth: Dp = 28.dp,
    onDelta: (Float) -> Unit,
    onReset: () -> Unit,
    onCommit: (Float) -> Unit,
    onScrubbing: (Boolean) -> Unit = {},
) {
    val studio = LocalStudioColors.current
    // TASK 1 fix (stale-capture): the callers build onDelta/onCommit from the
    // CURRENT zoom (pxPerSecond) on every recomposition. pointerInput(Unit)
    // below installs its suspend block ONCE and would keep the ORIGINAL
    // lambdas alive — after a zoom change, drags still converted px→µs with
    // the OLD scale (trim moved the wrong amount for the new zoom).
    // rememberUpdatedState gives the installed block a stable indirection
    // that always reads the LATEST lambdas; the gesture itself is never
    // restarted mid-drag (which would drop an in-progress trim).
    val currentOnDelta by rememberUpdatedState(onDelta)
    val currentOnReset by rememberUpdatedState(onReset)
    val currentOnCommit by rememberUpdatedState(onCommit)
    Box(
        Modifier
            .align(if (alignLeft) Alignment.CenterStart else Alignment.CenterEnd)
            .width(hitWidth)   // generous touch slop (short-clip budget shrinks it)
            .fillMaxHeight()
            .pointerInput(Unit) {
                var accumulated = 0f
                detectDragGestures(
                    // SCRUB while the finger drags (fast sync-frame preview seeks);
                    // release restores exact seeks BEFORE the commit's final seek.
                    onDragStart = { accumulated = 0f; onScrubbing(true) },
                    onDragEnd = {
                        val delta = accumulated
                        accumulated = 0f
                        onScrubbing(false)
                        currentOnCommit(delta)
                    },
                    onDragCancel = { accumulated = 0f; onScrubbing(false); currentOnReset() },
                ) { change, dragAmount ->
                    change.consume()
                    accumulated += dragAmount.x
                    currentOnDelta(dragAmount.x)
                }
            },
    ) {
        // Sleek pill ear with the grip notch (never wider than the hit zone).
        val pillWidth = minOf(12.dp, (hitWidth - 1.dp).coerceAtLeast(3.dp))
        Box(
            Modifier
                .align(if (alignLeft) Alignment.CenterStart else Alignment.CenterEnd)
                .width(pillWidth)
                .fillMaxHeight(0.86f)
                .background(
                    Color.White.copy(alpha = 0.92f),
                    RoundedCornerShape(2.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            // 2dp dark notch = the grip affordance.
            Box(
                Modifier
                    .width(2.dp)
                    .fillMaxHeight(0.4f)
                    .background(studio.playhead.copy(alpha = 0.85f)),
            )
        }
    }
}

@Composable
internal fun clipColor(kind: String): Color {
    val studio = LocalStudioColors.current
    return when (kind) {
        "video" -> studio.clipVideoFill
        "image", "overlay" -> studio.clipImageFill
        "audio" -> studio.clipAudioFill
        "text" -> studio.clipTextFill
        "subtitle" -> studio.clipSubtitleFill
        else -> MaterialTheme.colorScheme.surfaceContainerHighest
    }
}

/**
 * Clean clip label: strip content-URI prefixes, percent escapes and pure-number
 * names — "content://…/media/123" showed up raw on the clip before.
 */
internal fun cleanClipLabel(label: String, kind: String): String {
    if (label.isBlank()) return kind
    if (!label.contains("://")) {
        // Numeric-only display names ("123") are useless on a clip.
        return label.takeIf { it.any { c -> !c.isDigit() } } ?: kind
    }
    val cleaned = label
        .substringAfterLast('/')
        // A display name may hold a literal '%' or '+': keep '+', and never crash on a bad escape.
        .let { raw ->
            runCatching { java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }
                .getOrDefault(raw)
        }
    val name = cleaned.substringBeforeLast('.').ifBlank { cleaned }
    return name.takeIf { it.any { c -> !c.isDigit() } } ?: kind
}

/** Distance within which a dragged edge sticks to a snap target. */
internal val SnapThreshold = 18.dp

/** Drag a selected clip past touch slop, or any other clip after a long press. */
internal suspend fun androidx.compose.ui.input.pointer.PointerInputScope.detectClipDrag(
    isSelected: () -> Boolean,
    onDragStart: () -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    onDrag: (Offset) -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false)
    var overSlop = Offset.Zero
    val start =
        if (isSelected()) {
            awaitTouchSlopOrCancellation(down.id) { change, over ->
                change.consume()
                overSlop = over
            }
        } else {
            awaitLongPressOrCancellation(down.id)
        } ?: return@awaitEachGesture
    onDragStart()
    if (overSlop != Offset.Zero) onDrag(overSlop)
    val completed =
        drag(start.id) { change ->
            onDrag(change.positionChange())
            change.consume()
        }
    if (completed) onDragEnd() else onDragCancel()
}

/**
 * Label row with SPEED + FX pills; padded inside the trim ears while selected so the ears
 * never cover the filename. [onMedia] places the row at the top over the visuals (with a soft
 * shadow) instead of centering it.
 */
@Composable
internal fun TimelineClipLabel(
    clipUi: ClipUi,
    onMedia: Boolean,
    modifier: Modifier = Modifier,
) {
    val studio = LocalStudioColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = if (clipUi.selected) 18.dp else 10.dp,
                end = if (clipUi.selected) 18.dp else 6.dp,
                top = if (onMedia) 1.dp else 0.dp,
            ),
    ) {
        Text(
            text = cleanClipLabel(clipUi.label, clipUi.kind),
            style = app.clipforge.core.ui.theme.MonoTimecode.copy(
                // Frames can be bright: a soft shadow keeps the label readable.
                shadow = if (onMedia) Shadow(Color.Black, Offset(1f, 1f), 4f) else null,
            ),
            color = if (onMedia) Color.White.copy(alpha = 0.92f) else Color(0xFFBDBDBD),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (clipUi.speed != 1.0) {
            Spacer0()
            Text(
                "${app.clipforge.core.ui.theme.TimecodeFormat.decimal(clipUi.speed, 2)}×",
                style = TimecodeMicro,
                color = studio.playhead,
                maxLines = 1,
            )
        }
        if (clipUi.effectCount > 0) {
            Spacer0()
            Text(
                if (clipUi.effectCount > 1) "fx×${clipUi.effectCount}" else "fx",
                style = TimecodeMicro,
                color = studio.keyframeDiamond,
                maxLines = 1,
            )
        }
    }
}
