package app.clipforge.media.audio.dsp

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Noise reduction (spectral-gate style, simplified): a downward expander on the short-time
 * energy. A fast minimum tracker learns the noise floor; anything within [KNEE_LOW_DB] of it is
 * attenuated by up to [amountDb], anything [KNEE_HIGH_DB] or more above it passes untouched.
 * The floor may never rise closer than [MAX_FLOOR_DISTANCE_DB] below the recent loud level, so
 * a sustained tone is not mistaken for noise.
 */
class NoiseReduction(amountDb: Double) : AudioDspProcessor {
    private val amountDb = DspGuard.magnitudeDb(amountDb)

    private val level = LevelEnvelopeFollower(attackMs = 5.0, releaseMs = 120.0)
    private val reduction = LevelEnvelopeFollower(attackMs = 8.0, releaseMs = 80.0)
    private val fallCoef = DspMath.coef(20.0)
    private val riseCoef = DspMath.coef(6000.0)
    private val loudCoef = DspMath.coef(3000.0)
    private var primed = false
    private var floorDb = 0f
    private var loudDb = DspMath.MIN_DB

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        val rawDb = DspMath.amplitudeDb(max(abs(l), abs(r)))
        val levelDb = level.followLevel(rawDb)
        if (!primed && rawDb > DspMath.MIN_DB) {
            // The first real reading seeds both trackers: nothing is reduced before the
            // detector has seen the material.
            primed = true
            floorDb = levelDb
            loudDb = levelDb
        }
        loudDb = if (levelDb > loudDb) levelDb else DspMath.smooth(loudDb, levelDb, loudCoef)
        floorDb = if (levelDb < floorDb) DspMath.smooth(floorDb, levelDb, fallCoef)
        else DspMath.smooth(floorDb, levelDb, riseCoef)
        floorDb = min(floorDb, loudDb - MAX_FLOOR_DISTANCE_DB)
        val aboveFloor = levelDb - floorDb
        val depth = (1.0 - (aboveFloor - KNEE_LOW_DB) / (KNEE_HIGH_DB - KNEE_LOW_DB)).coerceIn(0.0, 1.0)
        val target = (-amountDb * depth).toFloat()
        val gain = DspMath.dbToGain(reduction.followReduction(target))
        return l * gain to r * gain
    }

    override fun reset() {
        level.reset()
        reduction.reset()
        primed = false
        floorDb = 0f
        loudDb = DspMath.MIN_DB
    }

    private companion object {
        const val KNEE_LOW_DB = 3f
        const val KNEE_HIGH_DB = 15f
        const val MAX_FLOOR_DISTANCE_DB = 25f
    }
}
