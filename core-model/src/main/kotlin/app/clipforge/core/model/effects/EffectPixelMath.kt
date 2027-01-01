package app.clipforge.core.model.effects

import app.clipforge.core.model.feature.EffectParameterSchema
import kotlin.math.pow

/**
 * CPU reference for every POINT-COLOR shader effect (EffectParameterSchema.pointColorTypeIds):
 * the SAME formulas the generated GLSL in EffectShaderCatalog runs, so CPU tests and GPU output
 * agree by construction. This object dispatches and owns the shared luma / saturation
 * primitives; the remaps live in [EffectToneMath] and [EffectColorMath], the looks (grade
 * recipes as data) in [EffectLooks]. Kernel and geometry effects (blur, glow, fisheye, ...) have
 * no CPU twin because they read more than one source pixel.
 */
object EffectPixelMath {

    /** One RGB color (0..1 per channel) in the same space the shaders use. */
    data class Rgb(val r: Float, val g: Float, val b: Float)

    /** Luma weights (Rec. 709) shared with the shaders. */
    private const val LUMA_R = 0.2126f
    private const val LUMA_G = 0.7152f
    private const val LUMA_B = 0.0722f

    /** Rec. 601 luma, the classic "perceived brightness" used by sepia / grayscale. */
    fun luma601(r: Float, g: Float, b: Float): Float = 0.299f * r + 0.587f * g + 0.114f * b

    /** Rec. 709 luma. */
    fun luma709(r: Float, g: Float, b: Float): Float = LUMA_R * r + LUMA_G * g + LUMA_B * b

    /** Luma-preserving saturation: [s] 1 keeps, 0 grayscale, -1 inverts the chroma. */
    fun saturate(c: FloatArray, s: Double): FloatArray {
        val l = luma709(c[0], c[1], c[2])
        val f = s.toFloat()
        return floatArrayOf(l + (c[0] - l) * f, l + (c[1] - l) * f, l + (c[2] - l) * f)
    }

    /**
     * Apply the point-color effect [typeId] with [intensity] to one pixel; null when the type has
     * no CPU twin (kernel / geometry effects) or is unknown.
     */
    fun apply(typeId: String, r: Float, g: Float, b: Float, intensity: Double): Rgb? =
        apply(typeId, r, g, b, intensity, emptyMap())

    /**
     * Same, with the effect's extra parameters ([params]); an absent parameter falls back to its
     * schema default (the value the shader uniform would carry too).
     */
    fun apply(
        typeId: String,
        r: Float,
        g: Float,
        b: Float,
        intensity: Double,
        params: Map<String, Double>,
    ): Rgb? {
        if (typeId !in EffectParameterSchema.pointColorTypeIds) return null
        // The schema validates intensities before they reach here; the clamp keeps the CPU twins
        // finite for any other caller (NaN stays NaN through coerceIn inside the remaps).
        val k = intensity.takeIf { it.isFinite() }?.coerceIn(-1.0, 1.0) ?: 0.0
        val c = floatArrayOf(r, g, b)
        fun p(key: String): Double =
            params[key] ?: EffectParameterSchema.specFor(typeId)?.params?.firstOrNull { it.key == key }?.default ?: 0.0
        val out = when (typeId) {
            "effect.exposure" -> EffectToneMath.exposure(c, k)
            "effect.gamma" -> EffectToneMath.gamma(c, k)
            "effect.vibrance" -> EffectToneMath.vibrance(c, k)
            "effect.hue" -> EffectToneMath.hue(c, k)
            "effect.posterize" -> EffectToneMath.posterize(c, k)
            "effect.threshold" -> EffectToneMath.threshold(c, k)
            "effect.toon" -> EffectToneMath.toon(c, k)
            "effect.sepia" -> EffectColorMath.sepia(c, k)
            "effect.grayscale" -> EffectColorMath.grayscale(c, k)
            "effect.invert" -> EffectColorMath.invert(c, k)
            "effect.duotone" -> EffectColorMath.duotone(c, k)
            "effect.levels" -> EffectColorGradeMath.levels(c, k, p("black"), p("white"), p("gamma"))
            "effect.curves.master" -> EffectColorGradeMath.curvesMaster(c, k, p("lift"), p("gamma"), p("gain"))
            "effect.curves.rgb" -> EffectColorGradeMath.curvesRgb(
                c, k, p("liftR"), p("gainR"), p("liftG"), p("gainG"), p("liftB"), p("gainB"),
            )
            "effect.whitebalance" -> EffectColorGradeMath.whiteBalance(c, k, p("temperature"), p("tint"))
            "effect.colorbalance" -> EffectColorGradeMath.colorBalance(c, k, p("red"), p("green"), p("blue"))
            "effect.splittone" -> EffectColorGradeMath.splitTone(
                c, k, p("shadowHue"), p("highlightHue"), p("balance"),
            )
            "effect.selectivecolor" -> EffectHueGradeMath.selectiveColor(
                c, k, p("hue"), p("range"), p("saturation"), p("lightness"),
            )
            "effect.hsl" -> EffectHueGradeMath.hslChannels(
                c, k, p("reds"), p("yellows"), p("greens"), p("cyans"), p("blues"), p("magentas"),
            )
            "effect.colorisolation" -> EffectHueGradeMath.colorIsolation(c, k, p("hue"), p("range"))
            "effect.colorreplace" -> EffectHueGradeMath.colorReplace(
                c, k, p("hue"), p("targetHue"), p("range"),
            )
            else -> EffectLooks.lookFor(typeId)?.let { EffectLooks.look(c, it, k) }
                ?: return null
        }
        // Clamp like the generated GLSL does at the end of the chain.
        return Rgb(clamp01(out[0]), clamp01(out[1]), clamp01(out[2]))
    }

    /** GLSL `mix(from, to, t)` per channel. */
    internal fun mixColor(from: FloatArray, to: FloatArray, t: Double): FloatArray {
        val f = t.toFloat()
        return floatArrayOf(
            from[0] + (to[0] - from[0]) * f,
            from[1] + (to[1] - from[1]) * f,
            from[2] + (to[2] - from[2]) * f,
        )
    }

    internal fun clamp01(v: Float): Float = v.coerceIn(0f, 1f)

    /** 2^x (kotlin.math has no exp2; the shaders use GLSL exp2). */
    internal fun pow2(x: Double): Double = 2.0.pow(x)
}
