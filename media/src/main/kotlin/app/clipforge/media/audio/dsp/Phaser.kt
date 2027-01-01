package app.clipforge.media.audio.dsp

import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.tan

/**
 * Phaser: four first-order allpass stages per channel (fixed) sweep their phase shift with an
 * LFO; summed with the dry signal the notches move — the classic "swish". The right channel's
 * LFO runs in quadrature.
 */
class Phaser(rateHz: Double, wet: Double) : AudioDspProcessor {

    private val wetGain = wet.coerceIn(0.0, 1.0).toFloat()
    private val lfoL = DspLfo(rateHz * UPDATE_EVERY)
    private val lfoR = DspLfo(rateHz * UPDATE_EVERY, phaseOffset = 0.25)
    private val stagesL = Array(STAGES) { FirstOrderAllpass() }
    private val stagesR = Array(STAGES) { FirstOrderAllpass() }
    private var coefL = coefficient(0f)
    private var coefR = coefficient(0f)
    private var untilUpdate = 0

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        if (untilUpdate == 0) {
            // The coefficient is refreshed every few samples: a per-sample tan() buys nothing
            // audible at LFO rates.
            coefL = coefficient(lfoL.next())
            coefR = coefficient(lfoR.next())
            untilUpdate = UPDATE_EVERY
        }
        untilUpdate--
        var pl = l
        var pr = r
        for (i in 0 until STAGES) {
            pl = stagesL[i].process(pl, coefL)
            pr = stagesR[i].process(pr, coefR)
        }
        return (l + wetGain * pl) to (r + wetGain * pr)
    }

    override fun reset() {
        lfoL.reset()
        lfoR.reset()
        stagesL.forEach { it.reset() }
        stagesR.forEach { it.reset() }
        untilUpdate = 0
    }

    /** Allpass coefficient whose 90-degree phase sits at the swept centre frequency. */
    private fun coefficient(lfo: Float): Float {
        val centreHz = CENTRE_HZ * 2.0.pow(lfo.toDouble() * OCTAVES)
        val t = tan(PI * centreHz / DspMath.SAMPLE_RATE)
        return ((t - 1.0) / (t + 1.0)).toFloat()
    }

    /** First-order allpass: y[n] = c * (x[n] - y[n-1]) + x[n-1]. */
    private class FirstOrderAllpass {
        private var x1 = 0f
        private var y1 = 0f

        fun process(x: Float, c: Float): Float {
            val y = c * (x - y1) + x1
            x1 = x
            y1 = y
            return y
        }

        fun reset() {
            x1 = 0f
            y1 = 0f
        }
    }

    private companion object {
        const val STAGES = 4
        const val UPDATE_EVERY = 16
        const val CENTRE_HZ = 1100.0
        const val OCTAVES = 1.2
    }
}
