package app.clipforge.media.audio.dsp

import kotlin.math.PI
import kotlin.math.sin

/** A sine low-frequency oscillator advancing one step per sample. */
class DspLfo(rateHz: Double, private val phaseOffset: Double = 0.0) {

    private val increment = DspGuard.positive(rateHz, 0.0, 100.0, 0.0) / DspMath.SAMPLE_RATE
    private var phase = 0.0

    /** Sine in -1..1 at the current sample, then advances the phase. */
    fun next(): Float {
        val v = sin(2.0 * PI * (phase + phaseOffset)).toFloat()
        phase += increment
        if (phase >= 1.0) phase -= 1.0
        return v
    }

    /** Sine in 0..1 at the current sample, then advances the phase. */
    fun nextUnipolar(): Float = (next() + 1f) * 0.5f

    /** Restarts the oscillator at its phase origin. */
    fun reset() {
        phase = 0.0
    }
}
