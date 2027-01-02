package app.clipforge.media.audio.dsp

/**
 * Feedback comb: y[n] = x[n - D] + feedback * y[n - D]. An impulse repeats every D samples,
 * each repeat scaled by [feedback] — the body of echo, delay, flanger and reverb.
 */
class CombFilter(val delaySamples: Int, private val feedback: Float) {

    private val line = DelayLine(delaySamples + 1)

    /** The delayed, recirculating output for [x] (the dry input, not the output, is fed back). */
    fun process(x: Float): Float {
        val y = line.tap(delaySamples)
        line.write(x + feedback * y)
        return y
    }

    /** Clears the delay line. */
    fun reset() {
        line.reset()
    }
}
