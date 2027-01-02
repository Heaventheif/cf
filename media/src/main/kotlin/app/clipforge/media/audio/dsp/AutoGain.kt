package app.clipforge.media.audio.dsp

import kotlin.math.abs
import kotlin.math.max

/**
 * Automatic gain control: a slow level detector drives a slow gain so the average level
 * approaches [targetDb]. [speed] scales both time constants (10 = fast, 0.1 = very slow).
 * The gain is bounded so a long silence can never wind it up without limit.
 */
class AutoGain(targetDb: Double, speed: Double) : AudioDspProcessor {
    private val targetDb = DspGuard.db(targetDb)

    private val safeSpeed = speed.coerceIn(0.1, 10.0)
    private val level = LevelEnvelopeFollower(attackMs = 400.0 / safeSpeed, releaseMs = 1600.0 / safeSpeed)
    private val gainCoef = DspMath.coef(1500.0 / safeSpeed)
    private var gainDb = 0f

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        val levelDb = level.followLevel(DspMath.amplitudeDb(max(abs(l), abs(r))))
        val target = (targetDb.toFloat() - levelDb).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
        gainDb = DspMath.smooth(gainDb, target, gainCoef)
        val gain = DspMath.dbToGain(gainDb)
        return l * gain to r * gain
    }

    override fun reset() {
        level.reset()
        gainDb = 0f
    }

    private companion object {
        const val MIN_GAIN_DB = -40f
        const val MAX_GAIN_DB = 24f
    }
}
