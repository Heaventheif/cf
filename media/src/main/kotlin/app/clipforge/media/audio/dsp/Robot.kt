package app.clipforge.media.audio.dsp

/**
 * Robot voice: ring modulation with a square carrier at [frequencyHz] — the harmonic series is
 * replaced by odd multiples of the carrier, the buzzy "dalek" tone. [mix] blends with the dry.
 */
class Robot(frequencyHz: Double, mix: Double) : AudioDspProcessor {

    private val mixGain = mix.coerceIn(0.0, 1.0).toFloat()
    private val lfo = DspLfo(frequencyHz)

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        val carrier = if (lfo.next() >= 0f) 1f else -1f
        val wl = l * carrier
        val wr = r * carrier
        return (l + mixGain * (wl - l)) to (r + mixGain * (wr - r))
    }

    override fun reset() {
        lfo.reset()
    }
}
