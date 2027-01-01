package app.clipforge.core.model.effects

import kotlin.math.abs
import kotlin.math.floor

/** RGB <-> HSV and the hue-circle primitives shared by the color-grade CPU twins (twins of epHsv / epRgb). */
object ColorSpaces {

    /** RGB -> HSV (h, s, v in 0..1); the twin of the shader's epHsv. */
    fun hsv(c: FloatArray): FloatArray {
        val mx = maxOf(c[0], c[1], c[2])
        val mn = minOf(c[0], c[1], c[2])
        val d = mx - mn
        var h = 0f
        if (d > 1e-6f) {
            h = when {
                mx == c[0] -> fract((c[1] - c[2]) / (6f * d))
                mx == c[1] -> fract((c[2] - c[0]) / (6f * d) + 1f / 3f)
                else -> fract((c[0] - c[1]) / (6f * d) + 2f / 3f)
            }
        }
        val s = if (mx > 1e-6f) d / mx else 0f
        return floatArrayOf(h, s, mx)
    }

    /** HSV -> RGB; the twin of the shader's epRgb. */
    fun rgb(hsv: FloatArray): FloatArray {
        val h = hsv[0]
        val s = hsv[1]
        val v = hsv[2]
        val out = FloatArray(3)
        for (i in 0 until 3) {
            val k = (floatArrayOf(0f, 2f / 3f, 1f / 3f)[i] + h) % 1f * 6f
            val p = kotlin.math.abs(k - 3f)
            val c = (p - 1f).coerceIn(0f, 1f)
            out[i] = (c * s + (1f - s)) * v
        }
        return out
    }

    internal fun fract(x: Float): Float = x - kotlin.math.floor(x)

    /** Shortest distance between two hues on the 0..1 circle. */
    fun hueDistance(a: Float, b: Float): Float {
        val d = kotlin.math.abs(a - b)
        return minOf(d, 1f - d)
    }

    /** GLSL smoothstep(e0, e1, x). */
    fun smoothstep(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

}
