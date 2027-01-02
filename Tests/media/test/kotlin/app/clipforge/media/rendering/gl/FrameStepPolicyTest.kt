package app.clipforge.media.rendering.gl

import app.clipforge.media.rendering.gl.FrameStepPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class FrameStepPolicyTest {

    @Test
    fun firstRequest_decodesForward() {
        assertEquals(Action.DECODE_FORWARD, FrameStepPolicy.decide(1_000, -1, -1))
    }

    @Test
    fun afterFlush_decodesForward() {
        // lastRendered = -1 after a seek-back flush
        assertEquals(Action.DECODE_FORWARD, FrameStepPolicy.decide(90_000, 100_000, -1))
    }

    @Test
    fun slowMotion_requestInsideTheShownFrame_isReusedNotASeek() {
        // Frame with pts 133_000 is on screen for request 100_000. The next output
        // frame asks for 110_000 (< 133_000): that is the SAME frame, not a backward jump.
        assertEquals(Action.REUSE, FrameStepPolicy.decide(110_000, 100_000, 133_000))
    }

    @Test
    fun sameRequestTwice_isReused() {
        assertEquals(Action.REUSE, FrameStepPolicy.decide(100_000, 100_000, 133_000))
    }

    @Test
    fun requestPastTheShownFrame_decodesForward() {
        assertEquals(Action.DECODE_FORWARD, FrameStepPolicy.decide(140_000, 100_000, 133_000))
    }

    @Test
    fun genuineBackwardRequest_seeksBack() {
        assertEquals(Action.SEEK_BACK, FrameStepPolicy.decide(50_000, 100_000, 133_000))
    }

    @Test
    fun a24fpsSourceAt30fps_neverSeeksBackOverTwoSeconds() {
        // Simulates the export loop: source frames every 41_667us, output every 33_333us,
        // frame shown = first pts >= request.
        var lastRequested = -1L
        var lastPts = -1L
        var seeks = 0
        var fresh = 0
        for (i in 0 until 60) {
            val target = i * 33_333L
            when (FrameStepPolicy.decide(target, lastRequested, lastPts)) {
                Action.SEEK_BACK -> { seeks++; lastPts = -1L }
                Action.REUSE -> Unit
                Action.DECODE_FORWARD -> Unit
            }
            if (FrameStepPolicy.decide(target, lastRequested, lastPts) == Action.DECODE_FORWARD) {
                // first pts >= target on a 41_667us grid
                lastPts = ((target + 41_666L) / 41_667L) * 41_667L
                fresh++
            }
            lastRequested = target
        }
        assertEquals(0, seeks)
        // Fewer new frames than output frames: some outputs reuse the shown frame.
        assertEquals(true, fresh < 60)
    }
}
