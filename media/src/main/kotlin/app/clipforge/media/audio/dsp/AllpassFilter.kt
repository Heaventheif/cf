package app.clipforge.media.audio.dsp

/**
 * Schroeder allpass (Freeverb style): flat magnitude, a frequency-dependent phase shift that
 * smears the comb teeth of a reverb into a smooth tail.
 */
class AllpassFilter(private val delaySamples: Int) {

    private val line = DelayLine(delaySamples + 1)

    fun process(x: Float): Float {
        val delayed = line.tap(delaySamples)
        val y = delayed - x
        line.write(x + delayed * FEEDBACK)
        return y
    }

    fun reset() {
        line.reset()
    }

    private companion object {
        const val FEEDBACK = 0.5f
    }
}
