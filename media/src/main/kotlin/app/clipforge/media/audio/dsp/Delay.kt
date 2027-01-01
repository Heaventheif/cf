package app.clipforge.media.audio.dsp

/** Delay: one tap per channel with feedback repeats at the delay interval. out = dry + wet * tap. */
class Delay(delayMs: Double, feedback: Double, wet: Double) : AudioDspProcessor {

    private val wetGain = wet.coerceIn(0.0, 1.0).toFloat()
    private val fb = feedback.coerceIn(0.0, 0.9).toFloat()
    private val combL = CombFilter(DspMath.msToSamples(delayMs).coerceAtLeast(1), fb)
    private val combR = CombFilter(combL.delaySamples, fb)

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        return (l + wetGain * combL.process(l)) to (r + wetGain * combR.process(r))
    }

    override fun reset() {
        combL.reset()
        combR.reset()
    }
}
