package app.clipforge.media.audio.dsp

import kotlin.math.abs
import kotlin.math.max

/**
 * Noise gate: attenuates by [rangeDb] while the signal stays below the threshold. A 6 dB
 * hysteresis (it closes only 6 dB below the opening level) keeps it from chattering; the
 * attack is the OPENING time and the release the CLOSING time, so no clicks either way.
 */
class Gate(
    thresholdDb: Double,
    attackMs: Double,
    releaseMs: Double,
    rangeDb: Double,
) : AudioDspProcessor {
    private val thresholdDb = DspGuard.db(thresholdDb)
    private val rangeDb = DspGuard.magnitudeDb(rangeDb)

    // Reduction semantics invert the roles: a reduction that recovers (the gate OPENS) must
    // move at the attack time, one that deepens (the gate CLOSES) at the release time.
    private val smoother = LevelEnvelopeFollower(attackMs = releaseMs, releaseMs = attackMs)
    private var open = false

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        val levelDb = DspMath.amplitudeDb(max(abs(l), abs(r)))
        open = if (open) levelDb > thresholdDb - HYSTERESIS_DB else levelDb > thresholdDb
        val target = if (open) 0f else (-rangeDb).toFloat()
        val gain = DspMath.dbToGain(smoother.followReduction(target))
        return l * gain to r * gain
    }

    override fun reset() {
        smoother.reset()
        open = false
    }

    private companion object {
        const val HYSTERESIS_DB = 6.0
    }
}
