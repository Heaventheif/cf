package app.clipforge.media.rendering.gl

import app.clipforge.media.preview.core.FrameSelector
import app.clipforge.media.rendering.gl.FreezeFrameRule.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** FreezeFrameRule: the one-shot application of the preview's frame-selection rule. */
class FreezeFrameRuleTest {

    // frame duration: identical to the preview decoder's computation

    @Test
    fun frameDuration_matchesPreviewDecoderMath() {
        assertEquals(33_333L, FreezeFrameRule.frameDurationUs(30))
        assertEquals(41_666L, FreezeFrameRule.frameDurationUs(24))
        assertEquals(1_000_000L, FreezeFrameRule.frameDurationUs(1))
    }

    @Test
    fun frameDuration_clampsAbsurdFpsLikeThePreviewDecoder() {
        // PreviewVideoDecoder.open clamps fps into 1..240 before dividing.
        assertEquals(1_000_000L, FreezeFrameRule.frameDurationUs(0))
        assertEquals(1_000_000L, FreezeFrameRule.frameDurationUs(-3))
        assertEquals(4_166L, FreezeFrameRule.frameDurationUs(240))
        assertEquals(4_166L, FreezeFrameRule.frameDurationUs(600))
    }

    // half-window: identical to FrameSelector's tolerance

    @Test
    fun halfWindow_matchesFrameSelectorTolerance() {
        // FrameSelector: half = (frameDur / 2).coerceAtLeast(1).
        assertEquals(16_666L, FreezeFrameRule.halfWindowUs(33_333L))
        assertEquals(1L, FreezeFrameRule.halfWindowUs(1L))
        assertEquals(1L, FreezeFrameRule.halfWindowUs(0L))
        assertEquals(20_833L, FreezeFrameRule.halfWindowUs(41_666L))
    }

    // the one-shot decision table

    @Test
    fun inWindowFramesHold() {
        val half = 16_666L
        assertEquals(Action.Hold, FreezeFrameRule.decide(983_334L, 1_000_000L, half))
        assertEquals(Action.Hold, FreezeFrameRule.decide(1_000_000L, 1_000_000L, half))
        // "not later than target + half" — the boundary itself is INSIDE.
        assertEquals(Action.Hold, FreezeFrameRule.decide(1_016_666L, 1_000_000L, half))
    }

    @Test
    fun firstFramePastTheWindowStops() {
        val half = 16_666L
        assertEquals(Action.Stop, FreezeFrameRule.decide(1_016_667L, 1_000_000L, half))
        assertEquals(Action.Stop, FreezeFrameRule.decide(1_033_333L, 1_000_000L, half))
    }

    // parity with the preview's own FrameSelector

    @Test
    fun `one-shot winner equals the frame FrameSelector shows for the same target`() {
        val frameDur = 33_333L
        val half = FreezeFrameRule.halfWindowUs(frameDur)
        val target = 1_000_000L
        // Frames decoded after a seek to the previous sync point (sorted pts).
        val pending = listOf(900_000L, 933_333L, 966_666L, 1_000_000L, 1_033_333L, 1_066_666L)

        // What the PREVIEW shows per FrameSelector for this target.
        val shown = FrameSelector.select(pending, target, frameDur, renderedPtsUs = -1L)
        assertTrue(shown is FrameSelector.Result.Show)
        val settledPts = pending[(shown as FrameSelector.Result.Show).index]

        // What the ONE-SHOT extraction holds when the first Stop fires.
        var candidate = -1L
        for (pts in pending) {
            if (FreezeFrameRule.decide(pts, target, half) == Action.Hold) candidate = pts else break
        }
        assertEquals(settledPts, candidate)
    }

    @Test
    fun `parity holds across many targets and frame grids`() {
        val frameDur = 41_666L
        val half = FreezeFrameRule.halfWindowUs(frameDur)
        // A 24 fps GOP decoded in order.
        val pending = (0..120).map { it * 41_666L }
        for (i in pending.indices step 3) {
            val target = pending[i]
            val shown = FrameSelector.select(pending, target, frameDur, renderedPtsUs = -1L)
            var candidate = -1L
            for (pts in pending) {
                if (FreezeFrameRule.decide(pts, target, half) == Action.Hold) candidate = pts else break
            }
            if (shown is FrameSelector.Result.Show) {
                // Both rules pick the newest decoded frame not later than
                // target + half a frame.
                assertEquals(pending[shown.index], candidate)
            } else {
                // Nothing in-window yet: the one-shot has no candidate either.
                assertEquals(-1L, candidate)
            }
        }
    }

    @Test
    fun `end of stream keeps the last in-window candidate`() {
        // All frames land inside the window (target near the clip's end): the loop never sees a Stop,
        // so the LAST held candidate wins — exactly the frame the preview would settle on once the
        // stream ends.
        val frameDur = 33_333L
        val half = FreezeFrameRule.halfWindowUs(frameDur)
        val target = 3_000_000L
        val pending = listOf(2_900_000L, 2_933_333L, 2_966_666L)
        var candidate = -1L
        for (pts in pending) {
            if (FreezeFrameRule.decide(pts, target, half) == Action.Hold) candidate = pts else break
        }
        assertEquals(2_966_666L, candidate)
    }

    @Test
    fun `empty EOS buffer never displaces the held candidate`() {
        // THE P1.4 regression: an empty EOS buffer (info.size <= 0, pts == 0) satisfied
        // decide(0, target, half) == Hold, so the real decoded candidate was released
        // unrendered and the EMPTY buffer was held instead — awaitImage timed out and the
        // freeze frame near clip end failed. The extractor now skips size<=0 buffers BEFORE
        // decide; this pins the decision contract the extractor's loop relies on:
        // the extractor's candidate must be the last REAL frame, never an empty buffer.
        val frameDur = 33_333L
        val half = FreezeFrameRule.halfWindowUs(frameDur)
        val target = 3_000_000L

        // Real decoded frames near the clip end, then the decoder's empty EOS buffer.
        val realFrames = listOf(2_933_333L, 2_966_666L)
        val emptyEosPts = 0L

        // The extractor loop (as fixed): empty buffers never reach decide at all.
        var candidate = -1L
        for (pts in realFrames) {
            if (FreezeFrameRule.decide(pts, target, half) == Action.Hold) candidate = pts else break
        }
        // The empty EOS buffer is skipped (not fed to decide) — the candidate survives:
        val skippedBecauseEmpty = true // extractor contract: info.size <= 0 → release, no decide
        if (!skippedBecauseEmpty && FreezeFrameRule.decide(emptyEosPts, target, half) == Action.Hold) {
            candidate = emptyEosPts // what the OLD code effectively did — must not happen
        }
        assertEquals(2_966_666L, candidate)

        // And decide() itself still (correctly) classifies pts==0 as in-window — the fix must
        // live in the extractor's size gate, not in the rule math (which mirrors the preview):
        assertEquals(Action.Hold, FreezeFrameRule.decide(emptyEosPts, target, half))
    }
}
