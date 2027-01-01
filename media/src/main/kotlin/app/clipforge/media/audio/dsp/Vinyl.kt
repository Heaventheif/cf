package app.clipforge.media.audio.dsp

/**
 * Vinyl: a slightly band-limited signal (40 Hz - 9 kHz), surface noise and random crackle
 * pops. The noise sources are deterministic, so the chain is reproducible.
 */
class Vinyl(noise: Double, crackle: Double, mix: Double) : AudioDspProcessor {

    private val mixGain = mix.coerceIn(0.0, 1.0).toFloat()
    private val noiseGain = noise.coerceIn(0.0, 1.0).toFloat() * NOISE_LEVEL
    private val crackleChance = crackle.coerceIn(0.0, 1.0).toFloat() * CRACKLE_CHANCE
    private val band = BiquadCascade(
        Biquad(Biquad.Type.HIGH_PASS, 40.0, 0.707),
        Biquad(Biquad.Type.LOW_PASS, 9000.0, 0.707),
    )
    private val surfaceFilter = Biquad(Biquad.Type.LOW_PASS, 6000.0, 0.707)
    private val noise = DspNoise()
    private val chance = DspNoise(seed = 0x9E3779B9.toInt())
    private var pop = 0f

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        val (bl, br) = band.process(l, r)
        val surface = surfaceFilter.processMono(noise.next()) * noiseGain
        if (chance.next() < crackleChance) pop = noise.next()
        pop *= POP_DECAY
        val wl = bl + surface + pop
        val wr = br + surface + pop
        return (l + mixGain * (wl - l)) to (r + mixGain * (wr - r))
    }

    override fun reset() {
        band.reset()
        surfaceFilter.reset()
        noise.reset()
        chance.reset()
        pop = 0f
    }

    private companion object {
        const val NOISE_LEVEL = 0.12f
        const val CRACKLE_CHANCE = 0.0006f
        const val POP_DECAY = 0.85f
    }
}
