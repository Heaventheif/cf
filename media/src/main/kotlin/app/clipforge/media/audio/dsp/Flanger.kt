package app.clipforge.media.audio.dsp

/**
 * Flanger: a short modulated delay inside a feedback loop (the classic swept comb sweep).
 * The delay runs from 1 ms to 1 ms + depth; the right channel's LFO is in quadrature.
 */
class Flanger(rateHz: Double, depthMs: Double, feedback: Double, wet: Double) : AudioDspProcessor {

    private val wetGain = wet.coerceIn(0.0, 1.0).toFloat()
    private val fb = feedback.coerceIn(0.0, 0.9).toFloat()
    private val baseSamples = DspMath.msToSamples(BASE_MS)
    private val depthSamples = DspMath.msToSamples(depthMs.coerceIn(0.0, 5.0))
    private val lfoL = DspLfo(rateHz)
    private val lfoR = DspLfo(rateHz, phaseOffset = 0.25)
    private val lineL = DelayLine(baseSamples + depthSamples + 4)
    private val lineR = DelayLine(baseSamples + depthSamples + 4)

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        val yl = lineL.tapFractional((baseSamples + depthSamples * lfoL.nextUnipolar()).toFloat())
        val yr = lineR.tapFractional((baseSamples + depthSamples * lfoR.nextUnipolar()).toFloat())
        lineL.write(l + fb * yl)
        lineR.write(r + fb * yr)
        return (l + wetGain * yl) to (r + wetGain * yr)
    }

    override fun reset() {
        lfoL.reset()
        lfoR.reset()
        lineL.reset()
        lineR.reset()
    }

    private companion object {
        const val BASE_MS = 1.0
    }
}
