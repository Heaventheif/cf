package app.clipforge.media.audio.dsp

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Peak limiter: an INSTANTANEOUS ceiling (no attack time, so no sample can ever cross the
 * threshold) and a smoothed release. Stereo-linked: the louder channel drives the gain.
 */
class Limiter(thresholdDb: Double, releaseMs: Double) : AudioDspProcessor {
    private val thresholdDb = DspGuard.db(thresholdDb)

    private val releaseCoef = DspMath.coef(releaseMs)
    private var reductionDb = 0f

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        val levelDb = DspMath.amplitudeDb(max(abs(l), abs(r)))
        val target = min(0f, thresholdDb.toFloat() - levelDb)
        reductionDb = if (target < reductionDb) target
        else DspMath.smooth(reductionDb, target, releaseCoef)
        val gain = DspMath.dbToGain(reductionDb)
        return l * gain to r * gain
    }

    override fun reset() {
        reductionDb = 0f
    }
}
