package app.clipforge.media.export

import app.clipforge.core.model.media.AudioSampleRate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * DEFECT C + DEFECT D regressions (pure decisions — the codec seam is a concrete MediaCodec
 * with no interface, so the testable surface is the extracted decision logic).
 *
 * DEFECT C: `queueSilenceInput` queues END_OF_STREAM on the current input buffer exactly when
 * the silence tail is empty (frames <= 0), and `feedInput` must take its `sawInputEOS` from
 * THAT return value. The old re-derived condition (`mixSpanUs >= durationUs`) encodes the
 * same fact only through the invariant `lastWavInputPtsUs < mixSpanUs` — when the last WAV
 * feed lands at/past the timeline end, the return value says "EOS queued" while the
 * condition says nothing, and the next exhausted read queued a SECOND EOS.
 *
 * DEFECT D: the drain loop must abort on CONSECUTIVE no-progress steps, never on a total-step
 * count (the loop encodes the whole audio track — long audio legitimately needs thousands of
 * productive steps).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AacTrackEncoderEosTest {

    // ───────── DEFECT C: the EOS decision comes from the return value ─────────

    /**
     * The exact defect shape: the last WAV-fed pts lands at the timeline end, so the tail
     * start (max(mixSpan, lastPts+1)) is AT the end — empty tail, EOS queued INSIDE the
     * silence feed — while the old re-derived condition (mixSpanUs >= durationUs) is FALSE.
     * The return value is the only correct source for sawInputEOS.
     */
    @Test
    fun `an empty tail queues the EOS inside the feed even when the old condition was false`() {
        val mixSpanUs = 9_950_000L          // nominal mix span…
        val lastWavInputPtsUs = 9_999_999L  // …but the last feed's pts is at the timeline end
        val durationUs = 10_000_000L

        val fromUs = AacTrackEncoder.silenceFromUs(mixSpanUs, lastWavInputPtsUs)
        assertEquals(10_000_000L, fromUs)   // after the last fed microsecond

        // queueSilenceInput's frames<=0 branch fires (return true = EOS queued):
        assertTrue(
            "tail start at/after the end is empty — the EOS is queued inside",
            AacTrackEncoder.silenceTailIsEmpty(fromUs, durationUs),
        )
        // …while the OLD condition the caller used to re-derive sawInputEOS is FALSE:
        assertFalse(
            "the old re-derived condition misses this case (that was the defect)",
            mixSpanUs >= durationUs,
        )
    }

    /** A REAL tail (≥ one frame of gap) does not queue the EOS — the next read does. */
    @Test
    fun `a full tail is not empty and leaves the EOS to the next exhausted read`() {
        val mixSpanUs = 10_000_000L
        val durationUs = mixSpanUs + 1_000_000L   // 1 s of silence — many AAC frames
        val fromUs = AacTrackEncoder.silenceFromUs(mixSpanUs, lastWavInputPtsUs = mixSpanUs - 1L)

        assertEquals(10_000_000L, fromUs)
        assertFalse(AacTrackEncoder.silenceTailIsEmpty(fromUs, durationUs))
        // SilenceGenerator.framesFor corroborates: 1 s @ 48 kHz = 48,000 frames.
        assertEquals(48_000L, SilenceGenerator.framesFor(fromUs, durationUs, AudioSampleRate.HZ))
    }

    /**
     * The empty/real boundary is exact: framesFor's ceil makes ANY positive gap at least one
     * frame (1 µs at 48 kHz → ceil(0.048) = 1), so the empty tail is precisely toUs <= fromUs
     * — the zero-length and inverted spans.
     */
    @Test
    fun `only a zero-length or inverted tail is empty - any positive gap rounds up to a frame`() {
        assertTrue(AacTrackEncoder.silenceTailIsEmpty(5_000_000L, 5_000_000L))   // zero-length
        assertTrue(AacTrackEncoder.silenceTailIsEmpty(5_000_001L, 5_000_000L))   // inverted
        assertFalse(AacTrackEncoder.silenceTailIsEmpty(5_000_000L, 5_000_001L))  // 1 µs → 1 frame
    }

    /** The tail-start rule: strictly after the last WAV-fed microsecond, never before. */
    @Test
    fun `silence starts after the last wav-fed microsecond for strictly increasing pts`() {
        // Nominal case: the mix span is past the last fed pts.
        assertEquals(5_000_000L, AacTrackEncoder.silenceFromUs(5_000_000L, 4_999_999L))
        // The WAV fed to exactly the nominal span: start one µs after THAT.
        assertEquals(5_000_001L, AacTrackEncoder.silenceFromUs(5_000_000L, 5_000_000L))
        // No WAV data at all: the tail starts at 0.
        assertEquals(0L, AacTrackEncoder.silenceFromUs(0L, -1L))
    }

    // ───────── DEFECT D: consecutive-idle stall detection ─────────

    /** A stalled fake (never any progress) throws after exactly `limit` idle records. */
    @Test
    fun `a stalled encoder throws after the limit of consecutive idle steps`() {
        var thrown: IllegalStateException? = null
        val guard = AacIdleStepGuard(limit = 5) {
            throw IllegalStateException("stalled at ${AacIdleStepGuard::class.simpleName}")
        }
        try {
            repeat(4) { guard.record(madeProgress = false) }
            assertEquals(4, guard.consecutiveIdle)   // not yet
            guard.record(madeProgress = false)       // 5th consecutive idle → stall
        } catch (e: IllegalStateException) {
            thrown = e
        }
        assertTrue(
            "the 5th consecutive idle step must throw",
            thrown != null,
        )
    }

    /** A long run of PRODUCTIVE steps never throws, however many there are. */
    @Test
    fun `a long run of productive steps never throws`() {
        val guard = AacIdleStepGuard(limit = 5)
        repeat(10_000) {
            guard.record(madeProgress = true)
        }
        assertEquals(0, guard.consecutiveIdle)
    }

    /** Progress RESETS the counter — long audio with idle waits between bursts never trips it. */
    @Test
    fun `intermittent idle steps are forgiven by any progress`() {
        val guard = AacIdleStepGuard(limit = 500)
        // The realistic pattern: bursts of productive steps with a few idle 10 ms waits
        // between them (codec briefly busy) — 499,000 steps, far past any total cap.
        repeat(1_000) {
            repeat(499) { guard.record(madeProgress = false) }   // just under the limit
            guard.record(madeProgress = true)                    // reset
        }
        assertEquals(0, guard.consecutiveIdle)
    }

    /** The default guard throws the named stall reason at the drain limit. */
    @Test
    fun `the default guard throws the named stall reason at the drain limit`() {
        val guard = AacIdleStepGuard()
        var reason: String? = null
        try {
            repeat(AacTrackEncoder.EOS_DRAIN_LIMIT) { guard.record(madeProgress = false) }
        } catch (e: IllegalStateException) {
            reason = e.message
        }
        assertTrue(
            "the stall reason must name the consecutive-idle rule",
            reason?.contains("consecutive") == true && reason?.contains("stalled") == true,
        )
    }
}
