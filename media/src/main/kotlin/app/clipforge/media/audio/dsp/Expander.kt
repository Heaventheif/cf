package app.clipforge.media.audio.dsp

import kotlin.math.abs
import kotlin.math.max

/**
 * Downward expander: everything BELOW the threshold is pushed further down by [ratio]
 * (1 = no change). Stereo-linked, smoothed like the compressor.
 */
class Expander(
    thresholdDb: Double,
    ratio: Double,
    attackMs: Double,
    releaseMs: Double,
) : AudioDspProcessor {
    private val thresholdDb = DspGuard.db(thresholdDb)
    private val ratio = DspGuard.ratio(ratio)

    private val smoother = LevelEnvelopeFollower(attackMs, releaseMs)

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        val levelDb = DspMath.amplitudeDb(max(abs(l), abs(r)))
        val target = if (levelDb < thresholdDb) {
            ((levelDb - thresholdDb) * (1.0 - 1.0 / ratio)).toFloat()
        } else 0f
        val gain = DspMath.dbToGain(smoother.followReduction(target))
        return l * gain to r * gain
    }

    override fun reset() {
        smoother.reset()
    }
}
