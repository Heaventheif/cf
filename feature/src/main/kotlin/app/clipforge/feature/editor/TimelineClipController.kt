package app.clipforge.feature.editor

import androidx.compose.foundation.gestures.drag
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Gesture state + logic of one [TimelineClip]: visual drag offsets, snap tracking, trim-ear
 * deltas and the trim HUD text. Snapshot state lives here so the composable stays small while
 * recomposition still observes every value it draws.
 */
internal class TimelineClipController {
    var dragDeltaUs by mutableFloatStateOf(0f)
    var rawDragUs by mutableFloatStateOf(0f)
    var dragYPx by mutableFloatStateOf(0f)
    var lastSnapPointUs by mutableStateOf<Long?>(null)
    var trimStartDeltaUs by mutableFloatStateOf(0f)
    var trimEndDeltaUs by mutableFloatStateOf(0f)
    var trimStartRawUs by mutableFloatStateOf(0f)
    var trimEndRawUs by mutableFloatStateOf(0f)
    var trimHudText by mutableStateOf<String?>(null)
    var lastTrimSnapPointUs by mutableStateOf<Long?>(null)

    /** Nearest compatible lane in the drag direction (never an incompatible kind). */
    private fun targetLane(
        lanes: List<Pair<String, String>>,
        currentTrackId: String,
        kind: String,
        laneDelta: Int,
    ): Pair<String, String>? {
        if (laneDelta == 0) return null
        val currentIndex = lanes.indexOfFirst { it.first == currentTrackId }
        if (currentIndex < 0) return null
        val step = if (laneDelta > 0) 1 else -1
        var result: Pair<String, String>? = null
        var i = currentIndex + step
        var travelled = 1
        while (i in lanes.indices && travelled <= abs(laneDelta)) {
            if (laneCompatible(kind, lanes[i].second)) result = lanes[i]
            i += step
            travelled++
        }
        return result
    }

    fun beginDrag(
        selected: Boolean,
        haptics: androidx.compose.ui.hapticfeedback.HapticFeedback,
        kind: String,
        onDragActive: (Boolean, String?) -> Unit,
        onSnapGuide: (Long?) -> Unit,
    ) {
        if (!selected) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
        dragDeltaUs = 0f; rawDragUs = 0f; dragYPx = 0f
        lastSnapPointUs = null
        onDragActive(true, kind); onSnapGuide(null)
    }

    fun dragBy(
        dragAmount: Offset,
        clipStartUs: Long,
        durationUs: Long,
        pxPerSecondPx: Float,
        snapPointsUs: List<Long>,
        thresholdPx: Float,
        haptics: androidx.compose.ui.hapticfeedback.HapticFeedback,
        onSnapGuide: (Long?) -> Unit,
    ) {
        dragYPx += dragAmount.y
        rawDragUs += dragAmount.x / pxPerSecondPx * 1_000_000f
        // Snap the dragged clip's START or END to the playhead or another clip's edge when it
        // gets close — via the pure TimelineSnapper. The dragged clip's own edges are never
        // snap targets (the shared target list may contain them; the snapper filters by value).
        val candidate = (clipStartUs + rawDragUs).coerceAtLeast(0f)
        val snapped = TimelineSnapper.snap(
            candidateStartUs = candidate,
            candidateEndUs = candidate + durationUs,
            snapPointsUs = snapPointsUs,
            thresholdPx = thresholdPx,
            pxPerSecondPx = pxPerSecondPx,
            selfEdgesUs = longArrayOf(clipStartUs, clipStartUs + durationUs),
        )
        dragDeltaUs = snapped.startUs - clipStartUs
        // Snap guide + one light tick per NEW snap.
        val point = snapped.snapPointUs
        if (point != lastSnapPointUs) {
            if (point != null) {
                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            }
            lastSnapPointUs = point
        }
        onSnapGuide(point)
    }

    fun endDrag(
        selected: Boolean,
        lanes: List<Pair<String, String>>,
        currentTrackId: String,
        kind: String,
        lanePx: Float,
        onSelect: () -> Unit,
        onMoveToTrack: (String) -> Unit,
        onMove: (Long) -> Unit,
        onDragActive: (Boolean, String?) -> Unit,
        onSnapGuide: (Long?) -> Unit,
    ) {
        val delta = dragDeltaUs.toLong()
        val laneDelta = if (lanePx > 0f) (dragYPx / lanePx).roundToInt() else 0
        val target = targetLane(lanes, currentTrackId, kind, laneDelta)
        dragDeltaUs = 0f
        rawDragUs = 0f
        dragYPx = 0f
        lastSnapPointUs = null
        onDragActive(false, null)
        onSnapGuide(null)
        if (!selected) onSelect()
        if (target != null) {
            onMoveToTrack(target.first)
            // M23: a diagonal drag keeps its horizontal movement too (it used to be silently
            // dropped whenever the pointer crossed a lane).
            if (abs(delta) > 50_000L) onMove(delta)
        } else if (abs(delta) > 50_000L) {
            onMove(delta)
        }
    }

    fun cancelDrag(onDragActive: (Boolean, String?) -> Unit, onSnapGuide: (Long?) -> Unit) {
        dragDeltaUs = 0f; rawDragUs = 0f; dragYPx = 0f
        lastSnapPointUs = null
        onDragActive(false, null); onSnapGuide(null)
    }

    /** Clamp → magnetic snap → HUD/guide/haptic, ONE path for both trim ears. */
    fun dragTrim(
        isStart: Boolean,
        dragPx: Float,
        clipUi: ClipUi,
        pxPerSecondPx: Float,
        snapPointsUs: List<Long>,
        thresholdPx: Float,
        haptics: androidx.compose.ui.hapticfeedback.HapticFeedback,
        onSnapGuide: (Long?) -> Unit,
    ) {
        val (raw, snap) = stepTrimDrag(
            isStart = isStart,
            rawDeltaUs = if (isStart) trimStartRawUs else trimEndRawUs,
            dragDeltaUs = trimPxToUs(dragPx, pxPerSecondPx).toFloat(),
            timelineStartUs = clipUi.timelineStartUs,
            durationUs = clipUi.durationUs,
            sourceInUs = clipUi.sourceInUs,
            speed = clipUi.speed,
            snapPointsUs = snapPointsUs,
            thresholdPx = thresholdPx,
            pxPerSecondPx = pxPerSecondPx,
            sourceRemainingUs = clipUi.sourceRemainingUs,
        )
        if (isStart) {
            trimStartRawUs = raw
            trimStartDeltaUs = snap.deltaUs
        } else {
            trimEndRawUs = raw
            trimEndDeltaUs = snap.deltaUs
        }
        // One light tick per NEW snap catch (silent while sliding along one target).
        if (snap.snapPointUs != lastTrimSnapPointUs) {
            if (snap.snapPointUs != null) {
                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            }
            lastTrimSnapPointUs = snap.snapPointUs
        }
        onSnapGuide(snap.snapPointUs)
        val edgeUs = (if (isStart) clipUi.timelineStartUs
            else clipUi.timelineStartUs + clipUi.durationUs) + snap.deltaUs
        trimHudText = formatTimeUs(edgeUs.toLong()) +
            " " + java.lang.String.format("%+.1fs", snap.deltaUs / 1_000_000f)
    }

    fun resetTrim(isStart: Boolean, onSnapGuide: (Long?) -> Unit) {
        if (isStart) {
            trimStartDeltaUs = 0f
            trimStartRawUs = 0f
        } else {
            trimEndDeltaUs = 0f
            trimEndRawUs = 0f
        }
        clearTrimHud(onSnapGuide)
    }

    /**
     * Commits EXACTLY the clamped value the user saw (the stored state), not the raw
     * accumulated pixel delta; resets the ear state and clears the HUD.
     */
    fun commitTrim(isStart: Boolean, onSnapGuide: (Long?) -> Unit): Float {
        val committed = if (isStart) trimStartDeltaUs else trimEndDeltaUs
        if (isStart) {
            trimStartDeltaUs = 0f
            trimStartRawUs = 0f
        } else {
            trimEndDeltaUs = 0f
            trimEndRawUs = 0f
        }
        clearTrimHud(onSnapGuide)
        return committed
    }

    private fun clearTrimHud(onSnapGuide: (Long?) -> Unit) {
        trimHudText = null
        lastTrimSnapPointUs = null
        onSnapGuide(null)
    }
}
