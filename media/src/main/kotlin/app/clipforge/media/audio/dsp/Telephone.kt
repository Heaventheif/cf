package app.clipforge.media.audio.dsp

import kotlin.math.tanh

/** Telephone: the 300 Hz - 3.4 kHz handset band plus a little saturation. [mix] blends with the dry. */
class Telephone(mix: Double) : AudioDspProcessor {

    private val mixGain = mix.coerceIn(0.0, 1.0).toFloat()
    private val band = BiquadCascade(
        Biquad(Biquad.Type.HIGH_PASS, 300.0, 0.707),
        Biquad(Biquad.Type.LOW_PASS, 3400.0, 0.707),
    )

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        val (bl, br) = band.process(l, r)
        val wl = tanh(DRIVE * bl) * LEVEL
        val wr = tanh(DRIVE * br) * LEVEL
        return (l + mixGain * (wl - l)) to (r + mixGain * (wr - r))
    }

    override fun reset() {
        band.reset()
    }

    private companion object {
        const val DRIVE = 2.5f
        const val LEVEL = 0.9f
    }
}
