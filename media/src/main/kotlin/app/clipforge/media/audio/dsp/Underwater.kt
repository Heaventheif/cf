package app.clipforge.media.audio.dsp

/**
 * Underwater: a resonant low-pass whose cutoff slowly sweeps (the wobbling "muffled" colour)
 * on top of a slow pitch-less warble from a deep modulated delay. [mix] blends with the dry.
 */
class Underwater(mix: Double) : AudioDspProcessor {

    private val mixGain = mix.coerceIn(0.0, 1.0).toFloat()
    private val warble = Chorus(rateHz = 0.4, depthMs = 4.0, wet = 0.6)
    private val lowpass = Biquad(Biquad.Type.LOW_PASS, CENTRE_HZ, 2.0)
    private val cutoffLfo = DspLfo(CUTOFF_RATE_HZ * UPDATE_EVERY)
    private var untilUpdate = 0

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        if (untilUpdate == 0) {
            val cutoff = CENTRE_HZ + CUTOFF_DEPTH_HZ * cutoffLfo.next()
            lowpass.configure(Biquad.Type.LOW_PASS, cutoff, 2.0, 0.0)
            untilUpdate = UPDATE_EVERY
        }
        untilUpdate--
        val (wl0, wr0) = warble.process(l, r)
        val (wl, wr) = lowpass.process(wl0, wr0)
        return (l + mixGain * (wl - l)) to (r + mixGain * (wr - r))
    }

    override fun reset() {
        warble.reset()
        lowpass.reset()
        cutoffLfo.reset()
        untilUpdate = 0
    }

    private companion object {
        const val UPDATE_EVERY = 32
        const val CENTRE_HZ = 700.0
        const val CUTOFF_DEPTH_HZ = 250.0
        const val CUTOFF_RATE_HZ = 0.3
    }
}
