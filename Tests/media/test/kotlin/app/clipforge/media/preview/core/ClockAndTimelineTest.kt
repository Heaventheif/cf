package app.clipforge.media.preview.core

import org.junit.Assert.*
import org.junit.Test

class MasterClockTest {
    @Test fun paused_clock_does_not_advance() {
        val t = ManualTimeSource(); val c = MasterClock(t)
        c.seek(1_000_000); t.advanceMs(500)
        assertEquals(1_000_000L, c.positionUs())
    }
    @Test fun playing_clock_follows_time() {
        val t = ManualTimeSource(); val c = MasterClock(t)
        c.seek(0); c.play(); t.advanceMs(250)
        assertEquals(250_000L, c.positionUs())
    }
    @Test fun pause_freezes_position() {
        val t = ManualTimeSource(); val c = MasterClock(t)
        c.play(); t.advanceMs(100); c.pause(); t.advanceMs(900)
        assertEquals(100_000L, c.positionUs())
    }
    @Test fun playAt_holds_until_start() {
        val t = ManualTimeSource(); val c = MasterClock(t)
        c.seek(5_000_000); c.playAt(t.nanos() + 100_000_000L)
        t.advanceMs(40); assertEquals(5_000_000L, c.positionUs())
        t.advanceMs(110); assertEquals(5_050_000L, c.positionUs())
    }
    @Test fun small_audio_error_is_slewed_not_jumped() {
        val t = ManualTimeSource(); val c = MasterClock(t)
        c.play(); t.advanceMs(1000)
        val before = c.positionUs()
        // audio says we are 20 ms AHEAD of the clock
        c.onAudioSample(before + 20_000, t.nanos())
        val after = c.positionUs()
        assertTrue("moved forward but by a bounded step", after - before in 1..2_000)
        assertEquals(0, c.hardSnaps)
    }
    @Test fun converges_to_audio_truth() {
        val t = ManualTimeSource(); val c = MasterClock(t)
        c.play()
        // audio hardware runs 0.5% fast vs system clock
        var audioUs = 0.0
        repeat(2000) {
            t.advanceMs(10); audioUs += 10_000 * 1.005
            c.onAudioSample(audioUs.toLong(), t.nanos())
        }
        val err = Math.abs(c.positionUs() - audioUs.toLong())
        assertTrue("clock tracks audio within 5ms, err=$err", err < 5_000)
    }
    @Test fun large_error_snaps() {
        val t = ManualTimeSource(); val c = MasterClock(t)
        c.play(); t.advanceMs(100)
        c.onAudioSample(900_000, t.nanos())
        assertEquals(1, c.hardSnaps)
        assertTrue(Math.abs(c.positionUs() - 900_000) < 1_000)
    }
    @Test fun position_never_goes_backwards_on_small_negative_correction() {
        val t = ManualTimeSource(); val c = MasterClock(t)
        c.play(); t.advanceMs(500)
        val p1 = c.positionUs()
        c.onAudioSample(p1 - 30_000, t.nanos())
        assertTrue(c.positionUs() >= p1)
    }
    @Test fun positionAtNanos_predicts_future() {
        val t = ManualTimeSource(); val c = MasterClock(t)
        c.play()
        assertEquals(16_000L, c.positionAtNanos(t.nanos() + 16_000_000L))
    }
}

class PreviewTimelineTest {
    private fun clip(id: String, track: Int, s: Long, e: Long, media: String = "m$id") =
        ClipSpec(id, media, track, s, e, 0, e - s)

    @Test fun active_half_open() {
        val tl = PreviewTimeline(listOf(clip("a", 0, 0, 1000), clip("b", 0, 1000, 2000)))
        assertEquals(listOf("a"), tl.activeAt(999).map { it.id })
        assertEquals(listOf("b"), tl.activeAt(1000).map { it.id })
        assertTrue(tl.activeAt(2000).isEmpty())
    }
    @Test fun overlap_returns_base_layer_first() {
        val tl = PreviewTimeline(listOf(clip("top", 1, 0, 1000), clip("base", 0, 0, 1000)))
        assertEquals(listOf("base", "top"), tl.activeAt(500).map { it.id })
    }
    @Test fun long_clip_found_after_many_short_ones() {
        val shorts = (1..50).map { clip("s$it", 1, it * 10L, it * 10L + 5) }
        val tl = PreviewTimeline(shorts + clip("long", 0, 0, 10_000))
        assertTrue(tl.activeAt(5_000).any { it.id == "long" })
    }
    @Test fun gap_detected_only_inside_content() {
        val tl = PreviewTimeline(listOf(clip("a", 0, 0, 1000), clip("b", 0, 2000, 3000)))
        assertTrue(tl.isGap(1500)); assertFalse(tl.isGap(500)); assertFalse(tl.isGap(3000))
        assertEquals(2000L, tl.nextStartAfter(1500))
    }
    @Test fun starting_within_horizon() {
        val tl = PreviewTimeline(listOf(clip("a", 0, 0, 1000), clip("b", 0, 1000, 2000), clip("c", 0, 5000, 6000)))
        assertEquals(listOf("b"), tl.startingWithin(500, 1000).map { it.id })
    }
    @Test fun sourceUs_mapping_matches_speed_and_clamps() {
        val c = ClipSpec("x", "m", 0, 1_000, 3_000, 10_000, 14_000, 2.0)
        assertEquals(10_000L, c.sourceUsAt(1_000)); assertEquals(12_000L, c.sourceUsAt(2_000))
        assertEquals(13_999L, c.sourceUsAt(9_999))
        assertEquals(2_000L, c.timelineUsAtSource(12_000))
    }
    @Test fun degenerate_clips_ignored() {
        assertEquals(0, PreviewTimeline(listOf(ClipSpec("z", "m", 0, 5, 5, 0, 0))).clips.size)
    }
}
