package app.clipforge.feature.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TASK 2 (commit-equals-visual): the ONE clamp both the live preview and the commit use.
 * Pure JVM test — the composable cannot run here; the composable's contract is that
 * onDelta stores this return value AND onCommit sends exactly that stored value.
 */
class TrimDeltaClampTest {

    // A 10 s clip at 2 s on the timeline, in-point 2 s of source, speed 1x.
    private val start = 2_000_000L
    private val dur = 10_000_000L
    private val srcIn = 2_000_000L

    // ───────── start handle ─────────

    @Test
    fun `start - ordinary drag passes through`() {
        // 0.5 s right (trim forward): within every bound.
        assertEquals(
            500_000f,
            clampTrimDelta(true, 0f, 500_000f, start, dur, srcIn, 1.0),
            0f,
        )
    }

    @Test
    fun `start - left drag clamps at the timeline origin`() {
        // Would move the clip 3 s left; the placement (2 s) bounds it at -2 s.
        assertEquals(
            -2_000_000f,
            clampTrimDelta(true, 0f, -3_000_000f, start, dur, srcIn, 1.0),
            0f,
        )
    }

    @Test
    fun `start - left drag clamps at the source head-room`() {
        // Clip at 5 s on the timeline with 2 s of source before the in-point: the SOURCE
        // (not the placement) is the binding constraint.
        assertEquals(
            -2_000_000f,
            clampTrimDelta(true, 0f, -4_000_000f, 5_000_000L, dur, srcIn, 1.0),
            0f,
        )
    }

    @Test
    fun `start - left drag respects speed-scaled source head-room`() {
        // 2x speed: 2 s of source head-room = only 1 s of timeline drag.
        assertEquals(
            -1_000_000f,
            clampTrimDelta(true, 0f, -4_000_000f, 5_000_000L, dur, srcIn, 2.0),
            0f,
        )
    }

    @Test
    fun `start - right drag keeps the minimum clip length`() {
        assertEquals(
            dur - 100_000f,
            clampTrimDelta(true, 0f, 20_000_000f, start, dur, srcIn, 1.0),
            0f,
        )
    }

    @Test
    fun `start - at the origin with no source head-room the delta is zero`() {
        // The exact case that broke the model: clip at 0 with in-point 0 cannot trim left
        // AT ALL (nothing before it on the timeline and nothing before it in the source).
        assertEquals(
            0f,
            clampTrimDelta(true, 0f, -5_000_000f, 0L, dur, 0L, 1.0),
            0f,
        )
    }

    @Test
    fun `start - accumulated deltas clamp together not per-frame`() {
        // Two 1.2 s left drags on a 2 s-placement clip: the TOTAL clamps at -2 s.
        val first = clampTrimDelta(true, 0f, -1_200_000f, start, dur, srcIn, 1.0)
        assertEquals(-1_200_000f, first, 0f)
        val second = clampTrimDelta(true, first, -1_200_000f, start, dur, srcIn, 1.0)
        assertEquals(-2_000_000f, second, 0f)
    }

    // ───────── end handle ─────────

    @Test
    fun `end - ordinary drag passes through`() {
        assertEquals(
            700_000f,
            clampTrimDelta(false, 0f, 700_000f, start, dur, srcIn, 1.0),
            0f,
        )
    }

    @Test
    fun `end - left drag keeps the minimum clip length`() {
        assertEquals(
            -(dur - 100_000f),
            clampTrimDelta(false, 0f, -20_000_000f, start, dur, srcIn, 1.0),
            0f,
        )
    }

    @Test
    fun `end - right drag is unbounded above`() {
        // Growing the clip has no upper bound here (the model clamps to the source end).
        assertEquals(
            30_000_000f,
            clampTrimDelta(false, 0f, 30_000_000f, start, dur, srcIn, 1.0),
            0f,
        )
    }

    // ───────── zero and the commit-equals-visual contract ─────────

    @Test
    fun `zero drag returns the current delta unchanged`() {
        assertEquals(
            -700_000f,
            clampTrimDelta(true, -700_000f, 0f, start, dur, srcIn, 1.0),
            0f,
        )
        assertEquals(
            -700_000f,
            clampTrimDelta(false, -700_000f, 0f, start, dur, srcIn, 1.0),
            0f,
        )
    }

    /**
     * THE contract: whatever onDelta stored (the value the preview showed), onCommit sends
     * exactly that — the commit can never exceed the visual clamp no matter how the raw
     * pixel accumulator behaved.
     */
    @Test
    fun `commit equals visual - a drag sequence clamps to the same value either way`() {
        // Simulate a drag: a burst of deltas, each clamped as onDelta does.
        var stored = 0f
        listOf(-1_200_000f, -1_200_000f, -1_200_000f, 400_000f).forEach { drag ->
            stored = clampTrimDelta(true, stored, drag, start, dur, srcIn, 1.0)
        }
        // The stored value IS the committed value (onCommit sends `stored`).
        val committed = stored
        // Raw sum = -3.2 s; the second drag already clamped at -2 s (both bounds bind at
        // 2 s), and the final bounce-back of +0.4 s lands at -1.6 s. The commit equals the
        // LAST VISUAL value — never the raw -3.2 s.
        assertEquals(-1_600_000f, committed, 0f)
        assertTrue(committed >= -start)
        assertTrue(committed >= -(srcIn / 1.0).toFloat())
    }
}
