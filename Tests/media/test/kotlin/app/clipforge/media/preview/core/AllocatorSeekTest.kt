package app.clipforge.media.preview.core

import app.clipforge.media.preview.core.DecoderAllocator.*
import org.junit.Assert.*
import org.junit.Test

class DecoderAllocatorTest {
    private fun c(id: String, track: Int, s: Long, e: Long, media: String, inUs: Long = 0, speed: Double = 1.0) =
        ClipSpec(id, media, track, s, e, inUs, inUs + ((e - s) * speed).toLong(), speed)
    private val alloc = DecoderAllocator()

    @Test fun opens_active_and_preroll_while_playing() {
        val tl = PreviewTimeline(listOf(c("a", 0, 0, 2_000_000, "A"), c("b", 0, 2_000_000, 4_000_000, "B")))
        val p = alloc.plan(1_000_000, true, tl, emptyMap(), 4, 0)
        assertEquals(listOf("a"), p.active); assertEquals(listOf("b"), p.prerolling)
        assertEquals(setOf("a", "b"), p.open.map { it.clip.id }.toSet())
    }
    @Test fun paused_prerolls_only_very_close_clips() {
        val tl = PreviewTimeline(listOf(c("a", 0, 0, 2_000_000, "A"), c("b", 0, 2_000_000, 4_000_000, "B")))
        assertTrue(alloc.plan(1_000_000, false, tl, emptyMap(), 4, 0).prerolling.isEmpty())
        assertEquals(listOf("b"), alloc.plan(1_900_000, false, tl, emptyMap(), 4, 0).prerolling)
    }
    @Test fun budget_refuses_top_layers_first() {
        val tl = PreviewTimeline((0..3).map { c("l$it", it, 0, 1_000_000, "M$it") })
        val p = alloc.plan(100, false, tl, emptyMap(), 2, 0)
        assertEquals(listOf("l0", "l1"), p.active); assertEquals(listOf("l2", "l3"), p.refused)
        assertTrue(p.degraded)
    }
    @Test fun split_clip_hands_decoder_over_without_new_open() {
        // same file, B continues exactly where A ends
        val a = c("a", 0, 0, 2_000_000, "F", 0); val b = c("b", 0, 2_000_000, 4_000_000, "F", 2_000_000)
        val tl = PreviewTimeline(listOf(a, b))
        val res = mapOf("a" to Resident(a, 1000, 1_999_000))
        val p = alloc.plan(2_100_000, true, tl, res, 4, 1000)
        assertEquals(1, p.handoffs.size); assertEquals("a", p.handoffs[0].fromClipId); assertEquals("b", p.handoffs[0].to.id)
        assertTrue(p.open.isEmpty()); assertFalse("a" in p.close)
    }
    @Test fun no_handoff_when_not_contiguous_or_other_speed() {
        val a = c("a", 0, 0, 2_000_000, "F", 0)
        val gap = c("b", 0, 2_000_000, 4_000_000, "F", 5_000_000)
        val fast = c("d", 0, 2_000_000, 4_000_000, "F", 2_000_000, speed = 2.0)
        val res = mapOf("a" to Resident(a, 0, 1_999_000))
        assertTrue(alloc.plan(2_100_000, true, PreviewTimeline(listOf(a, gap)), res, 4, 0).handoffs.isEmpty())
        assertTrue(alloc.plan(2_100_000, true, PreviewTimeline(listOf(a, fast)), res, 4, 0).handoffs.isEmpty())
    }
    @Test fun no_handoff_when_donor_still_needed() {
        val a = c("a", 0, 0, 4_000_000, "F", 0); val b = c("b", 1, 1_000_000, 3_000_000, "F", 4_000_000)
        val res = mapOf("a" to Resident(a, 0, 1_500_000))
        assertTrue(alloc.plan(1_500_000, true, PreviewTimeline(listOf(a, b)), res, 4, 0).handoffs.isEmpty())
    }
    @Test fun idle_decoders_closed_after_grace_and_lru_evicted_when_over_budget() {
        val a = c("a", 0, 0, 1_000_000, "A"); val b = c("b", 0, 5_000_000, 6_000_000, "B"); val x = c("x", 0, 9_000_000, 9_500_000, "X")
        val tl = PreviewTimeline(listOf(a, b, x))
        val res = mapOf("a" to Resident(a, 0, 500_000), "x" to Resident(x, 9_000, 0))
        val p = alloc.plan(5_500_000, false, tl, res, 2, 10_000)
        assertEquals(setOf("a"), p.close.toSet())        // a is past the 2 s grace; x is fresh, fits next to b
        assertTrue(p.open.any { it.clip.id == "b" })
        val tight = alloc.plan(5_500_000, false, tl, res, 1, 10_000)
        assertTrue("x" in tight.close)
    }
    @Test fun resident_never_exceeds_budget() {
        val clips = (0..9).map { c("c$it", 0, it * 1_000_000L, it * 1_000_000L + 1_000_000, "M$it") }
        val tl = PreviewTimeline(clips)
        var res = mapOf<String, Resident>(); var now = 0L
        for (step in 0..90) {
            val t = step * 100_000L; now += 100
            val p = alloc.plan(t, true, tl, res, 3, now)
            val m = res.toMutableMap()
            p.close.forEach { m.remove(it) }
            p.handoffs.forEach { h -> m.remove(h.fromClipId); m[h.to.id] = Resident(h.to, now, h.to.sourceInUs) }
            p.open.forEach { m[it.clip.id] = Resident(it.clip, now, it.clip.sourceInUs) }
            m.replaceAll { id, r -> if (id in p.active) r.copy(lastUsedMs = now) else r }
            res = m
            assertTrue("step $step: ${res.size}", res.size <= 3)
        }
    }
    @Test fun source_change_recreates_decoder() {
        val old = c("a", 0, 0, 1_000_000, "OLD"); val new = old.copy(mediaKey = "NEW")
        val p = alloc.plan(10, false, PreviewTimeline(listOf(new)), mapOf("a" to Resident(old, 0, 0)), 4, 0)
        assertTrue("a" in p.close); assertTrue(p.open.any { it.clip.id == "a" })
    }
}

class SeekPolicyTest {
    private val fd = 33_333L
    private fun d(t: Long, r: Long, f: Long, m: SeekPolicy.Mode = SeekPolicy.Mode.EXACT) = SeekPolicy.decide(t, r, f, fd, m)
    @Test fun fresh_decoder_decodes_forward() = assertEquals(SeekPolicy.Action.ContinueForward, d(500_000, -1, -1))
    @Test fun same_frame_reuses() = assertEquals(SeekPolicy.Action.Reuse, d(1_010_000, 1_000_000, 1_100_000))
    @Test fun small_forward_continues_without_flush() = assertEquals(SeekPolicy.Action.ContinueForward, d(1_300_000, 1_000_000, 1_100_000))
    @Test fun backward_flushes() = assertTrue(d(800_000, 1_000_000, 1_100_000) is SeekPolicy.Action.FlushSeek)
    @Test fun long_forward_jump_flushes() = assertTrue(d(9_000_000, 1_000_000, 1_100_000) is SeekPolicy.Action.FlushSeek)
    @Test fun scrub_mode_is_carried() = assertEquals(SeekPolicy.Action.FlushSeek(SeekPolicy.Mode.SCRUB), d(0, 1_000_000, 1_100_000, SeekPolicy.Mode.SCRUB))
    @Test fun continuous_forward_scrub_never_flushes() {
        var r = 1_000_000L
        for (i in 1..40) { val a = d(r + 40_000, r, r + 100_000, SeekPolicy.Mode.SCRUB); assertTrue(a !is SeekPolicy.Action.FlushSeek); r += 40_000 }
    }
}

class SeekCoalescerTest {
    @Test fun only_latest_pending_survives() {
        val c = SeekCoalescer()
        assertEquals(100L, c.request(100))
        assertNull(c.request(200)); assertNull(c.request(300)); assertNull(c.request(400))
        assertEquals(400L, c.complete()); assertNull(c.complete())
        assertEquals(500L, c.request(500))
    }
    @Test fun generation_increases() {
        val c = SeekCoalescer(); val g0 = c.generation; c.request(1); c.request(2)
        assertTrue(c.generation >= g0 + 2)
    }
}

class FrameSelectorTest {
    private val fd = 33_333L
    @Test fun picks_newest_not_after_target_and_drops_older() {
        val r = FrameSelector.select(listOf(0, 33_333, 66_666, 100_000), 70_000, fd, -1) as FrameSelector.Result.Show
        assertEquals(2, r.index); assertEquals(2, r.dropBefore)
    }
    @Test fun half_frame_tolerance_is_stable_at_boundaries() {
        val a = FrameSelector.select(listOf(33_333), 20_000, fd, -1)
        assertTrue(a is FrameSelector.Result.Show)           // 33333 <= 20000 + 16666
        assertTrue(FrameSelector.select(listOf(33_333), 10_000, fd, -1) is FrameSelector.Result.Wait)
    }
    @Test fun hold_when_rendered_is_current() =
        assertEquals(FrameSelector.Result.Hold, FrameSelector.select(listOf(100_000), 66_000, fd, 66_666))
    @Test fun wait_when_decoder_behind() =
        assertEquals(FrameSelector.Result.Wait, FrameSelector.select(emptyList(), 66_000, fd, 0))
    @Test fun lag_reported_when_decoder_is_late() {
        val r = FrameSelector.select(listOf(0), 500_000, fd, -1) as FrameSelector.Result.Show
        assertEquals(500_000L, r.lagUs)
    }
}
