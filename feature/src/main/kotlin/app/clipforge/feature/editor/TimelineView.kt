package app.clipforge.feature.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.clipforge.core.ui.theme.LocalStudioColors
import app.clipforge.feature.R
import kotlin.math.max

/** Callbacks of [TimelineView] grouped to keep the composable signature small. */
class TimelineActions(
    val onSeek: (Long) -> Unit,
    val onSelectClip: (String?) -> Unit,
    val onMoveClip: (String, Long) -> Unit,
    /** Edge-handle trim: deltas in µs relative to the clip's current in/out. */
    val onTrimClip: (String, Long, Long) -> Unit = { _, _, _ -> },
    /** Live scrub target while a timeline trim handle is dragged (no commit yet). */
    val onPreviewTrimSeek: (Long) -> Unit = {},
    /**
     * SCRUB SEEKS: true while a ruler drag or trim-handle drag holds the gesture — the
     * caller switches the preview to fast sync-frame seeks during the drag and back to
     * exact seeks on release (see EditorScreen -> viewModel.scrubbing).
     */
    val onScrubbing: (Boolean) -> Unit = {},
    /** Drag a clip vertically onto another compatible track. */
    val onMoveClipToTrack: (String, String) -> Unit = { _, _ -> },
    /**
     * P1-C pinch zoom: invoked with the incremental scale factor while the user pinches the
     * timeline. Zoom NEVER changes clip timing — it only changes the px/second scale the caller
     * feeds back via [pxPerSecond].
     */
    val onPinchZoom: (Float) -> Unit = {},
)

/** Display options of [TimelineView] grouped to keep the composable signature small. */
data class TimelineOptions(
    val follow: Boolean = false,
    /** Visual data (thumbnails / waveform peaks); null = text-only lanes. */
    val visuals: TimelineVisuals? = null,
    /** Tiny duration badges on clips once zoomed in. */
    val showClipDurations: Boolean = false,
    /** Magnetic snapping while dragging or trimming clips. */
    val snapEnabled: Boolean = true,
)

/**
 * Compact multi-track timeline: a time ruler, one lane per
 * track with tappable + draggable clips, and a playhead. Lanes COMPATIBLE with the vertically
 * dragged clip highlight subtly so a cross-track drop is visible before release.
 */
@Composable
fun TimelineView(
    tracks: List<TrackLane>,
    clips: List<ClipUi>,
    durationUs: Long,
    /**
     * LIVE playhead (µs) — call inside DRAW scopes and gesture lambdas only: the read is
     * snapshot-observed, so playback moves the playhead by REDRAW, without recomposing the
     * timeline, the clip row or the shared snap-target list (the 20 Hz storm).
     */
    positionProvider: () -> Long,
    actions: TimelineActions,
    modifier: Modifier = Modifier,
    pxPerSecond: Dp = 60.dp,
    options: TimelineOptions = TimelineOptions(),
) {
    val onSeek = actions.onSeek
    val onSelectClip = actions.onSelectClip
    val onMoveClip = actions.onMoveClip
    val onTrimClip = actions.onTrimClip
    val onPreviewTrimSeek = actions.onPreviewTrimSeek
    val onScrubbing = actions.onScrubbing
    val onMoveClipToTrack = actions.onMoveClipToTrack
    val onPinchZoom = actions.onPinchZoom
    val follow = options.follow
    val visuals = options.visuals
    val showClipDurations = options.showClipDurations
    val snapEnabled = options.snapEnabled
    val density = LocalDensity.current
    val studio = LocalStudioColors.current
    val hScroll = rememberScrollState()
    val vScroll = rememberScrollState()
    // Compose Constraints cannot represent a dimension above ~2^18 px, so the content width is
    // capped at MAX_TIMELINE_PX and the time->px mapping is rescaled to the capped width;
    // scrolling and every gesture use the same mapping.
    val timelineWidth: Dp = with(density) {
        timelineWidthPx(durationUs, pxPerSecond.toPx()).toDp()
    }
    val effectivePxPerSecond: Dp = with(density) {
        effectivePxPerSecondPx(durationUs, pxPerSecond.toPx()).toDp()
    }
    val contentWidth: Dp = timelineWidth + TrailingScrollRoom
    val measurer = rememberTextMeasurer()
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    // TalkBack description for the seek ruler.
    val rulerDescription = stringResource(R.string.timeline_ruler_seek)
    // TalkBack description for the tap-to-clear lane background (Phase 4 U2).
    val laneClearDescription = stringResource(R.string.timeline_lane_clear_selection)
    // Functional colors from the studio palette, not the overloaded Material tertiary (which
    // equaled primary).
    val playheadColor = studio.playhead
    val snapGuideColor = studio.snapGuide
    val dividerColor = MaterialTheme.colorScheme.outlineVariant
    val groupDividerColor = studio.laneGroupDivider
    // Lane tints come from the studio palette: the same two steps in light and dark themes.
    val laneColorA = studio.laneA
    val laneColorB = studio.laneB
    var viewportPx by remember { mutableIntStateOf(0) }
    val pxPerSecondPx = with(density) { effectivePxPerSecond.toPx() }

    FollowPlayheadEffect(follow, viewportPx, pxPerSecondPx, hScroll, positionProvider)
    ZoomAnchorEffect(viewportPx, pxPerSecondPx, hScroll, positionProvider)

    // Which part of the content is on screen (quantized to 256 px so the
    // filmstrips only re-plan their tiles every so often, not per pixel).
    val visibleChunk by remember { derivedStateOf { hScroll.value / VISIBLE_CHUNK_PX } }
    val visibleStartPx = max(0, (visibleChunk - 1) * VISIBLE_CHUNK_PX).toFloat()
    val visibleEndPx = ((visibleChunk + 1) * VISIBLE_CHUNK_PX + viewportPx + VISIBLE_CHUNK_PX).toFloat()
    // Fling guard signal: true while the horizontal scroll animates (drag or fling) — filmstrip
    // tile decodes wait out one quiet window so flung-past tiles never reach the decoder.
    val stripScrollBusy by remember { derivedStateOf { hScroll.isScrollInProgress } }

    // The clip currently dragged vertically: its lane renders above the
    // others, and its KIND drives the compatible-lane highlight.
    var draggingTrackId by remember { mutableStateOf<String?>(null) }
    var draggingKind by remember { mutableStateOf<String?>(null) }
    // Snap guide: the snap point the dragged clip's edge caught — a vertical highlight line across
    // the ruler and every lane while the drag holds it; null when the clip is free.
    var snapGuideUs by remember { mutableStateOf<Long?>(null) }

    // The timeline is always LTR: timecodes and clip placement flow
    // left→right even when the app runs in Arabic/RTL.
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalLayoutDirection provides
            androidx.compose.ui.unit.LayoutDirection.Ltr,
    ) {
        if (tracks.isEmpty()) {
            Text(
                stringResource(R.string.timeline_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = modifier.padding(8.dp),
            )
            return@CompositionLocalProvider
        }
        val lanes = tracks.map { it.trackId to it.kind }
        Row(modifier = modifier.fillMaxWidth().verticalScroll(vScroll)) {
            // ONE horizontal scroller: ruler + every lane + playhead
            Box(
                Modifier
                    .weight(1f)
                    // Keeps the first clip clear of the screen edge and its back gesture.
                    .padding(start = TimelineStartInset)
                    .onSizeChanged { viewportPx = it.width }
                    .pinchToZoom { factor -> onPinchZoom(factor) }
                    .horizontalScroll(hScroll)
            ) {
                Box(Modifier.width(contentWidth)) {
                    Column(Modifier.width(contentWidth)) {
                        // Time ruler (tap or drag to seek).
                        TimelineRuler(
                            durationUs = durationUs,
                            contentWidth = contentWidth,
                            pxPerSecondPx = pxPerSecondPx,
                            measurer = measurer,
                            labelColor = labelColor,
                            playheadColor = playheadColor,
                            rulerDescription = rulerDescription,
                            positionProvider = positionProvider,
                            onSeek = onSeek,
                            onScrubbing = onScrubbing,
                        )
                        // Snap targets for EVERY clip's edges on any track — ONE list per
                        // recomposition (TimelineClip's snapper excludes the dragged clip itself by
                        // id). The LIVE playhead is appended at drag time by TimelineClip, so this
                        // list never changes during playback (it used to rebuild every 20 Hz tick).
                        val sharedSnapTargets = remember(clips) {
                            buildList {
                                clips.forEach { other ->
                                    add(other.timelineStartUs)
                                    add(other.timelineStartUs + other.durationUs)
                                }
                            }
                        }
                        // The clip the canvas is pinned to: one lookup for the whole lane tree
                        // (it does not depend on the track, so it is not redone per track).
                        val canvasClipId = remember(clips) {
                            clips
                                .filter { it.kind == "video" || it.kind == "image" }
                                .minByOrNull { it.timelineStartUs }
                                ?.id
                        }
                        tracks.forEachIndexed { index, track ->
                            val groupEnd = tracks.getOrNull(index + 1)?.kind != track.kind
                            val laneBg = if (index % 2 == 0) laneColorA else laneColorB
                            val compatible = draggingKind?.let { laneCompatible(it, track.kind) } == true
                            // Stable lane identity: without key(trackId) a track insertion
                            // or removal shifted slot indices and destroyed EVERY lane's
                            // remember state (filmstrip caches included).
                            key(track.trackId) {
                            Box(
                                Modifier
                                    .width(contentWidth)
                                    .height(TrackHeight)
                                    .zIndex(if (draggingTrackId == track.trackId) 5f else 0f)
                                    .drawBehind {
                                        drawRect(laneBg)
                                        if (compatible && track.trackId != draggingTrackId) {
                                            // Subtle accent tint: a drop target lane.
                                            drawRect(studio.playhead.copy(alpha = 0.07f))
                                        }
                                        drawLine(
                                            color = if (groupEnd) groupDividerColor else dividerColor,
                                            start = Offset(0f, size.height),
                                            end = Offset(size.width, size.height),
                                            strokeWidth = if (groupEnd) 2f else 1f,
                                        )
                                    }
                                    // Tapping empty lane space clears the selection.
                                    // The lane is tappable but was a silent
                                    // drawBehind Box — now a labelled "clear selection" button
                                    // for screen readers.
                                    .semantics { contentDescription = laneClearDescription }
                                    .pointerInput(Unit) { detectTapGestures { onSelectClip(null) } }
                            ) {
                                // Phase 4.2 VIRTUALIZATION: only clips whose pixel span
                                // intersects the visible window (with the same ±chunk margin
                                // the filmstrips use) are composed in the Compose tree — an
                                // hour-long timeline no longer mounts every TimelineClip
                                // subtree at once (2,400+ mounted subtrees before). The whole
                                // lane stays mounted while one of its clips is DRAGGED: a
                                // mid-drag unmount would cancel the gesture.
                                val laneClips = clips.filter { it.trackId == track.trackId }
                                val mountedClips =
                                    if (draggingTrackId == track.trackId) laneClips
                                    else laneClips.filter { c ->
                                        val startPx = (c.timelineStartUs / 1_000_000f) * pxPerSecondPx
                                        val endPx =
                                            ((c.timelineStartUs + c.durationUs) / 1_000_000f) * pxPerSecondPx
                                        endPx >= visibleStartPx && startPx <= visibleEndPx
                                    }
                                mountedClips.forEach { clipUi ->
                                    // Stable clip identity: clips enter/leave the viewport as
                                    // the lane scrolls; without key(id) Compose shifted slot
                                    // indices and destroyed/recreated the remember(id) state
                                    // (dragDeltaUs, filmstrip tile caches) of every SURVIVING
                                    // clip on each viewport change.
                                    key(clipUi.id) {
                                    // Snap targets: every other clip's start/end on ANY
                                    // Track + the playhead. ONE list shared by every clip —
                                    // the per-clip buildList was O(clips²) on every recomposition
                                    // (during drags this ran per frame per clip).
                                    val snapTargets = sharedSnapTargets
                                    // Hidden lanes render dimmed: excluded from preview/export.
                                    // fillMaxSize keeps the offset clip inside its parent's bounds (hit-testing).
                                    Box(Modifier.fillMaxSize().alpha(if (track.hidden) 0.35f else 1f)) {
                                        TimelineClip(
                                            clipUi = clipUi,
                                            pxPerSecond = effectivePxPerSecond,
                                            actions = TimelineClipActions(
                                                onSelect = { onSelectClip(clipUi.id) },
                                                onMove = { totalDeltaUs ->
                                                    onMoveClip(clipUi.id, clipUi.timelineStartUs + totalDeltaUs)
                                                },
                                                onTrimStart = { deltaUs -> onTrimClip(clipUi.id, deltaUs, 0L) },
                                                onTrimEnd = { deltaUs -> onTrimClip(clipUi.id, 0L, deltaUs) },
                                                onPreviewTrimSeek = onPreviewTrimSeek,
                                                onScrubbing = onScrubbing,
                                                onMoveToTrack = { targetId ->
                                                    onMoveClipToTrack(clipUi.id, targetId)
                                                },
                                                onDragActive = { active, kind ->
                                                    draggingTrackId = if (active) track.trackId else null
                                                    draggingKind = if (active) kind else null
                                                },
                                                onSnapGuide = { snapGuideUs = it },
                                            ),
                                            options = TimelineClipOptions(
                                                positionProvider = positionProvider,
                                                stripScrollBusy = stripScrollBusy,
                                                snapTargetsUs = snapTargets,
                                                visuals = visuals,
                                                lanes = lanes,
                                                currentTrackId = track.trackId,
                                                visibleStartPx = visibleStartPx,
                                                visibleEndPx = visibleEndPx,
                                                showDuration = showClipDurations,
                                                snapEnabled = snapEnabled,
                                                movable = clipUi.id != canvasClipId,
                                            ),
                                        )
                                    }
                                    }
                                }
                            }
                            }
                        }
                    }
                    // Playhead: ONE line + scrubber cap across ruler and lanes — drawn from the
                    // LIVE position inside the draw scope (playback = redraw, not recomposition).
                    Canvas(Modifier.matchParentSize()) {
                        val playheadPx = (positionProvider() / 1_000_000f) * pxPerSecondPx
                        drawLine(
                            color = playheadColor,
                            start = Offset(playheadPx, 0f),
                            end = Offset(playheadPx, size.height),
                            strokeWidth = 2.dp.toPx(),
                        )
                        // Scrubber cap: inverted pentagon on top
                        // of the ruler so the playhead LOOKS draggable.
                        val capW = 12.dp.toPx()
                        val capH = 8.dp.toPx()
                        val cx = playheadPx
                        val path = Path().apply {
                            moveTo(cx - capW / 2f, 0f)
                            lineTo(cx + capW / 2f, 0f)
                            lineTo(cx + capW / 2f, capH * 0.55f)
                            lineTo(cx, capH)
                            lineTo(cx - capW / 2f, capH * 0.55f)
                            close()
                        }
                        drawPath(path, color = playheadColor)
                    }
                    // Snap guide: where the dragged clip caught a playhead/edge target — drawn ABOVE the lanes
                    // (last child) in the DISTINCT studio snap-guide color.
                    snapGuideUs?.let { guideUs ->
                        val guidePx = (guideUs / 1_000_000f) * pxPerSecondPx
                        Canvas(Modifier.matchParentSize()) {
                            drawLine(
                                color = snapGuideColor,
                                start = Offset(guidePx, 0f),
                                end = Offset(guidePx, size.height),
                                strokeWidth = 2.dp.toPx(),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Two-finger pinch that does NOT interfere with one-finger scrolling: it only consumes pointer
 * changes once a second finger is down, so the scroller (and the clips' own gestures) keep
 * working normally with a single finger.
 */
private fun Modifier.pinchToZoom(onZoom: (Float) -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var prevDistance = 0f
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val pressed = event.changes.filter { it.pressed }
            if (pressed.size >= 2) {
                val d = (pressed[0].position - pressed[1].position).getDistance()
                if (prevDistance > 0f && d > 0f) onZoom(d / prevDistance)
                prevDistance = d
                event.changes.forEach { it.consume() }
            } else {
                prevDistance = 0f
            }
        } while (event.changes.any { it.pressed })
    }
}

/** Can a clip of [clipKind] be dropped on a lane of [laneKind]? */
internal fun laneCompatible(clipKind: String, laneKind: String): Boolean = when (clipKind) {
    "video", "image" -> laneKind == "video"
    "audio" -> laneKind == "audio"
    "overlay" -> laneKind == "overlay"
    "text", "subtitle" -> laneKind == "text" || laneKind == "subtitle"
    else -> false
}

private const val VISIBLE_CHUNK_PX = 256
private val TrailingScrollRoom = 160.dp

internal val TrackHeight = 56.dp
internal val RulerHeight = 22.dp

internal val TimelineStartInset = 16.dp
