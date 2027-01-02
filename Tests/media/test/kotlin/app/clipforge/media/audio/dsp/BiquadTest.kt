package app.clipforge.media.audio.dsp

import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** RBJ biquad responses measured on steady sine waves (RMS of the last half second). */
class BiquadTest {

    private fun rmsAt(biquad: Biquad, frequencyHz: Double): Double {
        biquad.reset()
        val frames = DspMath.SAMPLE_RATE
        var acc = 0.0
        var count = 0
        for (n in 0 until frames) {
            val x = sin(2.0 * PI * frequencyHz * n / DspMath.SAMPLE_RATE).toFloat() * 0.5f
            val (y, _) = biquad.process(x, x)
            if (n >= frames / 2) {
                acc += y.toDouble() * y
                count++
            }
        }
        return sqrt(acc / count)
    }

    @Test
    fun `low-pass attenuates a 10 kHz sine more than a 100 Hz sine`() {
        val lp = Biquad(Biquad.Type.LOW_PASS, 1000.0, 0.707)
        val low = rmsAt(lp, 100.0)
        val high = rmsAt(lp, 10_000.0)
        assertEquals(0.5 / sqrt(2.0), low, 0.01)
        assertTrue("10 kHz rms $high should be far below 100 Hz rms $low", high < low * 0.05)
    }

    @Test
    fun `high-pass attenuates a 100 Hz sine more than a 10 kHz sine`() {
        val hp = Biquad(Biquad.Type.HIGH_PASS, 1000.0, 0.707)
        val low = rmsAt(hp, 100.0)
        val high = rmsAt(hp, 10_000.0)
        assertEquals(0.5 / sqrt(2.0), high, 0.01)
        assertTrue("100 Hz rms $low should be far below 10 kHz rms $high", low < high * 0.05)
    }

    @Test
    fun `peaking boosts the centre frequency and leaves a distant frequency alone`() {
        val peak = Biquad(Biquad.Type.PEAKING, 1000.0, 1.0, 9.0)
        val atCentre = rmsAt(peak, 1000.0)
        val away = rmsAt(peak, 100.0)
        val expected = 0.5 / sqrt(2.0) * Math.pow(10.0, 9.0 / 20.0)
        assertEquals(expected, atCentre, 0.02)
        assertEquals(0.5 / sqrt(2.0), away, 0.02)
    }

    @Test
    fun `notch removes its centre frequency and shelves are flat far from the corner`() {
        val notch = Biquad(Biquad.Type.NOTCH, 1000.0, 10.0)
        assertTrue(rmsAt(notch, 1000.0) < 0.01)
        assertEquals(0.5 / sqrt(2.0), rmsAt(notch, 4000.0), 0.01)

        val lowShelf = Biquad(Biquad.Type.LOW_SHELF, 200.0, 0.707, 6.0)
        assertEquals(0.5 / sqrt(2.0) * Math.pow(10.0, 6.0 / 20.0), rmsAt(lowShelf, 50.0), 0.02)
        assertEquals(0.5 / sqrt(2.0), rmsAt(lowShelf, 8000.0), 0.02)
    }

    @Test
    fun `reset clears the state and non-finite input never poisons the filter`() {
        val biquad = Biquad(Biquad.Type.LOW_PASS, 1000.0, 0.707)
        biquad.process(Float.NaN, Float.POSITIVE_INFINITY)
        biquad.reset()
        val (l, r) = biquad.process(0.25f, -0.25f)
        val (freshL, freshR) = Biquad(Biquad.Type.LOW_PASS, 1000.0, 0.707).process(0.25f, -0.25f)
        assertEquals(freshL, l, 0f)
        assertEquals(freshR, r, 0f)
    }
}
