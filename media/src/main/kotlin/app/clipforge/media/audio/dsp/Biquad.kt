package app.clipforge.media.audio.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Biquad filter with RBJ cookbook coefficients (Audio EQ Cookbook), direct form II transposed,
 * one state pair per channel. Coefficients can be reconfigured at runtime ([configure]) for
 * modulated filters; the state survives so the output stays continuous.
 */
class Biquad(
    type: Type,
    frequencyHz: Double,
    q: Double = 0.707,
    gainDb: Double = 0.0,
) {
    /** Supported RBJ responses. [BAND_PASS] is the constant 0 dB peak-gain variant. */
    enum class Type { LOW_PASS, HIGH_PASS, BAND_PASS, NOTCH, PEAKING, LOW_SHELF, HIGH_SHELF }

    // Coefficients and state stay Double. Rounding them to Float costs several digits of the
    // pole position near z = 1 (the float spacing of a1 ~ -2 is comparable to 1 - cos(w0) for a
    // 10..20 Hz band at 48 kHz): measured on the old Float coefficients, the pass-band magnitude
    // of a peaking band was off by up to 16 dB (10 Hz, Q 100) and a 12 dB low shelf at 20 Hz
    // delivered 11.89 dB (Tests/formal/octave/verify_octave.m keeps the check).
    private var b0 = 0.0
    private var b1 = 0.0
    private var b2 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0

    // Direct form II transposed state (y-delay chain), per channel.
    private var sL1 = 0.0
    private var sL2 = 0.0
    private var sR1 = 0.0
    private var sR2 = 0.0

    init {
        configure(type, frequencyHz, q, gainDb)
    }

    /** Recomputes the coefficients. The frequency is clamped well below the Nyquist frequency. */
    fun configure(type: Type, frequencyHz: Double, q: Double, gainDb: Double) {
        val fs = DspMath.SAMPLE_RATE.toDouble()
        // coerceIn keeps NaN; a NaN coefficient set would poison the filter state for good. The
        // schema already validates parameters — this guard only protects future callers.
        val f = (if (frequencyHz.isFinite()) frequencyHz else 1000.0).coerceIn(10.0, 0.45 * fs)
        val w0 = 2.0 * PI * f / fs
        val cw = cos(w0)
        val sw = sin(w0)
        val safeQ = (if (q.isFinite()) q else 0.707).coerceIn(0.05, 100.0)
        var alpha = sw / (2.0 * safeQ)
        val a = 10.0.pow((if (gainDb.isFinite()) gainDb else 0.0) / 40.0)
        val sqrtA = sqrt(a)
        var nb0 = 0.0
        var nb1 = 0.0
        var nb2 = 0.0
        var na1 = 0.0
        var na2 = 0.0
        var na0 = 1.0
        when (type) {
            Type.LOW_PASS -> {
                nb0 = (1.0 - cw) / 2.0; nb1 = 1.0 - cw; nb2 = nb0
                na0 = 1.0 + alpha; na1 = -2.0 * cw; na2 = 1.0 - alpha
            }
            Type.HIGH_PASS -> {
                nb0 = (1.0 + cw) / 2.0; nb1 = -(1.0 + cw); nb2 = nb0
                na0 = 1.0 + alpha; na1 = -2.0 * cw; na2 = 1.0 - alpha
            }
            Type.BAND_PASS -> {
                nb0 = alpha; nb1 = 0.0; nb2 = -alpha
                na0 = 1.0 + alpha; na1 = -2.0 * cw; na2 = 1.0 - alpha
            }
            Type.NOTCH -> {
                nb0 = 1.0; nb1 = -2.0 * cw; nb2 = 1.0
                na0 = 1.0 + alpha; na1 = -2.0 * cw; na2 = 1.0 - alpha
            }
            Type.PEAKING -> {
                nb0 = 1.0 + alpha * a; nb1 = -2.0 * cw; nb2 = 1.0 - alpha * a
                na0 = 1.0 + alpha / a; na1 = -2.0 * cw; na2 = 1.0 - alpha / a
            }
            Type.LOW_SHELF -> {
                alpha = sw / 2.0 * sqrt((a + 1.0 / a) * (1.0 / SHELF_SLOPE - 1.0) + 2.0)
                val twoSqrtA = 2.0 * sqrtA * alpha
                nb0 = a * ((a + 1.0) - (a - 1.0) * cw + twoSqrtA)
                nb1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cw)
                nb2 = a * ((a + 1.0) - (a - 1.0) * cw - twoSqrtA)
                na0 = (a + 1.0) + (a - 1.0) * cw + twoSqrtA
                na1 = -2.0 * ((a - 1.0) + (a + 1.0) * cw)
                na2 = (a + 1.0) + (a - 1.0) * cw - twoSqrtA
            }
            Type.HIGH_SHELF -> {
                alpha = sw / 2.0 * sqrt((a + 1.0 / a) * (1.0 / SHELF_SLOPE - 1.0) + 2.0)
                val twoSqrtA = 2.0 * sqrtA * alpha
                nb0 = a * ((a + 1.0) + (a - 1.0) * cw + twoSqrtA)
                nb1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cw)
                nb2 = a * ((a + 1.0) + (a - 1.0) * cw - twoSqrtA)
                na0 = (a + 1.0) - (a - 1.0) * cw + twoSqrtA
                na1 = 2.0 * ((a - 1.0) - (a + 1.0) * cw)
                na2 = (a + 1.0) - (a - 1.0) * cw - twoSqrtA
            }
        }
        b0 = nb0 / na0
        b1 = nb1 / na0
        b2 = nb2 / na0
        a1 = na1 / na0
        a2 = na2 / na0
    }

    /** Filters one stereo frame. */
    fun process(l: Float, r: Float): Pair<Float, Float> {
        val yl = b0 * l + sL1
        sL1 = b1 * l - a1 * yl + sL2
        sL2 = b2 * l - a2 * yl
        val yr = b0 * r + sR1
        sR1 = b1 * r - a1 * yr + sR2
        sR2 = b2 * r - a2 * yr
        return yl.toFloat() to yr.toFloat()
    }

    /** Filters one stereo frame into [out] without allocating. */
    fun processInto(l: Float, r: Float, out: AudioDspProcessor.StereoFrame) {
        val yl = b0 * l + sL1
        sL1 = b1 * l - a1 * yl + sL2
        sL2 = b2 * l - a2 * yl
        val yr = b0 * r + sR1
        sR1 = b1 * r - a1 * yr + sR2
        sR2 = b2 * r - a2 * yr
        out.l = yl.toFloat()
        out.r = yr.toFloat()
    }

    /** Filters one mono sample on the LEFT channel state (detectors, side chains). */
    fun processMono(x: Float): Float {
        val y = b0 * x + sL1
        sL1 = b1 * x - a1 * y + sL2
        sL2 = b2 * x - a2 * y
        return y.toFloat()
    }

    /** Clears the filter state. */
    fun reset() {
        sL1 = 0.0; sL2 = 0.0; sR1 = 0.0; sR2 = 0.0
    }

    private companion object {
        /** RBJ shelf slope: 1 = maximum steepness without overshoot (the cookbook default). */
        const val SHELF_SLOPE = 1.0
    }
}
