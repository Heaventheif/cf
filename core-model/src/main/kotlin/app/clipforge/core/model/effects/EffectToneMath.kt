package app.clipforge.core.model.effects

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * CPU twins of the tone remaps: exposure, gamma, vibrance, hue, posterize, threshold and toon —
 * formula-for-formula the GLSL bodies of EffectShaderCatalog.
 */
object EffectToneMath {

    /** intensity -1..1: gain of 2^(intensity x 2.5) stops (about -2.5 .. +2.5 EV). */
    fun exposure(c: FloatArray, intensity: Double): FloatArray {
        val k = EffectPixelMath.pow2(intensity * 2.5).toFloat()
        return floatArrayOf(c[0] * k, c[1] * k, c[2] * k)
    }

    /** intensity -1..1: gamma of 2^-intensity (+1 brightens midtones, -1 deepens them). */
    fun gamma(c: FloatArray, intensity: Double): FloatArray {
        val g = EffectPixelMath.pow2(-intensity)
        fun f(v: Float): Float = v.coerceIn(0f, 1f).toDouble().pow(g).toFloat()
        return floatArrayOf(f(c[0]), f(c[1]), f(c[2]))
    }

    /** intensity -1..1: saturation boost weighted toward the least saturated pixels. */
    fun vibrance(c: FloatArray, intensity: Double): FloatArray {
        val sat = (c.max() - c.min()).toDouble()
        return EffectPixelMath.saturate(c, 1.0 + intensity * (1.0 - sat))
    }

    /** intensity -1..1: hue rotation of intensity x 180 degrees around the gray axis (luma kept). */
    fun hue(c: FloatArray, intensity: Double): FloatArray {
        val angle = intensity * PI
        val cs = cos(angle).toFloat()
        val sn = sin(angle).toFloat()
        val a = 0.57735026f   // (1, 1, 1) / sqrt(3)
        val d = (1f - cs) * (a * c[0] + a * c[1] + a * c[2])
        // a x c for a = (a, a, a)
        val x = a * (c[2] - c[1])
        val y = a * (c[0] - c[2])
        val z = a * (c[1] - c[0])
        return floatArrayOf(c[0] * cs + a * d + x * sn, c[1] * cs + a * d + y * sn, c[2] * cs + a * d + z * sn)
    }

    /**
     * intensity 0..1: reduce each channel to mix(64, 3, intensity) levels. The quantized picture is
     * faded in over the first eighth of the slider, so intensity 0 is an exact no-op like every
     * other point effect (64 levels at the minimum still banded smooth gradients).
     */
    fun posterize(c: FloatArray, intensity: Double): FloatArray {
        val k = intensity.coerceIn(0.0, 1.0).takeIf { it.isFinite() } ?: 0.0
        val levels = 64.0 + (3.0 - 64.0) * k
        val n = (levels - 1.0)
        val blend = min(1.0, k * 8.0).toFloat()
        fun f(v: Float): Float {
            val q = (floor(v.coerceIn(0f, 1f).toDouble() * n + 0.5) / n).toFloat()
            return v + (q - v) * blend
        }
        return floatArrayOf(f(c[0]), f(c[1]), f(c[2]))
    }

    /**
     * intensity 0..1: black-and-white cut at luma mix(0.05, 0.95, intensity), faded in over the
     * first eighth of the slider so intensity 0 is an exact no-op (same rule as posterize).
     */
    fun threshold(c: FloatArray, intensity: Double): FloatArray {
        val k = intensity.coerceIn(0.0, 1.0).takeIf { it.isFinite() } ?: 0.0
        val t = (0.05 + 0.90 * k).toFloat()
        val v = if (EffectPixelMath.luma709(c[0], c[1], c[2]) >= t) 1f else 0f
        val blend = min(1.0, k * 8.0).toFloat()
        return floatArrayOf(c[0] + (v - c[0]) * blend, c[1] + (v - c[1]) * blend, c[2] + (v - c[2]) * blend)
    }

    /** intensity 0..1: quantize luma to mix(12, 3, intensity) bands, hue kept. */
    fun toon(c: FloatArray, intensity: Double): FloatArray {
        val n = 12.0 + (3.0 - 12.0) * intensity
        val l = EffectPixelMath.luma709(c[0], c[1], c[2]).toDouble()
        val q = floor(l * n + 0.5) / n
        val k = min(1.0, intensity * 2.0)
        fun f(v: Float): Float {
            val tint = if (l > 0.05) v / l.toFloat() else v
            return v + (tint * q.toFloat() - v) * k.toFloat()
        }
        return floatArrayOf(f(c[0]), f(c[1]), f(c[2]))
    }
}
