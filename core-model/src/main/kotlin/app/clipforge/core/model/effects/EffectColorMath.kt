package app.clipforge.core.model.effects

/**
 * CPU twins of the color remaps: sepia, grayscale, invert and duotone — formula-for-formula
 * the GLSL bodies of EffectShaderCatalog.
 */
object EffectColorMath {

    /** intensity 0..1: mix toward the classic sepia tone of the pixel. */
    fun sepia(c: FloatArray, intensity: Double): FloatArray {
        val (r, g, b) = Triple(c[0], c[1], c[2])
        val sr = 0.393f * r + 0.769f * g + 0.189f * b
        val sg = 0.349f * r + 0.686f * g + 0.168f * b
        val sb = 0.272f * r + 0.534f * g + 0.131f * b
        // The shader clamps the sepia target before mixing (white stays a warm white).
        val target = floatArrayOf(
            EffectPixelMath.clamp01(sr), EffectPixelMath.clamp01(sg), EffectPixelMath.clamp01(sb),
        )
        return EffectPixelMath.mixColor(c, target, intensity)
    }

    /** intensity 0..1: mix toward the Rec. 601 luma (grayscale). */
    fun grayscale(c: FloatArray, intensity: Double): FloatArray {
        val l = EffectPixelMath.luma601(c[0], c[1], c[2])
        return EffectPixelMath.mixColor(c, floatArrayOf(l, l, l), intensity)
    }

    /** intensity 0..1: mix toward the inverted color. */
    fun invert(c: FloatArray, intensity: Double): FloatArray =
        EffectPixelMath.mixColor(c, floatArrayOf(1f - c[0], 1f - c[1], 1f - c[2]), intensity)

    /** intensity 0..1: map luma onto a deep blue -> warm cream gradient. */
    fun duotone(c: FloatArray, intensity: Double): FloatArray {
        val t = EffectLooks.smoothstep01(EffectPixelMath.luma709(c[0], c[1], c[2]).toDouble())
        val d = floatArrayOf(
            (0.10 + 0.90 * t).toFloat(), (0.02 + 0.84 * t).toFloat(), (0.22 - 0.67 * t).toFloat(),
        )
        return EffectPixelMath.mixColor(c, d, intensity)
    }
}
