package app.clipforge.media.audio.dsp

import kotlin.math.abs
import kotlin.math.log10
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pass-band magnitude of the lowest designs the effect schema allows. The coefficients were
 * Float until `Tests/formal` (Octave stage) measured a 12 dB low shelf at 20 Hz delivering 11.89 dB
 * and a 10 Hz / Q 100 peaking band 16 dB off: the float spacing of `a1 ~ -2` is comparable to `1 -
 * cos(w0)` there. Double coefficients keep every design well inside 0.01 dB, a bound the Float
 * coefficients fail.
 */
class BiquadPrecisionTest {

    /**
     * Steady-state gain for a constant input: mean output over the last window, after a long
     * warm-up.
     */
    private fun dcGain(
        filter: Biquad,
        input: Float = 0.25f,
        warmUp: Int = 200_000,
        window: Int = 8_192,
    ): Double {
        var acc = 0.0
        for (n in 0 until warmUp + window) {
            val y = filter.processMono(input)
            if (n >= warmUp) acc += y.toDouble()
        }
        return acc / window / input
    }

    private fun gainErrorDb(gain: Double, expectedDb: Double): Double =
        abs(20.0 * log10(gain) - expectedDb)

    @Test
    fun `low shelf at the lowest schema frequency delivers its rated gain`() {
        for (gainDb in listOf(-12.0, 12.0)) {
            val filter = Biquad(Biquad.Type.LOW_SHELF, 20.0, 0.707, gainDb)
            val error = gainErrorDb(dcGain(filter), gainDb)
            assertTrue("low shelf 20 Hz ${gainDb} dB: gain error $error dB", error < 0.01)
        }
    }

    @Test
    fun `low pass is unity at DC down to the clamp frequency`() {
        for (f in listOf(10.0, 20.0, 200.0)) {
            val filter = Biquad(Biquad.Type.LOW_PASS, f, 0.707)
            val error = gainErrorDb(dcGain(filter), 0.0)
            assertTrue("low pass $f Hz: gain error $error dB", error < 0.01)
        }
    }

    @Test
    fun `hum removal notch is unity at DC`() {
        val filter = Biquad(Biquad.Type.NOTCH, 50.0, 30.0)
        val error = gainErrorDb(dcGain(filter), 0.0)
        assertTrue("notch 50 Hz Q 30: gain error $error dB", error < 0.01)
    }
}
