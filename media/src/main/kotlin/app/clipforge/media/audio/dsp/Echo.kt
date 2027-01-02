package app.clipforge.media.audio.dsp

/**
 * Echo: a feedback comb per channel with a one-pole low-pass in the loop, so every repeat is
 * a little darker (tape-echo character). out = dry + wet * repeats.
 */
class Echo(delayMs: Double, feedback: Double, wet: Double) : AudioDspProcessor {

    private val fb = feedback.coerceIn(0.0, 0.9).toFloat()
    private val wetGain = wet.coerceIn(0.0, 1.0).toFloat()
    private val delaySamples = DspMath.msToSamples(delayMs).coerceAtLeast(1)
    private val lineL = DelayLine(delaySamples + 1)
    private val lineR = DelayLine(delaySamples + 1)
    private val toneCoef = DspMath.coef(TONE_MS)
    private var toneL = 0f
    private var toneR = 0f

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        val yl = lineL.tap(delaySamples)
        val yr = lineR.tap(delaySamples)
        toneL = DspMath.smooth(toneL, yl, toneCoef)
        toneR = DspMath.smooth(toneR, yr, toneCoef)
        lineL.write(l + fb * toneL)
        lineR.write(r + fb * toneR)
        return (l + wetGain * yl) to (r + wetGain * yr)
    }

    override fun reset() {
        lineL.reset()
        lineR.reset()
        toneL = 0f
        toneR = 0f
    }

    private companion object {
        const val TONE_MS = 800.0
    }
}
