package app.clipforge.core.model.effects

import kotlin.math.pow

/**
 * CPU twins of the multi-parameter tone effects (levels, curves, white balance, color balance,
 * split toning): formula for formula the GLSL in
 * app.clipforge.media.effects.EffectColorGradeShaders, so CPU tests and GPU output agree by
 * construction. Every function takes the effect's INTENSITY first and blends its result with it
 * (0 = untouched), then the extra parameters in schema order.
 */
object EffectColorGradeMath {

    internal fun blend(c: FloatArray, graded: FloatArray, k: Float): FloatArray =
        floatArrayOf(
            c[0] + (graded[0] - c[0]) * k,
            c[1] + (graded[1] - c[1]) * k,
            c[2] + (graded[2] - c[2]) * k,
        )

    internal fun clamp01(v: Float) = v.coerceIn(0f, 1f)

    fun levels(c: FloatArray, k: Double, black: Double, white: Double, gamma: Double): FloatArray {
        val b = black.coerceIn(0.0, 0.5).toFloat()
        val w = maxOf(white.coerceIn(0.5, 1.0), black + 0.01).toFloat()
        val g = maxOf(gamma, 0.05)
        val graded = FloatArray(3) { i ->
            clamp01(((c[i] - b) / (w - b)).coerceIn(0f, 1f).toDouble().pow(1.0 / g).toFloat())
        }
        return blend(c, graded, k.toFloat())
    }

    /** Lift / gamma / gain on one channel value. */
    private fun lgg(v: Float, lift: Double, gamma: Double, gain: Double): Float =
        clamp01(
            clamp01(v + lift.toFloat() * 0.5f * (1f - v)).toDouble().pow(1.0 / maxOf(gamma, 0.05)).toFloat() *
                (1f + gain.toFloat() * 0.5f),
        )

    fun curvesMaster(c: FloatArray, k: Double, lift: Double, gamma: Double, gain: Double): FloatArray {
        val graded = FloatArray(3) { i -> lgg(c[i], lift, gamma, gain) }
        return blend(c, graded, k.toFloat())
    }

    fun curvesRgb(
        c: FloatArray,
        k: Double,
        liftR: Double, gainR: Double,
        liftG: Double, gainG: Double,
        liftB: Double, gainB: Double,
    ): FloatArray {
        val graded = floatArrayOf(
            lgg(c[0], liftR, 1.0, gainR), lgg(c[1], liftG, 1.0, gainG), lgg(c[2], liftB, 1.0, gainB),
        )
        return blend(c, graded, k.toFloat())
    }

    fun whiteBalance(c: FloatArray, k: Double, temperature: Double, tint: Double): FloatArray {
        val graded = floatArrayOf(
            clamp01(c[0] * (1f + temperature.toFloat() * 0.25f)),
            clamp01(c[1] * (1f + tint.toFloat() * 0.1f)),
            clamp01(c[2] * (1f - temperature.toFloat() * 0.25f)),
        )
        return blend(c, graded, k.toFloat())
    }

    fun colorBalance(c: FloatArray, k: Double, red: Double, green: Double, blue: Double): FloatArray {
        val graded = floatArrayOf(
            clamp01(c[0] + red.toFloat() * 0.2f),
            clamp01(c[1] + green.toFloat() * 0.2f),
            clamp01(c[2] + blue.toFloat() * 0.2f),
        )
        return blend(c, graded, k.toFloat())
    }

    fun splitTone(
        c: FloatArray,
        k: Double,
        shadowHue: Double,
        highlightHue: Double,
        balance: Double,
    ): FloatArray {
        val l = EffectPixelMath.luma709(c[0], c[1], c[2])
        val shift = balance.toFloat() * 0.2f
        val w = ColorSpaces.smoothstep(0.15f + shift, 0.85f + shift, l)
        val shadowTint = ColorSpaces.rgb(floatArrayOf(shadowHue.toFloat(), 1f, 1f))
        val highlightTint = ColorSpaces.rgb(floatArrayOf(highlightHue.toFloat(), 1f, 1f))
        val graded = FloatArray(3) { i ->
            clamp01(c[i] + shadowTint[i] * 0.15f * (1f - w) + highlightTint[i] * 0.15f * w)
        }
        return blend(c, graded, k.toFloat())
    }
}
