package app.clipforge.media.rendering.gl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The frame bookkeeping of the cutout stage: a matte belongs to one picture in time, a picture
 * is inferred once, and a seek never shows or blends the matte of the earlier position.
 */
class CutoutFrameGateTest {

    private fun playing(gate: CutoutFrameGate, fromUs: Long, frames: Int, stepUs: Long = 33_366L) {
        var t = fromUs
        repeat(frames) {
            gate.onFrame(t)
            t += stepUs
        }
    }

    @Test
    fun `the first frame is neither a jump nor advancing`() {
        val g = CutoutFrameGate()
        assertFalse(g.onFrame(1_000L))
        assertFalse(g.advancing)
        assertFalse(g.jumped)
        assertEquals(0, g.jumpSerial)
    }

    @Test
    fun `consecutive playback frames advance without jumping`() {
        val g = CutoutFrameGate()
        g.onFrame(0L)
        assertFalse(g.onFrame(33_366L))
        assertTrue(g.advancing)
        assertEquals(0, g.jumpSerial)
    }

    @Test
    fun `a forward seek beyond the threshold is a jump and bumps the serial`() {
        val g = CutoutFrameGate()
        playing(g, 0L, 10)
        assertTrue(g.onFrame(10L * 33_366L + CutoutFrameGate.DEFAULT_JUMP_THRESHOLD_US + 1))
        assertTrue(g.jumped)
        assertEquals(1, g.jumpSerial)
    }

    @Test
    fun `any backward step is a jump even when it is short`() {
        val g = CutoutFrameGate()
        playing(g, 1_000_000L, 5)
        assertTrue(g.onFrame(1_000_000L + 4L * 33_366L - 1))
        assertEquals(1, g.jumpSerial)
    }

    @Test
    fun `a fast but continuous playback stays within the jump threshold`() {
        val g = CutoutFrameGate()
        // 120 fps at 2x speed is about 60 ms per frame: still one continuous run.
        playing(g, 0L, 20, stepUs = 60_000L)
        assertFalse(g.jumped)
        assertEquals(0, g.jumpSerial)
    }

    @Test
    fun `a picture is inferred once per generation - a failed or paused frame does not loop`() {
        val g = CutoutFrameGate()
        g.onFrame(5_000L)
        assertTrue("first attempt", g.attemptDue(5_000L, generation = 0))
        g.markAttempt(5_000L, 0)
        assertFalse("same picture again (re-render)", g.attemptDue(5_000L, 0))
        assertTrue("a new picture", g.attemptDue(8_000L, 0))
        g.markAttempt(8_000L, 0)
        assertTrue("a user retry re-runs the same picture", g.attemptDue(8_000L, 1))
    }

    @Test
    fun `a result started before a jump is stale, one started after it is current`() {
        val g = CutoutFrameGate()
        g.onFrame(0L)
        val beforeJump = g.jumpSerial
        g.onFrame(900_000L)
        assertFalse(g.isCurrent(beforeJump))
        assertTrue(g.isCurrent(g.jumpSerial))
    }

    @Test
    fun `a still image keeps one constant frame key so it is inferred once`() {
        val g = CutoutFrameGate()
        repeat(5) { g.onFrame(0L) }
        assertFalse(g.advancing)
        assertFalse(g.jumped)
        assertTrue(g.attemptDue(0L, 0))
        g.markAttempt(0L, 0)
        repeat(5) { assertFalse(g.attemptDue(0L, 0)) }
    }
}
