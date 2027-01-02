package app.clipforge.media.audio.dsp

import kotlin.math.floor

/**
 * Bit crusher: the signal is held for several samples (sample-rate reduction) and quantized to
 * [bits] levels per sample (bit-depth reduction). [mix] blends the result with the dry input.
 */
class Bitcrusher(bits: Double, sampleRateHz: Double, mix: Double) : AudioDspProcessor {

    private val mixGain = mix.coerceIn(0.0, 1.0).toFloat()
    private val step = (1 shl (bits.toInt().coerceIn(2, 16) - 1)).toFloat()
    private val increment = (sampleRateHz / DspMath.SAMPLE_RATE).coerceIn(1.0 / 64.0, 1.0).toFloat()
    private var phase = 0f
    private var heldL = 0f
    private var heldR = 0f

    override fun process(l: Float, r: Float): Pair<Float, Float> {
        phase += increment
        if (phase >= 1f) {
            phase -= 1f
            heldL = quantize(l)
            heldR = quantize(r)
        }
        return (l + mixGain * (heldL - l)) to (r + mixGain * (heldR - r))
    }

    private fun quantize(x: Float): Float {
        if (!x.isFinite()) return 0f
        val levels = floor(x * step + 0.5f)
        return (levels / step).coerceIn(-1f, 1f)
    }

    override fun reset() {
        phase = 0f
        heldL = 0f
        heldR = 0f
    }
}
