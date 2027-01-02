package app.clipforge.media.preview.core

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class AudioMixCoreTest {
    private fun sine(frames: Int, rate: Int, hz: Double, from: Int = 0): FloatArray {
        val a = FloatArray(frames * 2)
        for (i in 0 until frames) { val v = sin(2 * PI * hz * (i + from) / rate).toFloat(); a[i * 2] = v; a[i * 2 + 1] = v }
        return a
    }

    @Test fun resampler_identity_ratio() {
        val src = sine(480, 48000, 440.0); val out = FloatArray(src.size + 8)
        val r = LinearResampler(1.0); val n = r.process(src, 480, out)
        assertTrue(n in 478..480)
        for (i in 0 until n - 1) assertEquals(src[i * 2].toDouble(), out[i * 2].toDouble(), 1e-5)
    }
    @Test fun resampler_speed_changes_length() {
        val src = sine(4800, 48000, 100.0); val out = FloatArray(4800 * 2 * 3)
        assertEquals(2400.0, LinearResampler(2.0).process(src, 4800, out).toDouble(), 2.0)   // 2x speed → half
        assertEquals(9600.0, LinearResampler(0.5).process(src, 4800, out).toDouble(), 2.0)   // 0.5x → double
    }
    @Test fun resampler_chunking_does_not_change_output() {
        val src = sine(10_000, 44100, 300.0); val ratio = 44100.0 / 48000.0 * 1.25
        val whole = FloatArray(src.size * 2); val nWhole = LinearResampler(ratio).process(src, 10_000, whole)
        val r = LinearResampler(ratio); val chunked = FloatArray(src.size * 2); var o = 0
        var pos = 0
        for (size in listOf(137, 1000, 3, 4096, 2000, 2764)) {
            val part = src.copyOfRange(pos * 2, (pos + size) * 2)
            o += r.process(part, size, chunked, o); pos += size
        }
        assertTrue("len $nWhole vs $o", abs(nWhole - o) <= 1)
        for (i in 0 until minOf(nWhole, o) * 2) assertEquals(whole[i].toDouble(), chunked[i].toDouble(), 1e-4)
    }
    @Test fun ring_read_aligned_and_silence_outside() {
        val ring = AlignedPcmRing(1000); ring.reset(500)
        val data = FloatArray(200) { 1f }; assertEquals(100, ring.write(data, 0, 100))
        val out = FloatArray(40) { 9f }
        assertEquals(10, ring.read(590, 20, out))           // 590..599 real, 600..609 silence
        assertEquals(1f, out[0]); assertEquals(0f, out[19 * 2]); assertEquals(10L, ring.underrunFrames)
        assertEquals(0, ring.read(0, 5, FloatArray(10)))    // before base → silence
    }
    @Test fun ring_wraps_and_respects_capacity() {
        val ring = AlignedPcmRing(100); ring.reset(0)
        val a = FloatArray(160) { it.toFloat() }            // frames 0..79, value = interleaved index
        assertEquals(80, ring.write(a, 0, 80)); ring.discardBefore(60)
        assertEquals(80, ring.write(a, 0, 80))              // wraps; head = 160
        assertEquals(160L, ring.headFrame()); assertEquals(0, ring.writableFrames())
        val o = FloatArray(2); assertEquals(1, ring.read(79, 1, o)); assertEquals(158f, o[0])
        assertEquals(1, ring.read(80, 1, o)); assertEquals(0f, o[0])
    }
    @Test fun ring_threaded_producer_consumer_is_consistent() {
        val ring = AlignedPcmRing(4096); ring.reset(0)
        val total = 200_000
        // The producer and consumer hand off through a monitor: each waits for capacity/data
        // and notifies the other, so the test needs no timed sleeps or polling.
        val monitor = Object()
        val t = Thread {
            var f = 0
            while (f < total) {
                synchronized(monitor) {
                    while (true) {
                        val room = minOf(512, total - f, ring.writableFrames())
                        if (room > 0) {
                            val b = FloatArray(room * 2) { ((f + it / 2) % 997).toFloat() }
                            ring.write(b, 0, room); f += room
                            monitor.notifyAll()
                            break
                        }
                        monitor.wait()
                    }
                }
            }
        }; t.start()
        var read = 0L; val out = FloatArray(512 * 2); var bad = 0
        while (read < total) {
            val n = minOf(512L, total - read).toInt()
            synchronized(monitor) {
                while (ring.headFrame() < read + n) monitor.wait()
                ring.read(read, n, out)
                for (i in 0 until n) if (out[i * 2] != ((read + i) % 997).toFloat()) bad++
                read += n; ring.discardBefore(read)
                monitor.notifyAll()
            }
        }
        t.join(); assertEquals(0, bad)
    }
    @Test fun mixer_applies_fade_in_and_matches_export_formula() {
        val rate = 48000; val spec = AudioSourceSpec("a", 0, 1_000_000, 0, 1.0, 0.5, fadeInUs = 500_000)
        val block = FloatArray(rate / 10 * 2) { 1f }       // 100 ms of DC=1
        val out = FloatArray(block.size)
        AudioBlockMixer.mix(out, rate / 10, 0, rate, listOf(AudioBlockMixer.Active(spec, block)))
        assertEquals(0.0, out[0].toDouble(), 1e-3)
        val endIdx = (rate / 10 - 1) * 2
        assertEquals(0.5 * (99_979.0 / 500_000.0), out[endIdx].toDouble(), 0.01)
        assertEquals(spec.gainAt(250_000.0).toDouble(), 0.25, 1e-6)
    }
    @Test fun mixer_sums_sources_and_limits_once() {
        val rate = 48000; val s1 = AudioSourceSpec("a", 0, 1_000_000, 0, 1.0, 1.0); val s2 = s1.copy(id = "b")
        val blk = FloatArray(200) { 0.8f }; val out = FloatArray(200)
        AudioBlockMixer.mix(out, 100, 0, rate, listOf(AudioBlockMixer.Active(s1, blk), AudioBlockMixer.Active(s2, blk)),
            limiter = { v -> if (v > 1f) 1f else v })
        assertEquals(1.0, out[10].toDouble(), 1e-6)
    }
    @Test fun mixer_outside_source_span_is_silent() {
        val rate = 48000; val spec = AudioSourceSpec("a", 1_000_000, 500_000, 0, 1.0, 1.0)
        val out = FloatArray(200); AudioBlockMixer.mix(out, 100, 0, rate, listOf(AudioBlockMixer.Active(spec, FloatArray(200) { 1f })))
        assertTrue(out.all { it == 0f })
    }
    @Test fun scheduler_and_source_mapping() {
        val s = AudioSourceSpec("a", 1_000_000, 2_000_000, 5_000_000, 2.0, 1.0)
        assertEquals(1, AudioScheduler.activeIn(listOf(s), 2_500_000, 2_600_000).size)
        assertEquals(0, AudioScheduler.activeIn(listOf(s), 3_000_000, 4_000_000).size)
        assertEquals(7_000_000L, s.sourceUsAt(2_000_000))
        assertEquals(48_000L, AudioTime.usToFrames(1_000_000, 48000))
    }
}
