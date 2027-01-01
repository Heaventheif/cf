package app.clipforge.media.audio.dsp

/**
 * Chorus: a modulated delay (15 ms + depth, swept by a sine LFO) mixed with the dry signal.
 * The right channel's LFO runs in quadrature, so the width is stereo.
 */
class Chorus(rateHz: Double, depthMs: Double, wet: Double) : AudioDspProcessor {

    private val wetGain = wet.coerceIn(0.0, 1.0).toFloat()
    private val baseSamples = DspMath.msToSamples(BASE_MS)
    private val depthSamples = DspMath.msToSamples(depthMs.coerceIn(0.0, 10.0))
    private val lfoL = DspLfo(rateHz)
    private val lfoR = DspLfo(rateHz, phaseOffset = 0.25)
    private val lineL = DelayLine(baseSamples + depthSamples + 4)
    private val lineR = DelayLine(baseSamples + depthSamples + 4)

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        val yl = lineL.tapFractional((baseSamples + depthSamples * lfoL.nextUnipolar()).toFloat())
        val yr = lineR.tapFractional((baseSamples + depthSamples * lfoR.nextUnipolar()).toFloat())
        lineL.write(l)
        lineR.write(r)
        return (l + wetGain * yl) to (r + wetGain * yr)
    }

    override fun reset() {
        lfoL.reset()
        lfoR.reset()
        lineL.reset()
        lineR.reset()
    }

    private companion object {
        const val BASE_MS = 15.0
    }
}
