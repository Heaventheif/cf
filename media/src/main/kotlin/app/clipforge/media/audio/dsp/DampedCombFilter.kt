package app.clipforge.media.audio.dsp

/**
 * Damped feedback comb: a unit-DC-gain one-pole low-pass sits in the feedback path, so every
 * recirculation loses high-frequency energy — [damp] 0 leaves the tail bright, 1 dark. The
 * loop gain never exceeds [feedback] at any frequency, which keeps the tail decaying.
 */
class DampedCombFilter(private val delaySamples: Int, private val feedback: Float, damp: Float) {

    private val line = DelayLine(delaySamples + 1)
    private val coefficient = damp.coerceIn(0f, 1f) * MAX_COEFFICIENT
    private var lowpassed = 0f

    fun process(x: Float): Float {
        val y = line.tap(delaySamples)
        lowpassed = (1f - coefficient) * y + coefficient * lowpassed
        line.write(x + feedback * lowpassed)
        return y
    }

    fun reset() {
        line.reset()
        lowpassed = 0f
    }

    private companion object {
        /** Damp 1 must still pass a little energy, or the tail would be a pure DC tone. */
        const val MAX_COEFFICIENT = 0.95f
    }
}
