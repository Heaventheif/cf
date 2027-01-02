package app.clipforge.feature.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * BUG 2 regression — the ruler's step ladder is DURATION-AWARE: a short timeline
 * keeps second-level (or finer) ticks at every zoom instead of jumping straight to
 * 30 s / 60 s / 300 s labels, and a long timeline still gets sensible intervals.
 * The full duration × zoom matrix from the bug report is walked below.
 */
class TimelineRulerDurationAwareStepTest {

    // The production legibility floor (drawRuler): 80 px between label centres.
    private val minSpacing = 80f

    /** Label count actually drawn for a duration at a given px/second. */
    private fun labelCount(durationUs: Long, pxPerSecondPx: Float): Int =
        TimelineRulerMath.tickMicros(
            durationUs,
            TimelineRulerMath.stepSecondsFor(pxPerSecondPx, minSpacing, durationUs),
        ).size

    // --- Short timelines: NO minute-level jumps at low zoom (the reported bug) ---

    @Test
    fun `3s timeline at min zoom shows second labels - not 30s or 60s labels`() {
        // 0.1x zoom on a 2.75-density phone: 16.5 px/s. OLD behaviour: the first ladder
        // step reaching 80 px was 5 s -> ticks at 0s and 5s, the second one PAST the
        // 3 s duration. NEW: the step is capped by the duration -> the 2 s step, real
        // positions only (0:00, 0:02).
        val step = TimelineRulerMath.stepSecondsFor(pxPerSecondPx = 16.5f, minTickSpacingPx = minSpacing, durationUs = 3_000_000L)
        assertTrue("3s timeline must not use a 30s+ step (got ${step}s)", step <= 3.0)
        val ticks = TimelineRulerMath.tickMicros(3_000_000L, step)
        assertEquals(listOf(0L, 2_000_000L), ticks.toList())   // every tick a real position
    }

    @Test
    fun `9s timeline at min zoom labels seconds`() {
        val step = TimelineRulerMath.stepSecondsFor(pxPerSecondPx = 16.5f, minTickSpacingPx = minSpacing, durationUs = 9_000_000L)
        assertTrue("9s timeline must not use a 30s+ step (got ${step}s)", step <= 9.0)
        assertTrue(labelCount(9_000_000L, 16.5f) >= 2)
    }

    @Test
    fun `sub-second durations keep sub-second ticks when zoomed`() {
        // 0.5 s timeline zoomed in: 0.1 s steps still selected (they fit both the
        // duration and the 80 px floor at 1000 px/s).
        assertEquals(
            0.1,
            TimelineRulerMath.stepSecondsFor(pxPerSecondPx = 1000f, minTickSpacingPx = minSpacing, durationUs = 500_000L),
            1e-9,
        )
    }

    @Test
    fun `1s timeline never picks a coarser step than its duration`() {
        for (pps in listOf(6f, 16.5f, 41.2f, 165f, 660f, 4800f)) {
            val step = TimelineRulerMath.stepSecondsFor(pps, minSpacing, 1_000_000L)
            assertTrue("1s timeline at $pps px/s must use <= 1s step (got ${step}s)", step <= 1.0)
        }
    }

    // --- The reported matrix: 0.5 s .. 30 min at min / fit / normal / max zoom ---

    @Test
    fun `step is sane for the full reported duration matrix`() {
        val durations = listOf(
            500_000L, 1_000_000L, 3_000_000L, 5_000_000L, 9_000_000L, 15_000_000L,
            30_000_000L, 59_000_000L, 60_000_000L, 90_000_000L,
            5 * 60_000_000L, 30 * 60_000_000L,
        )
        // min / fit-ish / normal / max zoom at 60dp base on a 2.75-density device.
        val scales = listOf(16.5f, 41.2f, 165f, 6600f)
        for (d in durations) {
            for (pps in scales) {
                val step = TimelineRulerMath.boundedStepSecondsFor(pps, minSpacing, d)
                val seconds = d / 1_000_000.0
                assertTrue(
                    "duration ${seconds}s @ $pps px/s: step ${step}s must not exceed the duration",
                    step <= seconds,
                )
                // The bounded step ALWAYS yields ticks — never an empty ruler (a scale
                // beyond the width cap used to make tickMicros return nothing).
                val labels = TimelineRulerMath.tickMicros(d, step).size
                assertTrue("duration ${seconds}s @ $pps px/s must have labels", labels >= 1)
                // Bounded draw work: no more than 10k ticks ever.
                assertTrue("labels must stay bounded ($labels)", labels <= 10_000)
            }
        }
    }

    // --- Long timelines keep their historical behaviour ---

    @Test
    fun `30min timeline at min zoom still picks a coarse step`() {
        // 6 px/s: 30 s * 6 = 180 px >= 80 px -> the 30 s step (unchanged historical choice).
        assertEquals(
            30.0,
            TimelineRulerMath.stepSecondsFor(pxPerSecondPx = 6f, minTickSpacingPx = minSpacing, durationUs = 1_800_000_000L),
            1e-9,
        )
        // 16.5 px/s: 5 s * 16.5 = 82.5 px >= 80 px -> the 5 s step (unchanged historical choice).
        assertEquals(
            5.0,
            TimelineRulerMath.stepSecondsFor(pxPerSecondPx = 16.5f, minTickSpacingPx = minSpacing, durationUs = 1_800_000_000L),
            1e-9,
        )
    }

    @Test
    fun `default duration argument preserves old call sites`() {
        // Old callers (and the pre-existing tests) pass no duration: the ladder keeps
        // its historical semantics.
        assertEquals(0.1, TimelineRulerMath.stepSecondsFor(1000f, minSpacing), 1e-9)
        assertEquals(30.0, TimelineRulerMath.stepSecondsFor(6f, minSpacing), 1e-9)
        assertEquals(300.0, TimelineRulerMath.stepSecondsFor(0.5f, minSpacing), 1e-9)
    }

    // --- Label formatting stays integer-exact at every matrix point ---

    @Test
    fun `labels at ticks are exact renderings`() {
        for (d in listOf(59_000_000L, 60_000_000L, 90_000_000L, 5 * 60_000_000L)) {
            val step = TimelineRulerMath.stepSecondsFor(165f, minSpacing, d)
            val ticks = TimelineRulerMath.tickMicros(d, step)
            // 165 px/s picks the 0.5 s step (82.5 px >= 80): decimal labels at every duration.
            assertEquals(0.5, step, 1e-9)
            for (t in ticks) {
                val label = TimelineRulerMath.labelFor(t, step)
                val whole = t / 1_000_000L
                val tenth = (t % 1_000_000L) / 100_000L
                assertEquals("$whole.${tenth}s", label)
            }
        }
        // Whole-second and coarser steps keep the minute grammar.
        assertEquals("0:07", TimelineRulerMath.labelFor(7_000_000L, 1.0))
        assertEquals("12:05", TimelineRulerMath.labelFor(725_000_000L, 5.0))
    }
}
