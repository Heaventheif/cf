package app.clipforge.media.audio.dsp

import kotlin.math.abs
import kotlin.math.max

/**
 * Feed-forward compressor with stereo-linked detection (the louder channel drives the gain).
 * The gain reduction is computed from the peak level in dB, then smoothed with attack /
 * release ballistics — a fade stays a fade, since the stage before this one already applied it.
 */
class FeedForwardCompressor(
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
        val target = if (levelDb > thresholdDb) {
            ((thresholdDb - levelDb) * (1.0 - 1.0 / ratio)).toFloat()
        } else 0f
        val gain = DspMath.dbToGain(smoother.followReduction(target))
        return l * gain to r * gain
    }

    override fun reset() {
        smoother.reset()
    }
}
