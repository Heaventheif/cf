package app.clipforge.feature.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The ruler's PURE tick math — integer-µs stepping (no Float drift) and a
 * bounded, known-before-iterating tick count (the old `while` could spin ~150k times on a
 * zoomed-out long project).
 */
class TimelineRulerMathTest {

    // --- stepSecondsFor: the ladder picks the first step wide enough on screen ---

    @Test
    fun `zoomed-in picks the 0_1s step`() {
        // 80px per 0.1s tick: 0.1 * 1000px/s = 100px ≥ 80px.
        assertEquals(0.1, TimelineRulerMath.stepSecondsFor(pxPerSecondPx = 1000f, minTickSpacingPx = 80f), 1e-9)
    }

    @Test
    fun `moderate zoom picks the 1s step`() {
        // 0.1*90=9 <80; 0.2*90=18 <80; 0.5*90=45 <80; 1*90=90 ≥80.
        assertEquals(1.0, TimelineRulerMath.stepSecondsFor(pxPerSecondPx = 90f, minTickSpacingPx = 80f), 1e-9)
    }

    @Test
    fun `fully zoomed out picks the first step that clears the spacing floor`() {
        // 6 px/s: 30*6 = 180px ≥ 80px — the ladder's FIRST fitting step is 30s (600s would be
        // needlessly sparse).
        assertEquals(30.0, TimelineRulerMath.stepSecondsFor(pxPerSecondPx = 6f, minTickSpacingPx = 80f), 1e-9)
        // And a truly extreme 0.5 px/s: 300*0.5 = 150px ≥ 80px → the 300s step (the ladder's
        // terminal choice; 600s is only reached below ~0.13 px/s).
        assertEquals(300.0, TimelineRulerMath.stepSecondsFor(pxPerSecondPx = 0.5f, minTickSpacingPx = 80f), 1e-9)
    }

    // --- tickMicros: count, exactness, bounds ---

    @Test
    fun `ticks are exact integer multiples - no accumulated drift`() {
        // 60 s at a 0.1 s step → 601 ticks; tick i is EXACTLY i * 100_000 µs (no Float
        // accumulation drift).
        val ticks = TimelineRulerMath.tickMicros(60_000_000L, 0.1)
        assertEquals(601, ticks.size)
        for (i in ticks.indices) assertEquals(i * 100_000L, ticks[i])
    }

    @Test
    fun `tick count is bounded by duration over step`() {
        // 30-minute timeline at the 600s fallback step → 4 ticks, not thousands.
        val ticks = TimelineRulerMath.tickMicros(1_800_000_000L, 600.0)
        assertEquals(4, ticks.size)   // 0, 600, 1200, 1800 seconds
        assertEquals(0L, ticks[0])
        assertEquals(600_000_000L, ticks[1])
    }

    @Test
    fun `degenerate inputs return empty`() {
        assertTrue(TimelineRulerMath.tickMicros(1000L, 0.0).isEmpty())
        assertTrue(TimelineRulerMath.tickMicros(1000L, -1.0).isEmpty())
    }

    @Test
    fun `a zoomed-out 30-minute timeline never generates 10k+ ticks`() {
        // The pre-Phase-4 shape iterated every 600s→0.1s step; at the 600s fallback the count
        // must be tiny. With a hypothetical pathological step of 0.1s the paranoia bound
        // returns empty instead of allocating 18M entries.
        val pathological = TimelineRulerMath.tickMicros(1_800_000_000L, 0.1)
        assertTrue(pathological.isEmpty())   // 18M > 10_000 bound → refuse, caller's step ladder never asks for this
    }

    // --- labelFor ---

    @Test
    fun `sub-second steps label with tenths`() {
        assertEquals("0.4s", TimelineRulerMath.labelFor(400_000L, 0.5))
        assertEquals("12.3s", TimelineRulerMath.labelFor(12_300_000L, 0.2))
    }

    @Test
    fun `second-and-up steps label m_ss`() {
        assertEquals("0:07", TimelineRulerMath.labelFor(7_000_000L, 1.0))
        assertEquals("12:05", TimelineRulerMath.labelFor(725_000_000L, 5.0))
    }

    @Test
    fun `labels round-trip the tick grid - every label equals its tick`() {
        // The label must describe the EXACT tick it is drawn at (integer µs → string).
        val ticks = TimelineRulerMath.tickMicros(120_000_000L, 10.0)
        for (t in ticks) {
            val label = TimelineRulerMath.labelFor(t, 10.0)
            val total = t / 1_000_000L
            assertEquals("%d:%02d".format(total / 60, total % 60), label)
        }
    }
}
