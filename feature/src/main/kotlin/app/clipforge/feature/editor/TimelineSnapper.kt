package app.clipforge.feature.editor

import kotlin.math.abs

/**
 * Pure timeline snap engine, extracted from TimelineClip's local `snapStart` helper so the
 * decision logic is unit-testable on the JVM — exactly like TimelineScale owns the px↔time
 * math.
 */
internal object TimelineSnapper {

    /** Snap decision: the adjusted clip start plus the point that caught it. */
    data class Snap(
        /** New clip start (µs) — equals the raw candidate when nothing snapped. */
        val startUs: Float,
        /**
         * The snap point an edge caught (µs) — where the guide line is drawn; null when the clip is
         * free (no snap within the threshold).
         */
        val snapPointUs: Long?,
    )

    /**
     * Snaps a dragged clip to the nearest of [snapPointsUs].
     * @param candidateStartUs the clip's un-snapped candidate START (µs).
     * @param candidateEndUs the clip's un-snapped candidate END (µs) — the trailing edge also snaps (an end meeting a neighbour's start).
     * @param thresholdPx snap radius in PIXELS (spec §6.3: 18dp worth of time).
     * @param pxPerSecondPx current timeline scale in px per second — converts the px threshold into timeline µs (zoom-aware).
     * @param selfEdgesUs the dragged clip's OWN start/end (µs) — skipped as targets, so a clip can
     * never snap to its current position (a self-snap would fire on every drag frame and glue the
     * clip in place). The shared snap list may include them; they are filtered here.
     * @return the adjusted start plus the winning snap point (null = free).
     */
    fun snap(
        candidateStartUs: Float,
        candidateEndUs: Float,
        snapPointsUs: List<Long>,
        thresholdPx: Float,
        pxPerSecondPx: Float,
        selfEdgesUs: LongArray = LongArray(0),
    ): Snap {
        if (snapPointsUs.isEmpty() || pxPerSecondPx <= 0f) return Snap(candidateStartUs, null)
        val thresholdUs = thresholdPx / pxPerSecondPx * 1_000_000f
        if (thresholdUs <= 0f) return Snap(candidateStartUs, null)

        var bestStart = candidateStartUs
        var bestPoint: Long? = null
        var bestDist = thresholdUs          // strict "<" — no snap at exactly the radius
        for (t in snapPointsUs) {
            if (t in selfEdgesUs) continue   // the dragged clip's own edges are never targets
            // Leading edge: the clip's start lands on t.
            val dStart = abs(candidateStartUs - t)
            if (dStart < bestDist) {
                bestDist = dStart
                bestStart = t.toFloat()
                bestPoint = t
            }
            // Trailing edge: the clip's END lands on t — the whole clip
            // shifts by the same amount so the edge sits exactly on it.
            val dEnd = abs(candidateEndUs - t)
            if (dEnd < bestDist) {
                bestDist = dEnd
                bestStart = candidateStartUs + (t - candidateEndUs)
                bestPoint = t
            }
        }
        return Snap(bestStart, bestPoint)
    }
}
