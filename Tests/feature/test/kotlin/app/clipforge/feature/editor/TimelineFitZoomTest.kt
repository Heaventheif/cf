package app.clipforge.feature.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Fit-zoom derivation — the whole project inside the REAL viewport width
 * (window minus the track-label column), never the hardcoded 360f the inline computation
 * used (correct on exactly one phone model).
 */
class TimelineFitZoomTest {

    private val base = 60f   // px per second at zoom 1.0 (the editor's scale)

    @Test
    fun `a 10s project fits a 360px viewport at exactly 0_6x`() {
        // fitted px/s = 360/10 = 36 → 36/60 = 0.6.
        assertEquals(0.6f, fitZoomMultiplier(10_000_000L, viewportWidthPx = 360f, basePxPerSecond = base), 1e-6f)
    }

    @Test
    fun `a wide tablet viewport fits MORE zoom - the old 360f constant did not`() {
        // 60s in 900px → 15 px/s → 0.25×; the hardcoded version returned 360/60/60 = 0.1× (the
        // FLOOR) on EVERY device — the project shrank to a sliver on tablets.
        assertEquals(0.25f, fitZoomMultiplier(60_000_000L, viewportWidthPx = 900f, basePxPerSecond = base), 1e-6f)
    }

    @Test
    fun `the result is clamped to the zoom control range`() {
        // 1-hour project in a 360px viewport → ~0.0028 px/s desired → clamped to the 0.1 floor.
        assertEquals(0.1f, fitZoomMultiplier(3_600_000_000L, viewportWidthPx = 360f, basePxPerSecond = base), 1e-6f)
        // A 0.5s project in a 360px viewport: the 1-second FLOOR applies first → 360 px/s
        // desired → 6× — within the range, so no cap engages.
        assertEquals(6f, fitZoomMultiplier(500_000L, viewportWidthPx = 360f, basePxPerSecond = base), 1e-6f)
    }

    @Test
    fun `a viewport wide enough to overshoot 40x is capped at 40x`() {
        // 3000 px for the (floored) 1 s project → 3000 px/s desired → 50× at base 60 px/s,
        // beyond the control's maximum: the 40× cap engages. This is the only branch the
        // 1-second floor can never reach on its own, so it needs its own case.
        assertEquals(40f, fitZoomMultiplier(500_000L, viewportWidthPx = 3000f, basePxPerSecond = base), 1e-6f)
    }

    @Test
    fun `degenerate viewport or scale falls back to 1x`() {
        assertEquals(1f, fitZoomMultiplier(10_000_000L, viewportWidthPx = 0f, basePxPerSecond = base), 1e-6f)
        assertEquals(1f, fitZoomMultiplier(10_000_000L, viewportWidthPx = 360f, basePxPerSecond = 0f), 1e-6f)
    }

    @Test
    fun `zero-length projects fit at full zoom`() {
        // The 1.0-second floor keeps the division sane; duration 0 → 1s → 360/60 = 6 → but
        // clamped… fitted=360/1=360px/s → 6×.
        assertEquals(6f, fitZoomMultiplier(0L, viewportWidthPx = 360f, basePxPerSecond = base), 1e-6f)
    }

    @Test
    fun `short durations below one second use the one-second floor`() {
        // 0.2s project: floor to 1s → 360px/s → 6× (same as an exactly-1s project).
        val short = fitZoomMultiplier(200_000L, viewportWidthPx = 360f, basePxPerSecond = base)
        val one = fitZoomMultiplier(1_000_000L, viewportWidthPx = 360f, basePxPerSecond = base)
        assertEquals(one, short, 1e-6f)
        assertTrue(short in 0.1f..40f)
    }
}
