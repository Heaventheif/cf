package app.clipforge.media.audio.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A non-finite filter parameter must never produce NaN coefficients (defense in depth). */
class BiquadNonFiniteConfigTest {

    @Test
    fun `non-finite frequency q and gain fall back to finite defaults`() {
        for (type in Biquad.Type.entries) {
            val biquad = Biquad(type, Double.NaN, Double.NaN, Double.NaN)
            var out = 0f
            for (i in 0 until 100) out = biquad.processMono(0.5f)
            assertTrue("$type -> $out", out.isFinite())
            biquad.configure(type, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN)
            for (i in 0 until 100) out = biquad.processMono(0.5f)
            assertTrue("$type -> $out", out.isFinite())
        }
    }

    @Test
    fun `finite parameters are unchanged by the guard`() {
        val a = Biquad(Biquad.Type.LOW_PASS, 440.0, 0.707, 0.0)
        val b = Biquad(Biquad.Type.LOW_PASS, 440.0, 0.707, 0.0)
        assertEquals(a.processMono(0.25f), b.processMono(0.25f), 0f)
    }
}
