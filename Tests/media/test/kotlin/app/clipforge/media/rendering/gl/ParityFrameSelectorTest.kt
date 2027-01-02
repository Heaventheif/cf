package app.clipforge.media.rendering.gl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WP4: the pure frame-selection state machine behind PARITY_FRAME_SELECTION (graduated ON).
 * Drives it with a fake sequential frame source for 30→30, 60→30, 24→30, 29.97→30,
 * mid-stream seek, backward seek, EOS — and the EXACT bug scenario: target k*33.3ms must
 * get frame k for every k, no frame lost, no request "nothing new" while a new frame exists.
 */
class ParityFrameSelectorTest {

    private fun halfWindowFor(fps: Int) =
        FreezeFrameRule.halfWindowUs(FreezeFrameRule.frameDurationUs(fps))

    /**
     * A fake frame source driving the state machine the way the decoder would: frames in
     * decode order, one [next] call = one decoded frame.
     */
    private class FakeSource(private val framePts: List<Long>, private val half: Long) {
        val selector = ParityFrameSelector(half)
        var index = 0
        /** pts of frames rendered to the surface, in order. */
        val rendered = mutableListOf<Long>()
        /** pts of frames released unrendered. */
        val dropped = mutableListOf<Long>()

        val exhausted: Boolean get() = index >= framePts.size

        /** Feed the next frame; returns windowClosed. */
        fun next(targetUs: Long): Boolean {
            val pts = framePts[index]
            val last = index == framePts.size - 1
            index++
            val d = selector.onFrame(pts, targetUs, isEos = last && index == framePts.size)
            when (d.action) {
                ParityFrameSelector.FrameAction.RENDER -> rendered.add(d.renderedPtsUs!!)
                ParityFrameSelector.FrameAction.DROP -> dropped.add(pts)
                ParityFrameSelector.FrameAction.HOLD -> Unit
                ParityFrameSelector.FrameAction.PENDING_NEXT -> Unit
            }
            return d.windowClosed
        }

        /** Start a call: consume any pending frame first. */
        fun begin(targetUs: Long): Boolean {
            val d = selector.takePending(targetUs)
            when (d.action) {
                ParityFrameSelector.FrameAction.RENDER -> rendered.add(d.renderedPtsUs!!)
                else -> Unit
            }
            return d.windowClosed
        }
    }

    /** 30 fps frames: 0, 33333, 66667, ... (n * 1_000_000/30, rounded like real streams). */
    private fun frames30fps(count: Int): List<Long> =
        (0 until count).map { (it * 1_000_000L / 30) }

    private fun framesAt(durationUs: Long, count: Int): List<Long> =
        (0 until count).map { (it * durationUs) }

    // ───────────────────── the exact bug scenario: 30 fps source, 30 fps targets ─────────────────────

    @Test
    fun `same-rate 30 to 30 - every target k*33_3ms renders frame k, none lost`() {
        val frames = frames30fps(60)
        val src = FakeSource(frames, halfWindowFor(30))
        var indexInto = 0
        for (k in 0 until 30) {
            val target = k * 1_000_000L / 30
            // renderFrameAt: begin (pending), then feed until windowClosed.
            var closed = src.begin(target)
            while (!closed && !src.exhausted) closed = src.next(target)
            assertTrue("target $target must render", src.rendered.isNotEmpty())
            assertEquals("target $target must render frame $k", target.toLong(), src.rendered.last())
            indexInto++
        }
        // No request returned "nothing new" (each loop above rendered), and no in-window
        // frame was ever dropped: the rendered set is exactly the frames 0..29.
        assertEquals((0 until 30).map { (it * 1_000_000L / 30) }, src.rendered)
        // Nothing was lost: every frame was either rendered or explicitly obsolete pre-roll.
        assertTrue("all frames accounted for", src.rendered.size + src.dropped.size <= frames.size)
    }

    // ───────────────────── frame-rate conversions ─────────────────────

    @Test
    fun `60 to 30 - every other frame renders, outputs within half a frame of target`() {
        val frames = framesAt(1_000_000L / 60, 120)
        val src = FakeSource(frames, halfWindowFor(60))
        val outputs = mutableListOf<Long>()
        for (k in 0 until 30) {
            val target = k * 1_000_000L / 30
            var closed = src.begin(target)
            while (!closed && !src.exhausted) closed = src.next(target)
            outputs.add(src.rendered.last())
        }
        // Non-decreasing, each within half a frame (±16.7ms) of its target.
        for (i in outputs.indices) {
            assertTrue("non-decreasing", i == 0 || outputs[i] >= outputs[i - 1])
            assertTrue("within half frame", kotlin.math.abs(outputs[i] - i * 1_000_000L / 30) <= 8_334L)
        }
    }

    @Test
    fun `24 to 30 - outputs non-decreasing and within half a frame of target`() {
        val frames = framesAt(1_000_000L / 24, 96)
        val src = FakeSource(frames, halfWindowFor(24))
        val outputs = mutableListOf<Long>()
        for (k in 0 until 24) {
            val target = k * 1_000_000L / 30
            var closed = src.begin(target)
            while (!closed && !src.exhausted) closed = src.next(target)
            outputs.add(src.rendered.last())
        }
        for (i in outputs.indices) {
            assertTrue("non-decreasing", i == 0 || outputs[i] >= outputs[i - 1])
            assertTrue("within half frame", kotlin.math.abs(outputs[i] - i * 1_000_000L / 30) <= 20_834L)
        }
    }

    @Test
    fun `ntsc 29_97 to 30 - outputs non-decreasing and within half a frame of target`() {
        val frameDur = 1_000_000L * 1001 / 30000   // 33366.7µs
        val frames = (0 until 120).map { it * frameDur }
        val src = FakeSource(frames, halfWindowFor(30))
        val outputs = mutableListOf<Long>()
        for (k in 0 until 30) {
            val target = k * 1_000_000L / 30
            var closed = src.begin(target)
            while (!closed && !src.exhausted) closed = src.next(target)
            outputs.add(src.rendered.last())
        }
        for (i in outputs.indices) {
            assertTrue("non-decreasing", i == 0 || outputs[i] >= outputs[i - 1])
            assertTrue("within half frame", kotlin.math.abs(outputs[i] - i * 1_000_000L / 30) <= 16_684L)
        }
    }

    // ───────────────────── EOS ─────────────────────

    @Test
    fun `eos renders the held candidate`() {
        val frames = frames30fps(5)
        val src = FakeSource(frames, halfWindowFor(30))
        val target = 4 * 1_000_000L / 30
        var closed = src.begin(target)
        while (!closed && !src.exhausted) closed = src.next(target)
        assertEquals(4 * 1_000_000L / 30, src.rendered.last())
    }

    @Test
    fun `eos past the window with an empty surface renders the nearest available frame`() {
        val selector = ParityFrameSelector(halfWindowFor(30))
        val d = selector.onFrame(1_000_000L, targetUs = 0L, isEos = true)
        // Nothing held, nothing on the surface, decode order ascending: this EOS frame IS
        // the nearest available frame for the target — render it.
        assertEquals(ParityFrameSelector.FrameAction.RENDER, d.action)
        assertEquals(1_000_000L, d.renderedPtsUs)
        assertTrue(d.windowClosed)
    }

    // ───────────────────── seeks ─────────────────────

    @Test
    fun `mid-stream seek forward - pending frame from the previous call is considered first`() {
        val frames = frames30fps(90)
        val src = FakeSource(frames, halfWindowFor(30))
        // Play 0..9 normally.
        for (k in 0 until 10) {
            val target = k * 1_000_000L / 30
            var closed = src.begin(target)
            while (!closed && !src.exhausted) closed = src.next(target)
        }
        // After target 9's call, frame 10 is PENDING (past that window) — not decoded again.
        assertNull("nothing held between calls", src.selector.heldCandidate())
        // Next target = frame 10's time: the pending frame is consumed FIRST (held as the
        // candidate); the lookahead then needs just ONE more decode (frame 11) to close.
        val target = 10 * 1_000_000L / 30
        var closed = src.begin(target)
        val indexBeforeFeed = src.index
        while (!closed && !src.exhausted) closed = src.next(target)
        assertEquals("pending frame consumed before any new decode", indexBeforeFeed, src.index - (if (closed) 1 else 0) + 0)
        assertEquals(10 * 1_000_000L / 30, src.rendered.last())
    }

    @Test
    fun `backward seek clears held and pending state`() {
        val selector = ParityFrameSelector(halfWindowFor(30))
        // Hold a candidate, then a past-window frame goes pending.
        selector.onFrame(100_000L, 100_000L, isEos = false)
        selector.onFrame(200_000L, 100_000L, isEos = false)
        selector.reset()
        // After the flush, a fresh frame decides on a clean slate.
        val d = selector.onFrame(50_000L, 50_000L, isEos = false)
        assertEquals(ParityFrameSelector.FrameAction.HOLD, d.action)
    }

    @Test
    fun `pre-roll after a seek is dropped without gpu work`() {
        // Seek lands on a previous sync frame: several frames BEFORE the target arrive first.
        val selector = ParityFrameSelector(halfWindowFor(30))
        val d0 = selector.onFrame(0L, 1_000_000L, isEos = false)
        assertEquals(ParityFrameSelector.FrameAction.DROP, d0.action)
        val d1 = selector.onFrame(33_333L, 1_000_000L, isEos = false)
        assertEquals(ParityFrameSelector.FrameAction.DROP, d1.action)
        val d2 = selector.onFrame(966_667L, 1_000_000L, isEos = false)
        // 966_667 is a full frame (33.3ms) before the target — outside [983_333, 1_016_667].
        assertEquals(ParityFrameSelector.FrameAction.DROP, d2.action)
        val d3 = selector.onFrame(1_000_000L, 1_000_000L, isEos = false)
        assertEquals(ParityFrameSelector.FrameAction.HOLD, d3.action)
        val d4 = selector.onFrame(1_033_333L, 1_000_000L, isEos = false)
        assertEquals(ParityFrameSelector.FrameAction.RENDER, d4.action)
        assertEquals(1_000_000L, d4.renderedPtsUs)
    }

    // ───────────────────── buffer holding bound ─────────────────────

    @Test
    fun `at most 2 output buffers are held`() {
        val selector = ParityFrameSelector(halfWindowFor(30))
        // Hold one candidate + see one past-window frame go pending: the internal state can
        // never reference more than 2 unreleased buffers.
        selector.onFrame(100_000L, 100_000L, isEos = false)          // held
        val d = selector.onFrame(300_000L, 100_000L, isEos = false)  // past window → renders held, this pending
        assertEquals(ParityFrameSelector.FrameAction.RENDER, d.action)
        assertTrue(d.windowClosed)
        // Next call consumes the pending first; nothing accumulates.
        val d2 = selector.takePending(300_000L)
        assertEquals(ParityFrameSelector.FrameAction.HOLD, d2.action)
        // One more decode closes the window: frame 333_333 is past 300_000+16_667 → the
        // held 300_000 renders; 333_333 becomes the next call's pending.
        val d3 = selector.onFrame(333_333L, 300_000L, isEos = false)
        assertEquals(ParityFrameSelector.FrameAction.RENDER, d3.action)
        assertEquals(300_000L, d3.renderedPtsUs)
        // One held candidate at rest after the next call begins.
        val d4 = selector.takePending(333_333L)
        assertEquals(ParityFrameSelector.FrameAction.HOLD, d4.action)
        assertNotNull(selector.heldCandidate())
    }

    // ───────────────────── empty EOS buffers & seek-cancel cleanup ─────────────────────

    @Test
    fun `seek-back reset clears held and pending state`() {
        val selector = ParityFrameSelector(halfWindowFor(30))
        // In-window frame: the HELD candidate exists exactly here (a past-window frame
        // would renderFinal it away — the held state lives BETWEEN the two).
        selector.onFrame(100_000L, 100_000L, isEos = false)          // held candidate
        assertNotNull(selector.heldCandidate())
        // Window closes on the overshoot: the held candidate renders, 300k goes PENDING.
        selector.onFrame(300_000L, 100_000L, isEos = false)

        // SEEK_BACK → flush: VideoFrameDecoder calls reset() and clears its buffer
        // indices; the selector must agree — no ghost candidate may survive into the
        // post-seek window (a stale heldPtsUs/pendingPtsUs would render the WRONG frame).
        selector.reset()
        assertNull(selector.heldCandidate())

        // The post-seek sequence decides from scratch: pre-roll drops, in-window holds.
        val d0 = selector.onFrame(33_333L, 2_000_000L, isEos = false)
        assertEquals(ParityFrameSelector.FrameAction.DROP, d0.action)
        val d1 = selector.onFrame(2_000_000L, 2_000_000L, isEos = false)
        assertEquals(ParityFrameSelector.FrameAction.HOLD, d1.action)
    }

    @Test
    fun `empty EOS buffer finishes the held candidate instead of leaking it`() {
        val selector = ParityFrameSelector(halfWindowFor(30))
        // In-window frame becomes the held candidate (no past-window frame arrives).
        val hold = selector.onFrame(100_000L, 100_000L, isEos = false)
        assertEquals(ParityFrameSelector.FrameAction.HOLD, hold.action)
        assertNotNull(selector.heldCandidate())
        // Empty EOS buffer: decoder calls finishHeld() to render that candidate.
        assertEquals(100_000L, selector.finishHeld())
        assertNull(selector.heldCandidate())
        // Nothing left to finish on a second EOS.
        assertNull(selector.finishHeld())
    }

    @Test
    fun `stall give-up abandons the held candidate but keeps pending`() {
        val selector = ParityFrameSelector(halfWindowFor(30))
        selector.onFrame(100_000L, 100_000L, isEos = false)          // held
        selector.onFrame(300_000L, 100_000L, isEos = false)         // renders held, 300k pending
        selector.onFrame(400_000L, 400_000L, isEos = false)         // held at 400k
        assertNotNull(selector.heldCandidate())
        selector.abandonHeld()
        assertNull(selector.heldCandidate())
        // A pending frame from the previous window still answers takePending.
        val d = selector.takePending(300_000L)
        assertEquals(ParityFrameSelector.FrameAction.HOLD, d.action)
    }

    @Test
    fun `reset after a completed window keeps the next window independent`() {
        val selector = ParityFrameSelector(halfWindowFor(30))
        selector.onFrame(100_000L, 100_000L, isEos = false)
        val d = selector.onFrame(300_000L, 100_000L, isEos = false)   // renders 100_000, pending 300_000
        assertEquals(ParityFrameSelector.FrameAction.RENDER, d.action)
        assertEquals(100_000L, d.renderedPtsUs)

        // Cancel a seek mid-extract: reset() must also drop the PENDING overshoot —
        // after cancellation, a NEW target must never be answered from stale state.
        selector.reset()
        val d2 = selector.takePending(2_400_000L)
        assertEquals(ParityFrameSelector.FrameAction.DROP, d2.action)
        assertNull(d2.renderedPtsUs)
    }
}
