package app.clipforge.media.audio.dsp

import kotlin.math.abs
import kotlin.math.max

/**
 * Peak normalization: the gain is the target peak over a running peak envelope. The envelope
 * follows a new peak instantly (fast attack) and decays slowly (slow release), so the output
 * peak never exceeds the target.
 */
class PeakNormalizer(targetDb: Double) : AudioDspProcessor {
    private val targetDb = DspGuard.db(targetDb)

    private val target = DspMath.dbToGain(targetDb.toFloat())
    private val releaseCoef = DspMath.coef(1000.0)
    private var peak = 0f

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        val level = max(abs(l), abs(r))
        peak = if (level > peak) level else DspMath.smooth(peak, level, releaseCoef)
        val gain = target / max(peak, MIN_PEAK)
        return l * gain to r * gain
    }

    override fun reset() {
        peak = 0f
    }

    private companion object {
        /** Silence guard: the gain stays finite (silence times a large gain is still silence). */
        const val MIN_PEAK = 1e-4f
    }
}
