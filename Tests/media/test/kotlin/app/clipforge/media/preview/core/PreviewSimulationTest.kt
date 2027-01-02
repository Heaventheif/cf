package app.clipforge.media.preview.core

import app.clipforge.media.preview.core.DecoderAllocator.Resident
import org.junit.Assert.*
import org.junit.Test

/**
 * Whole-policy simulation: clock + pacer + allocator + frame selector against a fake decoder
 * (decodes ahead at 3x realtime into a bounded queue, like the backpressure of a real
 * MediaCodec).
 */
class PreviewSimulationTest {
    private class FakeDecoder(val clip: ClipSpec, startSourceUs: Long, val frameUs: Long) {
        val pending = ArrayDeque<Long>(); var next = startSourceUs; var rendered = -1L
        var seeks = 0
        fun decode(budget: Int) { var n = budget; while (n-- > 0 && pending.size < 4 && next < clip.sourceOutUs) { pending.addLast(next); next += frameUs } }
    }

    @Test fun ten_clip_timeline_plays_with_bounded_decoders_and_no_black_frames() {
        val frameUs = 33_333L
        // 10 consecutive 1 s clips; every second clip is a continuation (split) of the same file
        val clips = (0 until 10).map { i ->
            val file = "F${i / 2}"; val inUs = (i % 2) * 1_000_000L
            ClipSpec("c$i", file, 0, i * 1_000_000L, (i + 1) * 1_000_000L, inUs, inUs + 1_000_000L)
        }
        val tl = PreviewTimeline(clips); val alloc = DecoderAllocator()
        val t = ManualTimeSource(); val clock = MasterClock(t); val pacer = FramePacer(30)
        val period = 16_666_667L
        val decoders = HashMap<String, FakeDecoder>(); val resident = HashMap<String, Resident>()
        var opens = 0; var handoffs = 0; var maxResident = 0; var black = 0; var checked = 0
        val shown = HashMap<String, Long>()
        clock.seek(0); clock.play()

        for (v in 0 until 60 * 10) {
            t.advanceNanos(period)
            val now = t.nanos() / 1_000_000
            val d = pacer.onVsync(t.nanos(), period, clock)
            val pos = d.frameStartUs
            val plan = alloc.plan(pos, true, tl, resident, 3, now)
            plan.close.forEach { decoders.remove(it); resident.remove(it) }
            plan.handoffs.forEach { h ->
                val dec = decoders.remove(h.fromClipId)!!; resident.remove(h.fromClipId)
                decoders[h.to.id] = FakeDecoder(h.to, dec.next, frameUs).also { it.pending.addAll(dec.pending) }
                resident[h.to.id] = Resident(h.to, now, dec.next); handoffs++
            }
            plan.open.forEach { o -> decoders[o.clip.id] = FakeDecoder(o.clip, o.clip.sourceInUs, frameUs); resident[o.clip.id] = Resident(o.clip, now, o.clip.sourceInUs); opens++ }
            maxResident = maxOf(maxResident, decoders.size)
            decoders.values.forEach { it.decode(3) }                       // decoder threads run between vsyncs
            if (d.action != FramePacer.Action.RENDER) continue
            for (c in tl.activeAt(pos)) {
                val dec = decoders[c.id] ?: continue
                val target = c.sourceUsAt(pos)
                resident[c.id] = Resident(c.copy(), now, target)
                when (val r = FrameSelector.select(dec.pending.toList(), target, frameUs, dec.rendered)) {
                    is FrameSelector.Result.Show -> { repeat(r.dropBefore) { dec.pending.removeFirst() }; dec.rendered = dec.pending.removeFirst() }
                    else -> Unit
                }
                if (pos > 1_000_000) { checked++; if (dec.rendered < 0 || target - dec.rendered > 3 * frameUs) black++ }
            }
        }
        assertTrue("max resident $maxResident", maxResident <= 3)
        assertEquals("black/stale frames", 0, black)
        assertTrue("checked $checked", checked > 200)
        assertTrue("split clips must be handed over ($handoffs handoffs, $opens opens)", handoffs >= 3)
    }
}
