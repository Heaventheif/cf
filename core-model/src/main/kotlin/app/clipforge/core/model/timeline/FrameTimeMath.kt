package app.clipforge.core.model.timeline

/**
 * FrameTimeMath: ONE central, tested frame↔time mapping shared by the editor UI (one-frame
 * trims, moves, prev/next frame) so every frame-level edit changes timing by EXACTLY one frame
 * at the active project frame rate — regardless of the timeline zoom level (zoom is a pure
 * view transform).
 */
object FrameTimeMath {

    const val MICROS_PER_SECOND = 1_000_000L

    /**
     * Exact duration of one frame in µs for a rational rate (e.g. fps = 30000/1001 for NTSC
     * 29.97). Denominator defaults to 1.
     */
    fun frameDurationUs(fpsNum: Int, fpsDen: Int = 1): Long {
        require(fpsNum > 0 && fpsDen > 0) { "fps must be positive: $fpsNum/$fpsDen" }
        // ceil(1e6 * den / num) — the smallest whole-µs period that never
        // steps past a frame boundary.
        return -Math.floorDiv(-MICROS_PER_SECOND * fpsDen, fpsNum.toLong())
    }

    /** Frame index containing [timeUs] (floor semantics), never negative. */
    fun frameIndexAt(timeUs: Long, fpsNum: Int, fpsDen: Int = 1): Long {
        require(fpsNum > 0 && fpsDen > 0)
        if (timeUs <= 0) return 0
        return Math.floorDiv(timeUs * fpsNum, MICROS_PER_SECOND * fpsDen)
    }

    /** First µs of frame [index] (ceil semantics so it round-trips). */
    fun frameStartUs(index: Long, fpsNum: Int, fpsDen: Int = 1): Long {
        require(fpsNum > 0 && fpsDen > 0)
        if (index <= 0) return 0
        return -Math.floorDiv(-(index * MICROS_PER_SECOND * fpsDen), fpsNum.toLong())
    }

    /**
     * Snap an arbitrary time to the START of its containing frame. Frame-level buttons never land
     * between frames.
     */
    fun snapToFrame(timeUs: Long, fpsNum: Int, fpsDen: Int = 1): Long =
        frameStartUs(frameIndexAt(timeUs, fpsNum, fpsDen), fpsNum, fpsDen)

    // Plan R2/2.3 — the export frame grid, ported from the former media-side
    // MasterClock/ExportFrameMath duplicates into this ONE rational engine.

    /**
     * Number of output frames on the half-open grid [0, durationUs): ceil(durationUs * num / (1e6
     * * den)), at least 1 — the grid always covers the timeline (gaps included) and never emits a
     * frame at or past the duration. durationUs < 9e12 (300 years) and num <= 240 keep the product
     * well inside Long.
     */
    fun totalFrames(durationUs: Long, fpsNum: Int, fpsDen: Int = 1): Long {
        require(fpsNum > 0 && fpsDen > 0)
        if (durationUs <= 0L) return 1L
        val product = durationUs * fpsNum
        return ((product + MICROS_PER_SECOND * fpsDen - 1L) / (MICROS_PER_SECOND * fpsDen))
            .coerceAtLeast(1L)
    }

    /**
     * EXACT timestamp of output frame [n] on the rational grid: round(n * 1e6 * den / num) —
     * half-up.
     */
    fun frameTimestampUs(n: Long, fpsNum: Int, fpsDen: Int = 1): Long {
        require(fpsNum > 0 && fpsDen > 0)
        val n0 = n.coerceAtLeast(0L)
        // n0 < 2^31 frames * 1e6 * den(<=240) fits Long comfortably.
        val numerator = n0 * MICROS_PER_SECOND * fpsDen
        return (numerator + fpsNum / 2) / fpsNum
    }

    /**
     * Monotonic PTS (µs) of output frame [n] — the only sanctioned PTS source for the video track.
     * Rational, rounded (same value as [frameTimestampUs]): strictly increasing for every fps >=
     * 1, never reset by clip boundaries or transitions.
     */
    fun videoPtsUs(n: Long, fpsNum: Int, fpsDen: Int = 1): Long =
        frameTimestampUs(n, fpsNum, fpsDen)

    /** Rational (num/den) for a probed double FPS (NTSC-aware). */
    fun rational(fps: Double): Pair<Int, Int> {
        if (fps.isNaN() || fps < 1.0) return 30 to 1
        val ntsc = listOf(
            24_000 to 1001,  // 23.976
            30_000 to 1001,  // 29.97
            60_000 to 1001,  // 59.94
            120_000 to 1001, // 119.88
        )
        ntsc.firstOrNull { kotlin.math.abs(fps - it.first.toDouble() / it.second) < 0.02 }
            ?.let { return it }
        return Math.round(fps).toInt().coerceIn(1, 240) to 1
    }
}
