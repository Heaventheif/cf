package app.clipforge.media.audio.dsp

/**
 * Schroeder reverb: four parallel damped combs into two series allpasses, per channel, with
 * slightly different lengths left and right. The comb feedback follows the room [size]
 * (bigger = longer tail); [damp] darkens the tail. out = dry + wet * reverb.
 */
class Reverb(size: Double, damp: Double, wet: Double) : AudioDspProcessor {

    private val feedback = (0.7 + 0.28 * size.coerceIn(0.0, 1.0)).toFloat()
    private val wetGain = wet.coerceIn(0.0, 1.0).toFloat()
    private val combsL = COMBS_L.map { DampedCombFilter(scaled(it), feedback, damp.toFloat()) }
    private val combsR = COMBS_R.map { DampedCombFilter(scaled(it), feedback, damp.toFloat()) }
    private val allpassesL = ALLPASSES_L.map { AllpassFilter(scaled(it)) }
    private val allpassesR = ALLPASSES_R.map { AllpassFilter(scaled(it)) }

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        return (l + wetGain * reverberate(l, combsL, allpassesL)) to
            (r + wetGain * reverberate(r, combsR, allpassesR))
    }

    private fun reverberate(x: Float, combs: List<DampedCombFilter>, allpasses: List<AllpassFilter>): Float {
        var acc = 0f
        for (c in combs) acc += c.process(x * INPUT_GAIN)
        for (a in allpasses) acc = a.process(acc)
        return acc
    }

    override fun reset() {
        combsL.forEach { it.reset() }
        combsR.forEach { it.reset() }
        allpassesL.forEach { it.reset() }
        allpassesR.forEach { it.reset() }
    }

    private companion object {
        /** Schroeder-style comb / allpass lengths (samples at 44.1 kHz), scaled to 48 kHz. */
        val COMBS_L = intArrayOf(1116, 1277, 1422, 1557)
        val COMBS_R = intArrayOf(1136, 1293, 1441, 1580)
        val ALLPASSES_L = intArrayOf(556, 441)
        val ALLPASSES_R = intArrayOf(579, 464)

        /** Input gain of the comb bank; the wet sum stays near the dry level. */
        const val INPUT_GAIN = 0.05f

        fun scaled(samplesAt44k: Int): Int =
            (samplesAt44k * DspMath.SAMPLE_RATE / 44100.0).toInt().coerceAtLeast(1)
    }
}
