package app.clipforge.media.audio.dsp

import kotlin.math.abs
import kotlin.math.max

/**
 * Click removal: a sample whose difference to its neighbour exceeds a threshold is replaced by
 * the median of its three-sample neighbourhood. The threshold is the larger of an absolute
 * floor and a multiple of the running mean difference, so bright material (large natural
 * differences) is not treated as clicks. Every sample is delayed by exactly one sample.
 */
class ClickRemoval(sensitivity: Double) : AudioDspProcessor {

    private val enabled = sensitivity > 0.0
    private val absoluteFloor = (0.5 - 0.45 * sensitivity.coerceIn(0.0, 1.0)).toFloat()
    private val relativeFactor = (8.0 - 4.0 * sensitivity.coerceIn(0.0, 1.0)).toFloat()
    private val meanCoef = DspMath.coef(200.0)

    private var lPrev = 0f
    private var lPrev2 = 0f
    private var rPrev = 0f
    private var rPrev2 = 0f
    private var meanDiff = 0f
    private var started = false

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        if (!enabled) return l to r
        val outL: Float
        val outR: Float
        if (!started) {
            started = true
            outL = lPrev
            outR = rPrev
        } else {
            val threshold = max(absoluteFloor, relativeFactor * meanDiff)
            outL = repair(lPrev2, lPrev, l, threshold)
            outR = repair(rPrev2, rPrev, r, threshold)
        }
        meanDiff = DspMath.smooth(meanDiff, max(abs(l - lPrev), abs(r - rPrev)), meanCoef)
        lPrev2 = lPrev; lPrev = l
        rPrev2 = rPrev; rPrev = r
        return outL to outR
    }

    private fun repair(older: Float, middle: Float, newer: Float, threshold: Float): Float {
        val isClick = abs(middle - older) > threshold || abs(newer - middle) > threshold
        if (!isClick) return middle
        val lo = minOf(older, middle, newer)
        val hi = maxOf(older, middle, newer)
        return older + middle + newer - lo - hi
    }

    override fun reset() {
        lPrev = 0f; lPrev2 = 0f; rPrev = 0f; rPrev2 = 0f
        meanDiff = 0f
        started = false
    }
}
