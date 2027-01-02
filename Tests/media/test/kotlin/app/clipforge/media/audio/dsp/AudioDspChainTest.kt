package app.clipforge.media.audio.dsp

import app.clipforge.core.model.audio.AudioEffectSchema
import app.clipforge.core.model.project.EffectInstance
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The shared chain: identity when empty, robust for every effect, musically plausible results. */
class AudioDspChainTest {

    private var nextId = 0

    private fun effect(typeId: String, vararg params: Pair<String, Double>, enabled: Boolean = true) =
        EffectInstance(
            id = "afx-${nextId++}",
            typeId = typeId,
            parameters = AudioEffectSchema.defaultsFor(typeId) + params.toMap(),
            enabled = enabled,
        )

    private fun chain(vararg effects: EffectInstance) = AudioDspChain.forEffects(effects.toList())

    private fun run(c: AudioDspChain, frames: Int, gen: (Int) -> Pair<Float, Float>): FloatArray {
        c.reset()
        val out = FloatArray(frames * 2)
        for (n in 0 until frames) {
            val (l, r) = gen(n)
            val (yl, yr) = c.process(l, r)
            out[n * 2] = yl
            out[n * 2 + 1] = yr
        }
        return out
    }

    /** Deterministic "random" stereo signal at the given amplitude. */
    private fun noise(gen: Random, amplitude: Float = 0.45f): Pair<Float, Float> =
        (gen.nextFloat() * 2f - 1f) * amplitude to (gen.nextFloat() * 2f - 1f) * amplitude

    @Test
    fun `an empty chain is the identity`() {
        val c = chain()
        assertTrue(c.isEmpty)
        assertEquals(0.3f to -0.7f, c.process(0.3f, -0.7f))
    }

    @Test
    fun `unknown type ids, disabled effects and zero intensity are skipped`() {
        assertTrue(chain(effect("audio.fx.nope")).isEmpty)
        assertTrue(chain(effect("effect.blur", "intensity" to 0.5)).isEmpty)
        assertTrue(chain(effect("audio.fx.echo", enabled = false)).isEmpty)
        // Intensity 0 renders the dry input (the chain itself is not empty).
        val dry = chain(effect("audio.fx.distortion", "intensity" to 0.0))
        assertFalse(dry.isEmpty)
        assertEquals(0.3f, dry.process(0.3f, 0.3f).first, 0f)
    }

    @Test
    fun `compressor reduces the peak of a burst`() {
        val burst = chain(effect("audio.dynamics.compressor"))
        val frames = DspMath.SAMPLE_RATE
        val inputPeak = 0.9f
        val out = run(burst, frames) { n ->
            val x = if (n > frames / 5) sin(2.0 * PI * 1000.0 * n / DspMath.SAMPLE_RATE).toFloat() * inputPeak else 0f
            x to x
        }
        // The last quarter of the burst: the gain has long settled.
        val outputPeak = (frames * 3 / 4 until frames).maxOf { n -> maxOf(abs(out[n * 2]), abs(out[n * 2 + 1])) }
        assertTrue("input $inputPeak output $outputPeak", outputPeak < inputPeak * 0.6)
    }

    @Test
    fun `limiter never exceeds its threshold plus 0_1 dB`() {
        val ceiling = Math.pow(10.0, (-6.0 + 0.1) / 20.0).toFloat()
        val limiter = chain(effect("audio.dynamics.limiter", "thresholdDb" to -6.0))
        val gen = Random(11)
        var inputMax = 0f
        val out = run(limiter, DspMath.SAMPLE_RATE / 2) {
            val (l, r) = noise(gen, amplitude = 1f)
            inputMax = maxOf(inputMax, abs(l), abs(r))
            l to r
        }
        // The input really crosses the ceiling, so the assertion below is not vacuous.
        assertTrue(inputMax > ceiling)
        assertTrue(out.all { it.isFinite() })
        assertTrue("max ${out.max()}", out.all { abs(it) <= ceiling })
    }

    @Test
    fun `reverb and echo tails decay`() {
        val frames = DspMath.SAMPLE_RATE
        fun impulse(n: Int) = if (n == 0) 0.5f to 0.5f else 0f to 0f
        fun energy(out: FloatArray, from: Int, to: Int) =
            (from until to).sumOf { (out[it * 2].toDouble() * out[it * 2]).toDouble() }

        val reverb = run(chain(effect("audio.fx.reverb", "wet" to 1.0)), frames, ::impulse)
        val early = energy(reverb, 0, frames / 2)
        val late = energy(reverb, frames / 2, frames)
        assertTrue(early > 1e-6)
        assertTrue("reverb early $early late $late", late < early * 0.2)

        val echo = run(chain(effect("audio.fx.echo", "feedback" to 0.5, "wet" to 1.0)), frames, ::impulse)
        val echoEarly = energy(echo, 1, frames / 2)
        val echoLate = energy(echo, frames / 2, frames)
        assertTrue(echoEarly > 1e-6)
        assertTrue("echo early $echoEarly late $echoLate", echoLate < echoEarly * 0.2)
    }

    @Test
    fun `no effect ever produces NaN or infinity on a random signal`() {
        val gen = Random(42)
        for (spec in AudioEffectSchema.all) {
            for (extremes in listOf(false, true)) {
                val params = spec.params.drop(1).map { p ->
                    p.key to if (extremes) (if (p.key.hashCode() % 2 == 0) p.min else p.max) else p.default
                }.toTypedArray()
                val out = run(chain(effect(spec.typeId, *params)), DspMath.SAMPLE_RATE / 4, { noise(gen) })
                val bad = out.indices.firstOrNull { !out[it].isFinite() || abs(out[it]) > 1.0f }
                assertTrue("${spec.typeId} extremes=$extremes sample $bad=${bad?.let { out[it] }}", bad == null)
            }
        }
    }

    @Test
    fun `bitcrusher quantizes to the bit depth`() {
        val crusher = chain(effect("audio.fx.bitcrusher", "bits" to 2.0, "sampleRateHz" to 48_000.0))
        val gen = Random(7)
        val out = run(crusher, 4_000, { noise(gen) })
        // 2 bits: only half-scale steps survive (the dry/wet mix defaults to fully wet).
        assertTrue(out.all { v -> abs(v * 2f - round(v * 2f)) < 1e-4f })
        val fine = run(
            chain(effect("audio.fx.bitcrusher", "bits" to 16.0, "sampleRateHz" to 48_000.0)),
            4_000,
            { noise(Random(7)) },
        )
        assertTrue(fine.indices.any { i -> abs(fine[i] - out[i]) > 1e-3f })
    }

    @Test
    fun `stereo widen keeps the mono sum`() {
        val widen = chain(effect("audio.enhance.stereowiden", "width" to 2.0))
        val gen = Random(3)
        var maxDiff = 0f
        repeat(2_000) {
            val (l, r) = noise(gen, amplitude = 0.2f)
            val (yl, yr) = widen.process(l, r)
            maxDiff = maxOf(maxDiff, abs((yl + yr) - (l + r)))
        }
        assertTrue("mono sum drifted by $maxDiff", maxDiff < 1e-5f)
    }

    @Test
    fun `echo produces a delayed copy of an impulse`() {
        val delaySamples = 480   // 10 ms at 48 kHz
        val echo = chain(effect("audio.fx.echo", "delayMs" to 10.0, "feedback" to 0.0, "wet" to 1.0))
        val out = run(echo, delaySamples * 2, { n -> if (n == 0) 0.5f to 0.5f else 0f to 0f })
        assertEquals(0.5f, out[0], 1e-6f)
        for (n in 1 until delaySamples) assertEquals("sample $n", 0f, out[n * 2], 1e-6f)
        assertEquals(0.5f, out[delaySamples * 2], 1e-4f)
        assertEquals(0.5f, out[delaySamples * 2 + 1], 1e-4f)
    }

    @Test
    fun `a non-finite input sample is neutralized instead of poisoning the chain`() {
        val c = chain(effect("audio.eq.lowshelf"))
        val (l, r) = c.process(Float.NaN, Float.POSITIVE_INFINITY)
        assertEquals(0f, l, 0f)
        assertEquals(0f, r, 0f)
        val (l2, r2) = c.process(0.5f, 0.5f)
        assertTrue(l2.isFinite() && r2.isFinite())
        assertFalse(c.isEmpty)
    }

    @Test
    fun `channel control and mono downmix route the channels`() {
        assertEquals(0.2f to 0.2f, ChannelControl(1).process(0.2f, 0.8f))
        assertEquals(0.8f to 0.8f, ChannelControl(2).process(0.2f, 0.8f))
        assertEquals(0.8f to 0.2f, ChannelControl(3).process(0.2f, 0.8f))
        assertEquals(0.2f to 0.8f, ChannelControl(0).process(0.2f, 0.8f))
        assertEquals(0.5f to 0.5f, MonoDownmix().process(0.2f, 0.8f))
        // Through the chain: the schema row reaches the processor.
        val swap = AudioDspChain.forEffects(
            listOf(EffectInstance(id = "c", typeId = "audio.enhance.channels", parameters = mapOf("intensity" to 1.0, "mode" to 3.0))),
        )
        assertEquals(0.8f to 0.2f, swap.process(0.2f, 0.8f))
    }
}

