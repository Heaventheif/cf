package app.clipforge.feature.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.clipforge.core.ui.theme.LocalStudioColors
import app.clipforge.core.ui.theme.TimecodeMicro
import kotlin.math.abs
import kotlin.math.roundToInt

/** Callbacks of [TimelineClip] grouped to keep the composable signature small. */
internal data class TimelineClipActions(
    val onSelect: () -> Unit,
    val onMove: (Long) -> Unit,
    val onTrimStart: (Long) -> Unit = {},
    val onTrimEnd: (Long) -> Unit = {},
    /**
     * NO-BLIND-CONTROLS: live seek target (timeline µs) while a trim handle is DRAGGED —
     * the preview scrubs to the would-be new in/out point before anything is committed.
     * Called on every drag delta; the preview's conflated seek path keeps it cheap.
     */
    val onPreviewTrimSeek: (Long) -> Unit = {},
    /** True while a trim-handle drag holds the gesture — SCRUB seeks during, exact on release. */
    val onScrubbing: (Boolean) -> Unit = {},
    val onMoveToTrack: (String) -> Unit = {},
    val onDragActive: (Boolean, String?) -> Unit = { _, _ -> },
    /** Snap guide: the snap point an edge caught, or null when free. */
    val onSnapGuide: (Long?) -> Unit = {},
)

/** Render/environment inputs of [TimelineClip] grouped to keep the composable signature small. */
internal data class TimelineClipOptions(
    /** LIVE playhead — read at drag time so snap targets track the moving playhead without recomposition. */
    val positionProvider: () -> Long = { 0L },
    /** True while the timeline is actively scrolling — gates filmstrip tile decodes (fling guard). */
    val stripScrollBusy: Boolean = false,
    val snapTargetsUs: List<Long> = emptyList(),
    val visuals: TimelineVisuals? = null,
    /** All lanes as (trackId, kind); used by the vertical drag-to-track gesture. */
    val lanes: List<Pair<String, String>> = emptyList(),
    val currentTrackId: String = "",
    val visibleStartPx: Float = 0f,
    val visibleEndPx: Float = Float.MAX_VALUE,
    /** Tiny duration badge once zoomed in. */
    val showDuration: Boolean = false,
    /** Magnetic snapping to the playhead and clip edges; off = fully free dragging. */
    val snapEnabled: Boolean = true,
    /** False for the pinned canvas clip: it can be trimmed but never dragged. */
    val movable: Boolean = true,
)

/** One tappable clip with trim ears, filmstrip/waveform and rich state badges. */
@Composable
internal fun TimelineClip(
    clipUi: ClipUi,
    pxPerSecond: Dp,
    actions: TimelineClipActions,
    options: TimelineClipOptions = TimelineClipOptions(),
) {
    val onSelect = actions.onSelect
    val onMove = actions.onMove
    val onTrimStart = actions.onTrimStart
    val onTrimEnd = actions.onTrimEnd
    val onPreviewTrimSeek = actions.onPreviewTrimSeek
    val onScrubbing = actions.onScrubbing
    val onMoveToTrack = actions.onMoveToTrack
    val onDragActive = actions.onDragActive
    val onSnapGuide = actions.onSnapGuide
    val positionProvider = options.positionProvider
    val stripScrollBusy = options.stripScrollBusy
    val snapTargetsUs = options.snapTargetsUs
    val visuals = options.visuals
    val lanes = options.lanes
    val currentTrackId = options.currentTrackId
    val visibleStartPx = options.visibleStartPx
    val visibleEndPx = options.visibleEndPx
    val showDuration = options.showDuration
    val snapEnabled = options.snapEnabled
    val movable = options.movable
    val studio = LocalStudioColors.current
    val width = pxPerSecond * (clipUi.durationUs / 1_000_000f)
    val height = TrackHeight - 10.dp
    // Snap tick: light haptic once per NEW snap target.
    val haptics = LocalHapticFeedback.current
    // Visual drag/trim offsets and HUD: plain snapshot state owned by the controller (seeded
    // once per clip id). Drags commit ONCE on release; committing per frame would re-add the
    // already-applied delta and flood the undo history.
    val clipState = remember(clipUi.id) { TimelineClipController() }
    val trimStartDeltaUs = clipState.trimStartDeltaUs
    val trimEndDeltaUs = clipState.trimEndDeltaUs
    val netTrimPx = ((trimEndDeltaUs - trimStartDeltaUs) / 1_000_000f) * pxPerSecond.value
    val visualWidth = (width.value + netTrimPx).coerceAtLeast(14f).dp

    // SHORT-CLIP EAR BUDGET (Phase 3): on clips narrower than 56dp the two 20dp ears
    // swallowed the WHOLE body, leaving nothing draggable for a move. Shrink each ear's hit
    // zone so ≥ 24dp of centre body always stays movable (6dp ear floor).
    val earHitWidth = ((visualWidth.value - 24f) / 2f).coerceIn(6f, 28f).dp

    // TASK 1 fix (stale-capture, same class as the trim ears): the move-drag
    // pointerInput below keys on (clipUi.id, timelineStartUs, currentTrackId)
    // — none of which changes on ZOOM, so a zoom change mid-selection kept the
    // OLD pxPerSecond/snapTargetsUs captured in the installed block: drags
    // converted px→µs with the previous zoom scale. rememberUpdatedState gives
    // the installed block live reads; the gesture is never restarted mid-drag.
    val currentPxPerSecond by rememberUpdatedState(pxPerSecond)
    val currentSnapTargetsUs by rememberUpdatedState(snapTargetsUs)
    // Follow-up fix: durationUs and lanes are NOT pointerInput keys either — an
    // end-trim changes only durationUs (the installed block kept snapping the
    // drag to neighbors by the clip's OLD length), and adding/removing a track
    // changes only the lanes list (targetLane kept the stale list).
    val currentDurationUs by rememberUpdatedState(clipUi.durationUs)
    val currentLanes by rememberUpdatedState(lanes)
    val currentSnapEnabled by rememberUpdatedState(snapEnabled)
    val currentSelected by rememberUpdatedState(clipUi.selected)

    val clipLeftPx = with(LocalDensity.current) { (pxPerSecond.toPx() * clipUi.timelineStartUs / 1_000_000f) }
    val clipWidthPx = with(LocalDensity.current) { width.toPx() }
    val clipHeightPx = with(LocalDensity.current) { height.toPx() }
    // Visible part of THIS clip in clip-local pixels.
    val localStart = (visibleStartPx - clipLeftPx).coerceAtLeast(0f)
    val localEnd = (visibleEndPx - clipLeftPx).coerceAtMost(clipWidthPx)

    Box(
        modifier = Modifier
            .offset {
                IntOffset(
                    (pxPerSecond.toPx() *
                        ((clipUi.timelineStartUs + clipState.dragDeltaUs + clipState.trimStartDeltaUs) / 1_000_000f)
                            .coerceAtLeast(0f)).roundToInt(),
                    (5.dp.toPx() + clipState.dragYPx).roundToInt(),
                )
            }
            .width(visualWidth)
            .height(height)
            .clipToBounds()
            // Disabled clips dim hard + get the visibility-off badge — instantly recognizable without
            // opening a panel.
            .alpha(if (clipUi.enabled) 1f else studio.disabledAlpha)
            .background(clipColor(clipUi.kind), RoundedCornerShape(6.dp))
            .border(
                width = if (clipUi.selected) 2.dp else 0.5.dp,
                color = if (clipUi.selected) MaterialTheme.colorScheme.primary
                else if (!clipUi.enabled) MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(6.dp),
            )
            .pointerInput(clipUi.id) {
                detectTapGestures(onTap = { onSelect() })
            }
            // A selected clip drags at once; an unselected one after a long press, so a plain
            // swipe still scrolls the timeline. Not keyed on selection: that would cancel a drag.
            .pointerInput(clipUi.id, clipUi.timelineStartUs, currentTrackId, movable) {
                if (!movable) return@pointerInput
                detectClipDrag(
                    isSelected = { currentSelected },
                    onDragStart = {
                        clipState.beginDrag(
                            selected = currentSelected,
                            haptics = haptics,
                            kind = clipUi.kind,
                            onDragActive = onDragActive,
                            onSnapGuide = onSnapGuide,
                        )
                    },
                    onDragEnd = {
                        clipState.endDrag(
                            selected = currentSelected,
                            lanes = currentLanes,
                            currentTrackId = currentTrackId,
                            kind = clipUi.kind,
                            lanePx = TrackHeight.toPx(),
                            onSelect = onSelect,
                            onMoveToTrack = onMoveToTrack,
                            onMove = onMove,
                            onDragActive = onDragActive,
                            onSnapGuide = onSnapGuide,
                        )
                    },
                    onDragCancel = {
                        clipState.cancelDrag(onDragActive = onDragActive, onSnapGuide = onSnapGuide)
                    },
                ) { dragAmount ->
                    // Read the zoom/duration through the rememberUpdatedState indirection ABOVE
                    // (live at drag time) so a zoom change mid-selection uses the new scale.
                    clipState.dragBy(
                        dragAmount = dragAmount,
                        clipStartUs = clipUi.timelineStartUs,
                        durationUs = currentDurationUs,
                        pxPerSecondPx = currentPxPerSecond.toPx(),
                        snapPointsUs =
                            if (currentSnapEnabled) currentSnapTargetsUs + positionProvider()
                            else emptyList(),
                        thresholdPx = SnapThreshold.toPx(),
                        haptics = haptics,
                        onSnapGuide = onSnapGuide,
                    )
                }
            },
    ) {
        clipUi.sourceUri?.let { uri ->
            ClipMediaContent(
                clipUi = clipUi,
                visuals = visuals,
                uri = uri,
                clipWidthPx = clipWidthPx,
                clipHeightPx = clipHeightPx,
                localStart = localStart,
                localEnd = localEnd,
                stripScrollBusy = stripScrollBusy,
            )
        }
        ClipBadgesLayer(
            clipUi = clipUi,
            showDuration = showDuration,
            clipWidthPx = clipWidthPx,
            studio = studio,
        )
        if (clipUi.selected) {
            // Trim ears: invisible 20dp touch targets with sleek 9dp pill ears + a grip
            // notch inside. TASK 1: conversion goes through the PURE trimPxToUs with the LIVE
            // pxPerSecond (the composable recomposes on zoom) — the gesture block reads the
            // lambdas through rememberUpdatedState, so a zoom change mid-selection is honored.
            val currentPxPerSecondTrim by rememberUpdatedState(pxPerSecond)
            val trimPxPerSecondPx = with(LocalDensity.current) { currentPxPerSecondTrim.toPx() }
            // Snap threshold (px) resolved ONCE in the density scope.
            val trimSnapThresholdPx = with(LocalDensity.current) { SnapThreshold.toPx() }
            TrimHandle(
                alignLeft = true,
                hitWidth = earHitWidth,
                onScrubbing = onScrubbing,
                onDelta = { deltaPx ->
                    // ONE clamp+snap for the visual AND the commit: the stored value is what
                    // the preview shows AND what onCommit sends.
                    clipState.dragTrim(
                        isStart = true,
                        dragPx = deltaPx,
                        clipUi = clipUi,
                        pxPerSecondPx = trimPxPerSecondPx,
                        snapPointsUs =
                            if (currentSnapEnabled) currentSnapTargetsUs + positionProvider()
                            else emptyList(),
                        thresholdPx = trimSnapThresholdPx,
                        haptics = haptics,
                        onSnapGuide = onSnapGuide,
                    )
                    // Live scrub: the preview shows the frame at the would-be new in-point.
                    onPreviewTrimSeek((clipUi.timelineStartUs + clipState.trimStartDeltaUs).toLong())
                },
                onReset = {
                    clipState.resetTrim(isStart = true, onSnapGuide = onSnapGuide)
                },
                onCommit = { _ ->
                    val committed = clipState.commitTrim(isStart = true, onSnapGuide = onSnapGuide)
                    // One EXACT seek to the released edge — the drag itself only scrubbed.
                    onPreviewTrimSeek((clipUi.timelineStartUs + committed).toLong())
                    if (abs(committed) > 50_000L) onTrimStart(committed.toLong())
                },
            )
            TrimHandle(
                alignLeft = false,
                hitWidth = earHitWidth,
                onScrubbing = onScrubbing,
                onDelta = { deltaPx ->
                    // ONE clamp+snap for the visual AND the commit — see the start handle above.
                    clipState.dragTrim(
                        isStart = false,
                        dragPx = deltaPx,
                        clipUi = clipUi,
                        pxPerSecondPx = trimPxPerSecondPx,
                        snapPointsUs =
                            if (currentSnapEnabled) currentSnapTargetsUs + positionProvider()
                            else emptyList(),
                        thresholdPx = trimSnapThresholdPx,
                        haptics = haptics,
                        onSnapGuide = onSnapGuide,
                    )
                    // Live scrub: the preview shows the frame at the would-be new out-point.
                    onPreviewTrimSeek(
                        (clipUi.timelineStartUs + clipUi.durationUs + clipState.trimEndDeltaUs).toLong(),
                    )
                },
                onReset = {
                    clipState.resetTrim(isStart = false, onSnapGuide = onSnapGuide)
                },
                onCommit = { _ ->
                    val committed = clipState.commitTrim(isStart = false, onSnapGuide = onSnapGuide)
                    // One EXACT seek to the released edge — the drag itself only scrubbed.
                    onPreviewTrimSeek(
                        (clipUi.timelineStartUs + clipUi.durationUs + committed).toLong(),
                    )
                    if (abs(committed) > 50_000L) onTrimEnd(committed.toLong())
                },
            )
        }
        // Trim HUD (Phase 3): floating time + delta pill while a trim ear drags — the drag
        // is never blind and the snap point is readable at a glance.
        clipState.trimHudText?.let { hud ->
            Text(
                hud,
                style = TimecodeMicro,
                color = Color.White,
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 2.dp)
                    .background(
                        Color.Black.copy(alpha = 0.55f),
                        RoundedCornerShape(3.dp),
                    )
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            )
        }
    }
}
