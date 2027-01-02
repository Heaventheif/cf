package app.clipforge.media.preview.core

import org.junit.Assert.*
import org.junit.Test

class AudioPositionTrackerTest {
    private val rate = 48_000
    private fun tracker(restart: Long = 0, base: Long = 0, start: Long = 1_000_000_000L) =
        AudioPositionTracker(rate).also { it.reset(restart, base, start) }

    @Test fun valid_timestamp_maps_to_timeline() {
        val t = tracker(restartTimelineFrameOf(48_000))
        val s = t.onTimestamp(24_000, 1_200_000_000L, 1_210_000_000L, 100_000)!!
        assertEquals(1_500_000L, s.audibleTimelineUs)            // restart 1.0 s + 0.5 s played
        assertEquals(1_200_000_000L, s.atNanos)
        assertTrue(t.hasAdvancingTimestamp)
    }
    private fun restartTimelineFrameOf(f: Long) = f

    @Test fun stale_timestamp_from_before_start_is_rejected() =
        assertNull(tracker().onTimestamp(10_000, 900_000_000L, 1_010_000_000L, 50_000))

    @Test fun zero_progress_and_duplicates_carry_no_information() {
        val t = tracker()
        assertNull(t.onTimestamp(0, 1_100_000_000L, 1_110_000_000L, 5_000))
        assertNotNull(t.onTimestamp(480, 1_100_000_000L, 1_110_000_000L, 5_000))
        assertNull(t.onTimestamp(480, 1_100_000_000L, 1_120_000_000L, 5_000))
    }
    @Test fun far_away_timestamp_is_garbage() =
        assertNull(tracker().onTimestamp(480, 9_000_000_000L, 1_110_000_000L, 5_000))

    @Test fun position_is_clamped_to_written_frames() {
        val s = tracker().onTimestamp(100_000, 1_100_000_000L, 1_110_000_000L, 4_800)!!
        assertEquals(100_000L, s.audibleTimelineUs)             // 4800 frames = 100 ms
    }
    @Test fun baseline_head_is_subtracted() {
        val s = tracker(base = 5_000).onTimestamp(5_000 + 4_800, 1_100_000_000L, 1_110_000_000L, 48_000)!!
        assertEquals(100_000L, s.audibleTimelineUs)
    }
    @Test fun fallback_only_after_timestamps_stop() {
        val t = tracker()
        assertFalse(t.needsFallback(1_100_000_000L))
        assertTrue(t.needsFallback(1_700_000_000L))
        t.onTimestamp(480, 1_690_000_000L, 1_700_000_000L, 5_000)
        assertFalse(t.needsFallback(1_900_000_000L))
    }
    @Test fun head_position_fallback_is_smoothed_against_quantisation() {
        // Head advances in 960-frame (20 ms) jumps although real playback is continuous; the estimate must stay near truth.
        val t = tracker(start = 0)
        var maxErr = 0L
        var now = 0L
        for (i in 1..400) {
            now += 5_000_000L                                       // every 5 ms
            val trueFrames = now * rate / 1_000_000_000L
            val head = (trueFrames / 960) * 960                     // quantised
            val s = t.onHeadPosition(head, now, trueFrames + 2_000) ?: continue
            if (i > 60) maxErr = maxOf(maxErr, kotlin.math.abs(s.audibleTimelineUs - now / 1_000L))
        }
        assertTrue("max error $maxErr us", maxErr < 25_000)
    }
    @Test fun reset_forgets_session() {
        val t = tracker(); t.onTimestamp(480, 1_100_000_000L, 1_110_000_000L, 5_000)
        t.reset(0, 0, 2_000_000_000L); assertFalse(t.hasAdvancingTimestamp)
        assertNull(t.onTimestamp(480, 1_100_000_000L, 2_010_000_000L, 5_000))
    }
}
