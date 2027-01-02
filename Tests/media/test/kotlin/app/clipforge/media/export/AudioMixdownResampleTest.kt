package app.clipforge.media.export

import app.clipforge.core.model.media.AudioSampleRate
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * a 44.1 kHz SOURCE must come out of the ONE 48 kHz mixdown/export path at the RIGHT LENGTH
 * (the output timeline grid owns the sample clock) and the RIGHT PITCH (linear interpolation
 * between decoded frames, never a rate-driven pitch shift).
 */
class AudioMixdownResampleTest {

    @Test
    fun `44_1kHz source ends up the right length and pitch after mixdown to 48kHz`() {
        // A 1.000 s, 440 Hz mono sine sampled at 44.1 kHz, as decoded frames:
        // frame i at t = i / 44_100 s with value sin(2·PI·440·i / 44_100).
        val srcRate = 44_100
        val hz = 440.0
        val c = AudioMixdown.Contribution(
            uri = "sine441.wav",
            sourceInUs = 0L, sourceOutUs = 1_000_000L,
            startUs = 0L, durationUs = 1_000_000L,   // the whole timeline
            speed = 1.0, volume = 1.0,
        )
        // Same grid math as AudioContributionDecoder: output frames at the ONE shared rate.
        val outRate = AudioSampleRate.HZ                      // 48_000
        val endOutIndex = 1_000_000L * outRate / 1_000_000L  // = 48_000
        var outIndex = 0L
        val out = HashMap<Long, Float>()                      // left channel by frame
        var prevT = 0.0
        var prevL = sin(0.0).toFloat()
        for (i in 1 until srcRate) {
            val ts = i * 1_000_000.0 / srcRate
            val v = sin(2 * PI * hz * i / srcRate).toFloat()
            outIndex = AudioMixdown.resampleSpan(
                c, outIndex, endOutIndex, 1.0,
                AudioMixResampler.SpanInput(prevT, prevL, prevL, ts, v, v),
            ) { idx, l, _ -> out[idx] = l }
            prevT = ts
            prevL = v
        }

        // LENGTH — the resampled contribution covers the whole 1 s output span: the covered duration
        // is within ONE output sample (only the final source frame's interpolation edge may be left
        // unwritten).
        val lastEmitted = out.keys.max()
        assertTrue("coverage ends at $lastEmitted", lastEmitted + 1 in (endOutIndex - 1)..endOutIndex)
        // Coverage is CONTIGUOUS from frame 0 — no holes in the timeline.
        assertTrue("holes in ${out.size} frames", (0L..lastEmitted).all { out.containsKey(it) })
        // PITCH — zero crossings at the 48 kHz output rate still count ~440 Hz. A wrong resample
        // (drop/dup or a source-rate clock) would read 440·48000/44100 ≈ 479 Hz or 440·44100/48000 ≈
        // 404 Hz.
        val samples = (0L..lastEmitted).map { out.getValue(it) }
        val crossings = samples.zipWithNext().count { (a, b) -> a > 0 != b > 0 }
        val measuredHz = crossings / 2.0 / (samples.size.toDouble() / outRate)
        assertTrue("measured $measuredHz Hz", abs(measuredHz - hz) < 2.0)
        // The amplitude survives the interpolation (no folding / garbage).
        assertTrue("peak ${samples.maxOf { it }}", samples.maxOf { it } > 0.9f)
        assertTrue("trough ${samples.minOf { it }}", samples.minOf { it } < -0.9f)
    }
}
