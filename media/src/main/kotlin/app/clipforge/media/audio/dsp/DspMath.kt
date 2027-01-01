package app.clipforge.media.audio.dsp

import app.clipforge.core.model.media.AudioSampleRate
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow

/** Shared numeric helpers of the audio DSP. All time constants are in milliseconds. */
internal object DspMath {

    /** The ONE sample rate every audio effect runs at (preview and export resample to it first). */
    const val SAMPLE_RATE: Int = AudioSampleRate.HZ

    /** Level floor of the dB converters (silence). */
    const val MIN_DB: Float = -120f

    /** Amplitude a non-finite sample is replaced with before it reaches a filter state. */
    const val SANITIZE_FALLBACK: Float = 0f

    /** Magnitude any effect output is clamped to (per stage) before the chain's final clamp. */
    const val STAGE_CLAMP: Float = 8f

    fun dbToGain(db: Float): Float = 10.0.pow(db.toDouble() / 20.0).toFloat()

    fun gainToDb(gain: Float): Float = (20.0 * log10(gain.toDouble())).toFloat()

    /** dB level of an amplitude; [MIN_DB] for (near) silence. */
    fun amplitudeDb(x: Float): Float = if (x < 1e-6f) MIN_DB else gainToDb(x)

    /** Longest delay a processor may ask for (a non-finite request would allocate Integer.MAX_VALUE). */
    const val MAX_DELAY_SAMPLES: Int = 5 * SAMPLE_RATE

    fun msToSamples(ms: Double): Int =
        (safeMs(ms) * 0.001 * SAMPLE_RATE).toInt().coerceIn(0, MAX_DELAY_SAMPLES)

    /** One-pole coefficient: a step reaches ~63 % of the way in [ms]; always inside (0, 1). */
    fun coef(ms: Double): Float = exp(-1000.0 / (safeMs(ms) * SAMPLE_RATE)).toFloat()

    /** A time constant fit for a coefficient or a delay: a non-positive or non-finite value means 1 ms. */
    private fun safeMs(ms: Double): Double = if (ms.isFinite() && ms > 0.0) ms else 1.0

    /** One-pole step of [current] toward [target]. */
    fun smooth(current: Float, target: Float, coef: Float): Float = target + (current - target) * coef

    /**
     * Guards a filter state against NaN / Infinity (a poisoned state never recovers on its own):
     * a non-finite sample becomes [fallback], a finite one is clamped to +/- [STAGE_CLAMP].
     */
    fun sanitize(x: Float, fallback: Float = SANITIZE_FALLBACK): Float =
        if (x.isFinite()) x.coerceIn(-STAGE_CLAMP, STAGE_CLAMP) else fallback
}
