package app.clipforge.feature.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Dp
import kotlin.math.max
import kotlinx.coroutines.flow.take

/**
 * While playing, keeps the playhead on screen — but never fights the user's own scrolling.
 * Observes the LIVE position through snapshotFlow (draw-rate changes never recompose).
 */
@Composable
internal fun FollowPlayheadEffect(
    follow: Boolean,
    viewportPx: Int,
    pxPerSecondPx: Float,
    hScroll: androidx.compose.foundation.ScrollState,
    positionProvider: () -> Long,
) {
    LaunchedEffect(follow, viewportPx, pxPerSecondPx) {
        snapshotFlow {
            // 40 px buckets — the same quantization the old recomposition key used.
            ((positionProvider() / 1_000_000f) * pxPerSecondPx / 40f).toInt()
        }.collect {
            if (follow && viewportPx > 0 && !hScroll.isScrollInProgress) {
                val playheadPx = (positionProvider() / 1_000_000f) * pxPerSecondPx
                val left = hScroll.value
                val right = left + viewportPx
                if (playheadPx < left || playheadPx > right - 24f) {
                    hScroll.scrollTo((playheadPx - viewportPx * 0.25f).toInt().coerceAtLeast(0))
                }
            }
        }
    }
}

/**
 * Zoom anchoring: keeps the playhead (if visible) or the view centre at the same screen
 * position while the scale changes. The anchor is captured in the TIME domain once per scale
 * change; the scroll target is re-applied after the new content width lays out (snapshotFlow
 * re-emits hScroll.maxValue), so the pre-layout maxValue can never clamp away part of the
 * target (the old single scrollTo visibly slid the anchored window during a pinch).
 */
@Composable
internal fun ZoomAnchorEffect(
    viewportPx: Int,
    pxPerSecondPx: Float,
    hScroll: androidx.compose.foundation.ScrollState,
    positionProvider: () -> Long,
) {
    var lastScale by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(pxPerSecondPx) {
        val prev = lastScale
        lastScale = pxPerSecondPx
        if (prev > 0f && prev != pxPerSecondPx && viewportPx > 0) {
            // M32: the anchor and the new scale are applied in ONE effect with ONE state change.
            // The old pair of effects ran once with the NEW scale and the OLD anchor (a 1-frame
            // jump during pinch zoom) before restarting with the updated anchor.
            val positionUs = positionProvider()
            val oldPlayheadPx = (positionUs / 1_000_000f) * prev
            val screenX = oldPlayheadPx - hScroll.value
            val anchorTimeUs: Long
            val anchorScreenPx: Float
            if (screenX in 0f..viewportPx.toFloat()) {
                anchorTimeUs = positionUs
                anchorScreenPx = screenX
            } else {
                val centerSeconds = (hScroll.value + viewportPx / 2f) / prev
                anchorTimeUs = (centerSeconds * 1_000_000f).toLong()
                anchorScreenPx = viewportPx / 2f
            }
            // First emission applies immediately (old width may clamp); the second
            // re-applies once the NEW width's maxValue is laid out. Zoom never changes
            // clip timing — only this scroll offset.
            androidx.compose.runtime.snapshotFlow { hScroll.maxValue }.take(2).collect { max ->
                val target = zoomAnchorTargetPx(anchorTimeUs, anchorScreenPx, pxPerSecondPx)
                hScroll.scrollTo(target.toInt().coerceIn(0, max))
            }
        }
    }
}

/**
 * Time ruler of [TimelineView] (tap or drag to seek, TalkBack slider semantics).
 * The ruler is the timeline's PRIMARY seek control; it exposes position, duration, range and a
 * settable value so TalkBack can read AND move the playhead.
 */
@Composable
internal fun TimelineRuler(
    durationUs: Long,
    contentWidth: Dp,
    pxPerSecondPx: Float,
    measurer: TextMeasurer,
    labelColor: Color,
    playheadColor: Color,
    rulerDescription: String,
    positionProvider: () -> Long,
    onSeek: (Long) -> Unit,
    onScrubbing: (Boolean) -> Unit,
) {
    val rulerMaxUs = durationUs.coerceAtLeast(0L)
    // TalkBack progress at 1 s granularity: reading the LIVE render-rate position inside the
    // semantics block would recompose the whole timeline per frame; the quantized derived
    // state bounds the cost.
    val coarsePositionUs by remember {
        androidx.compose.runtime.derivedStateOf {
            positionProvider() / 1_000_000L * 1_000_000L
        }
    }
    Canvas(
        Modifier
            .width(contentWidth)
            .height(RulerHeight)
            .semantics {
                contentDescription = rulerDescription
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = coarsePositionUs.toFloat(),
                    range = 0f..rulerMaxUs.toFloat(),
                )
                // A11y ACTION: TalkBack users can SCRUB the playhead from the ruler
                // (setProgress) instead of only hearing it.
                setProgress { target ->
                    onSeek(target.toLong().coerceIn(0L, rulerMaxUs))
                    true
                }
            }
            .pointerInput(durationUs, pxPerSecondPx) {
                detectTapGestures { offset ->
                    onSeek(xPxToUs(offset.x, durationUs, pxPerSecondPx))
                }
            }
            .pointerInput(durationUs, pxPerSecondPx) {
                // SCRUB during the drag (fast sync-frame seeks), ONE exact seek on release
                // so the final frame is frame-accurate.
                var lastDragSeekUs: Long? = null
                detectDragGestures(
                    onDragStart = { onScrubbing(true) },
                    onDragEnd = {
                        onScrubbing(false)
                        lastDragSeekUs?.let(onSeek)
                    },
                    onDragCancel = { onScrubbing(false) },
                ) { change, _ ->
                    change.consume()
                    val targetUs = xPxToUs(change.position.x, durationUs, pxPerSecondPx)
                    lastDragSeekUs = targetUs
                    onSeek(targetUs)
                }
            }
    ) {
        // Draw-phase read: the playhead moves by redraw only.
        val playheadPx = (positionProvider() / 1_000_000f) * pxPerSecondPx
        drawRuler(durationUs, pxPerSecondPx, measurer, labelColor, playheadColor, playheadPx)
    }
}
