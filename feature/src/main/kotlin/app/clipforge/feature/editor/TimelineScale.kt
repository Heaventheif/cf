package app.clipforge.feature.editor

/** Compose Constraints cannot represent dimensions above ~2^18 px. */
internal const val MAX_TIMELINE_PX = 87_000

/** Shortest clip a trim drag can leave behind. */
private const val MIN_CLIP_US = 100_000L

private fun maxTrimShrinkUs(durationUs: Long): Float =
    (durationUs - MIN_CLIP_US).coerceAtLeast(0L).toFloat()

/** Maps a lane x position (px) to a timeline microsecond position. */
internal fun xPxToUs(xPx: Float, durationUs: Long, pxPerSecondPx: Float): Long =
    ((xPx / pxPerSecondPx) * 1_000_000f).toLong().coerceIn(0L, durationUs)

/** The 10 s floor: short/empty timelines still render ten seconds wide. */
private const val MIN_TIMELINE_SECONDS = 10.0

/**
 * Content width (px) of the timeline for the REQUESTED zoom, capped at [MAX_TIMELINE_PX] (see
 * the P0 note above). One extra second of room is always included after the last clip.
 */
internal fun timelineWidthPx(durationUs: Long, requestedPxPerSecondPx: Float): Float {
    val seconds = (durationUs / 1_000_000.0).coerceAtLeast(MIN_TIMELINE_SECONDS)
    val rawPx = (seconds + 1.0).toFloat() * requestedPxPerSecondPx
    return rawPx.coerceAtMost(MAX_TIMELINE_PX.toFloat())
}

/**
 * The px/second scale every gesture and drawing must use: equal to the requested zoom below
 * the cap, rescaled so the content width is exactly the cap above it (clips keep their
 * relative positions).
 */
internal fun effectivePxPerSecondPx(durationUs: Long, requestedPxPerSecondPx: Float): Float {
    val seconds = (durationUs / 1_000_000.0).coerceAtLeast(MIN_TIMELINE_SECONDS)
    return timelineWidthPx(durationUs, requestedPxPerSecondPx) / (seconds + 1.0).toFloat()
}

/**
 * TASK 1: the trim ears' px→µs conversion, extracted PURE so the zoom-staleness contract is
 * testable on the JVM (the composable cannot be). The scale is read at CALL time from the
 * caller's live [pxPerSecondPx] — the rememberUpdatedState indirection in TimelineClipView
 * guarantees the installed gesture block always converts with the CURRENT zoom, not the one
 * captured when pointerInput was first composed.
 */
internal fun trimPxToUs(px: Float, pxPerSecondPx: Float): Long =
    (px / pxPerSecondPx.coerceAtLeast(0.000001f) * 1_000_000f).toLong()

/**
 * TASK 2 (commit-equals-visual): THE single clamp for a trim drag, used by BOTH the live
 * preview (onDelta) and the commit (onCommit) — the old code clamped only the visual delta
 * and then committed the RAW accumulated pixels, so the committed trim could land far beyond
 * what the user saw.
 * The clamp encodes the model's hard limits in TIMELINE µs:
 *  - start: never left of the timeline origin (−timelineStartUs),
 *           never into the source (−sourceInUs converted through speed),
 *           never leaving less than [MIN_CLIP_US];
 *  - end: never shrinking the clip below [MIN_CLIP_US].
 *
 * @param isStart true for the in-point handle, false for the out-point handle.
 * @param currentDeltaUs the delta accumulated so far (timeline µs).
 * @param dragDeltaUs the NEW drag increment to fold in (timeline µs).
 * @param timelineStartUs the clip's placement (µs).
 * @param durationUs the clip's duration ON THE TIMELINE (µs).
 * @param sourceInUs the clip's in-point in the SOURCE (µs).
 * @param speed the clip's speed (timeline = source / speed).
 * @return the clamped accumulated delta (timeline µs) — the value to display AND to commit.
 */
internal fun clampTrimDelta(
    isStart: Boolean,
    currentDeltaUs: Float,
    dragDeltaUs: Float,
    timelineStartUs: Long,
    durationUs: Long,
    sourceInUs: Long,
    speed: Double,
    /** Source µs left AFTER the out-point (M23: bounds a right-handle drag past the source end). */
    sourceRemainingUs: Long = Long.MAX_VALUE,
): Float {
    val maxShrink = maxTrimShrinkUs(durationUs)
    return if (isStart) {
        // Dragging left eats source head-room and timeline room; both bound the delta. A
        // start trim also never crosses the mid-point (the min-duration floor).
        val maxLeft = minOf(
            timelineStartUs.coerceAtLeast(0L).toFloat(),
            (sourceInUs.coerceAtLeast(0L) / speed.coerceAtLeast(0.01)).toFloat(),
        )
        (currentDeltaUs + dragDeltaUs).coerceIn(-maxLeft, maxShrink)
    } else {
        val safeSpeed = speed.coerceAtLeast(0.01)
        val maxRight = if (sourceRemainingUs == Long.MAX_VALUE) Float.MAX_VALUE
        else (sourceRemainingUs.coerceAtLeast(0L) / safeSpeed).toFloat()
        (currentDeltaUs + dragDeltaUs).coerceIn(-maxShrink, maxRight)
    }
}

/**
 * MAGNETIC TRIM SNAP: snaps the dragged in/out EDGE to the nearest playhead / neighbor-edge
 * target within the pixel threshold, WITHOUT leaving [clampTrimDelta]'s hard bounds — an
 * out-of-bounds snap point is rejected (returns the clamped candidate, no snap).
 *
 * @param candidateDeltaUs the ALREADY-CLAMPED accumulated trim delta (timeline µs).
 * @param snapPointsUs targets: neighbor clip edges + the LIVE playhead (appended at drag time).
 * @return the delta to display AND commit, plus the caught snap point (null = free drag).
 */
internal fun snapTrimDelta(
    isStart: Boolean,
    candidateDeltaUs: Float,
    timelineStartUs: Long,
    durationUs: Long,
    sourceInUs: Long,
    speed: Double,
    snapPointsUs: List<Long>,
    thresholdPx: Float,
    pxPerSecondPx: Float,
    sourceRemainingUs: Long = Long.MAX_VALUE,
): TrimSnap {
    val baseEdgeUs = if (isStart) timelineStartUs else timelineStartUs + durationUs
    val edgeUs = baseEdgeUs + candidateDeltaUs
    val snapped = TimelineSnapper.snap(
        candidateStartUs = edgeUs,
        candidateEndUs = edgeUs,
        snapPointsUs = snapPointsUs,
        thresholdPx = thresholdPx,
        pxPerSecondPx = pxPerSecondPx,
        // Both own edges: snapping the in-handle onto the clip's own start is a no-op trap,
        // and onto its own end is a zero-length trap.
        selfEdgesUs = longArrayOf(timelineStartUs, timelineStartUs + durationUs),
    )
    val snapPoint = snapped.snapPointUs ?: return TrimSnap(candidateDeltaUs, null)
    val delta = snapped.startUs - baseEdgeUs
    val accepted = if (isStart) {
        val maxLeft = minOf(
            timelineStartUs.coerceAtLeast(0L).toFloat(),
            (sourceInUs.coerceAtLeast(0L) / speed.coerceAtLeast(0.01)).toFloat(),
        )
        delta in -maxLeft..maxTrimShrinkUs(durationUs)
    } else {
        val maxRight = if (sourceRemainingUs == Long.MAX_VALUE) Float.MAX_VALUE
        else (sourceRemainingUs.coerceAtLeast(0L) / speed.coerceAtLeast(0.01)).toFloat()
        delta in -maxTrimShrinkUs(durationUs)..maxRight
    }
    return if (accepted) TrimSnap(delta, snapPoint) else TrimSnap(candidateDeltaUs, null)
}

/**
 * One drag event of a trim ear. [rawDeltaUs] is the finger's own travel and must be fed back
 * into the next call; [TrimSnap.deltaUs] is only what to show and commit. Feeding the snapped
 * value back instead glues the edge to the target: every small step is snapped back to it.
 */
internal fun stepTrimDrag(
    isStart: Boolean,
    rawDeltaUs: Float,
    dragDeltaUs: Float,
    timelineStartUs: Long,
    durationUs: Long,
    sourceInUs: Long,
    speed: Double,
    snapPointsUs: List<Long>,
    thresholdPx: Float,
    pxPerSecondPx: Float,
    sourceRemainingUs: Long = Long.MAX_VALUE,
): Pair<Float, TrimSnap> {
    val raw = clampTrimDelta(
        isStart, rawDeltaUs, dragDeltaUs, timelineStartUs, durationUs, sourceInUs, speed,
        sourceRemainingUs,
    )
    return raw to snapTrimDelta(
        isStart, raw, timelineStartUs, durationUs, sourceInUs, speed,
        snapPointsUs, thresholdPx, pxPerSecondPx, sourceRemainingUs,
    )
}

/** Result of [snapTrimDelta]: the delta to display AND commit + the caught guide point. */
internal class TrimSnap(val deltaUs: Float, val snapPointUs: Long?)

/**
 * Scroll offset that keeps [anchorUs] at [anchorScreenPx] from the viewport's left edge at
 * the CURRENT scale — the zoom-anchoring math, extracted pure for JVM tests. Clamping to the
 * caller's layout bounds happens at the call site (ScrollState clamps to maxValue).
 */
internal fun zoomAnchorTargetPx(anchorUs: Long, anchorScreenPx: Float, pxPerSecondPx: Float): Float =
    (anchorUs / 1_000_000f) * pxPerSecondPx - anchorScreenPx

/**
 * The "Fit" zoom level — the px/second that makes the WHOLE project fit the
 * REAL viewport width. Pure + JVM-testable; the old inline computation in EditorScreen used a
 * hardcoded 360f viewport (right for exactly one phone) and silently ignored the label column
 * beside the timeline.
 *
 * @param viewportWidthPx the timeline's own on-screen width (screen minus the track label
 *   column) in px — NOT the window width.
 * @param basePxPerSecond the 1.0× zoom scale (px per second at zoom = 1).
 * @return the fitted zoom MULTIPLIER clamped to the same [0.1, 40] range as the zoom controls.
 */
internal fun fitZoomMultiplier(durationUs: Long, viewportWidthPx: Float, basePxPerSecond: Float): Float {
    if (viewportWidthPx <= 0f || basePxPerSecond <= 0f) return 1f
    val seconds = (durationUs / 1_000_000.0).coerceAtLeast(1.0)
    val fittedPxPerSecond = viewportWidthPx / seconds.toFloat()
    return (fittedPxPerSecond / basePxPerSecond).coerceIn(0.1f, 40f)
}
