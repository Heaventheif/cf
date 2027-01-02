package app.clipforge.media.audio.dsp

/**
 * Radio: a narrow mid band (small speaker) plus band-limited static. The noise is the same on
 * both channels (one transmitter, one receiver) and deterministic.
 */
class Radio(noise: Double, mix: Double) : AudioDspProcessor {

    private val mixGain = mix.coerceIn(0.0, 1.0).toFloat()
    private val noiseGain = noise.coerceIn(0.0, 1.0).toFloat() * NOISE_LEVEL
    private val band = BiquadCascade(
        Biquad(Biquad.Type.HIGH_PASS, 400.0, 0.707),
        Biquad(Biquad.Type.LOW_PASS, 5000.0, 0.707),
    )
    private val staticFilter = Biquad(Biquad.Type.BAND_PASS, 3000.0, 0.5)
    private val noise = DspNoise()

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        val (bl, br) = band.process(l, r)
        val staticSample = staticFilter.processMono(noise.next()) * noiseGain
        val wl = bl + staticSample
        val wr = br + staticSample
        return (l + mixGain * (wl - l)) to (r + mixGain * (wr - r))
    }

    override fun reset() {
        band.reset()
        staticFilter.reset()
        noise.reset()
    }

    private companion object {
        const val NOISE_LEVEL = 0.5f
    }
}
