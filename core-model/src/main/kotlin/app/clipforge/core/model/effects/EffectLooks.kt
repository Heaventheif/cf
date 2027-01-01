package app.clipforge.core.model.effects

/**
 * Cinematic looks as DATA: one recipe per look, evaluated on the CPU by [look] and baked into
 * the generated GLSL by the shader catalog — one definition for both.
 */
object EffectLooks {

    /** A three-channel grade constant (split-tone tints, per-channel gains). */
    data class Vec3(val x: Double, val y: Double, val z: Double)

    /**
     * A cinematic look recipe; [look] scales every step by the intensity.
     *
     * @param shadow additive tint for the shadows (dark pixels), negative values subtract.
     * @param highlight additive tint for the highlights.
     * @param multiply per-channel gain (white balance / cast).
     * @param saturation change of the luma-preserving saturation (0 none, -1 grayscale).
     * @param lift 0..1 blend toward [LIFT_COLOR]: faded blacks.
     * @param contrast change of the contrast around the 0.5 pivot.
     * @param exposure gain in stops (applied as 2^stops).
     */
    data class Look(
        val shadow: Vec3,
        val highlight: Vec3,
        val multiply: Vec3,
        val saturation: Double,
        val lift: Double,
        val contrast: Double,
        val exposure: Double,
    )

    /** The color faded blacks drift toward (a warm near-black, like aged print). */
    val LIFT_COLOR = Vec3(0.090, 0.080, 0.085)

    private val looks: Map<String, Look> = mapOf(
        "effect.look.tealorange" to Look(
            shadow = Vec3(-0.060, 0.020, 0.090), highlight = Vec3(0.090, 0.030, -0.080),
            multiply = Vec3(1.0, 1.0, 1.0), saturation = 0.15, lift = 0.0, contrast = 0.10,
            exposure = 0.0,
        ),
        "effect.look.cinematic" to Look(
            shadow = Vec3(0.000, 0.020, 0.050), highlight = Vec3(0.040, 0.010, -0.030),
            multiply = Vec3(1.0, 0.99, 0.96), saturation = 0.10, lift = 0.06, contrast = 0.15,
            exposure = -0.10,
        ),
        "effect.look.vintage" to Look(
            shadow = Vec3(0.040, 0.030, 0.060), highlight = Vec3(0.080, 0.040, -0.020),
            multiply = Vec3(1.04, 1.0, 0.88), saturation = -0.35, lift = 0.12, contrast = -0.20,
            exposure = 0.10,
        ),
        "effect.look.noir" to Look(
            shadow = Vec3(0.020, 0.020, 0.030), highlight = Vec3(0.030, 0.030, 0.030),
            multiply = Vec3(1.0, 1.0, 1.0), saturation = -1.0, lift = 0.05, contrast = 0.40,
            exposure = 0.0,
        ),
        "effect.look.retro" to Look(
            shadow = Vec3(0.050, 0.000, 0.030), highlight = Vec3(0.100, 0.030, 0.000),
            multiply = Vec3(1.08, 0.98, 0.90), saturation = 0.10, lift = 0.10, contrast = -0.15,
            exposure = 0.05,
        ),
        "effect.look.instant" to Look(
            shadow = Vec3(0.000, 0.040, 0.040), highlight = Vec3(0.060, 0.040, 0.000),
            multiply = Vec3(0.98, 1.0, 1.02), saturation = -0.25, lift = 0.10, contrast = -0.15,
            exposure = 0.15,
        ),
        "effect.look.goldenhour" to Look(
            shadow = Vec3(0.050, 0.000, 0.040), highlight = Vec3(0.140, 0.060, -0.040),
            multiply = Vec3(1.06, 1.0, 0.92), saturation = 0.15, lift = 0.0, contrast = 0.05,
            exposure = 0.15,
        ),
        "effect.look.arctic" to Look(
            shadow = Vec3(0.000, 0.030, 0.080), highlight = Vec3(0.000, 0.020, 0.050),
            multiply = Vec3(0.94, 0.99, 1.08), saturation = -0.20, lift = 0.04, contrast = 0.18,
            exposure = 0.0,
        ),
        "effect.look.bleach" to Look(
            shadow = Vec3(0.020, 0.020, 0.020), highlight = Vec3(0.040, 0.030, 0.020),
            multiply = Vec3(1.0, 1.0, 1.0), saturation = -0.70, lift = 0.03, contrast = 0.40,
            exposure = 0.05,
        ),
        "effect.look.crossprocess" to Look(
            shadow = Vec3(-0.020, 0.050, 0.080), highlight = Vec3(0.080, 0.050, -0.060),
            multiply = Vec3(1.0, 1.0, 1.0), saturation = 0.30, lift = 0.0, contrast = 0.20,
            exposure = 0.0,
        ),
        "effect.look.filmemulation" to Look(
            shadow = Vec3(0.020, 0.012, 0.030), highlight = Vec3(0.060, 0.040, 0.010),
            multiply = Vec3(1.03, 1.0, 0.97), saturation = -0.15, lift = 0.07, contrast = 0.08,
            exposure = -0.05,
        ),
        "effect.look.polaroid" to Look(
            shadow = Vec3(0.030, 0.020, 0.010), highlight = Vec3(0.070, 0.050, 0.010),
            multiply = Vec3(1.04, 1.0, 0.94), saturation = -0.20, lift = 0.12, contrast = -0.12,
            exposure = 0.08,
        ),
        "effect.look.lomo" to Look(
            shadow = Vec3(0.010, 0.030, 0.040), highlight = Vec3(0.090, 0.020, -0.050),
            multiply = Vec3(1.06, 0.99, 0.98), saturation = 0.45, lift = 0.0, contrast = 0.30,
            exposure = -0.05,
        ),
        "effect.look.pastel" to Look(
            shadow = Vec3(0.050, 0.040, 0.060), highlight = Vec3(0.040, 0.030, 0.040),
            multiply = Vec3(1.0, 1.0, 1.02), saturation = -0.40, lift = 0.16, contrast = -0.20,
            exposure = 0.12,
        ),
        "effect.look.cyberpunk" to Look(
            shadow = Vec3(0.030, -0.020, 0.090), highlight = Vec3(0.090, 0.000, 0.020),
            multiply = Vec3(1.06, 0.97, 1.10), saturation = 0.40, lift = 0.03, contrast = 0.25,
            exposure = -0.05,
        ),
        "effect.look.moonlight" to Look(
            shadow = Vec3(-0.020, 0.010, 0.060), highlight = Vec3(0.000, 0.020, 0.060),
            multiply = Vec3(0.88, 0.96, 1.14), saturation = -0.45, lift = 0.02, contrast = 0.22,
            exposure = -0.25,
        ),
        "effect.look.sunset" to Look(
            shadow = Vec3(0.060, 0.010, 0.040), highlight = Vec3(0.160, 0.070, -0.030),
            multiply = Vec3(1.10, 0.98, 0.88), saturation = 0.20, lift = 0.05, contrast = 0.08,
            exposure = 0.10,
        ),
        "effect.look.velvet" to Look(
            shadow = Vec3(0.040, 0.000, 0.030), highlight = Vec3(0.050, 0.020, 0.030),
            multiply = Vec3(1.02, 0.98, 1.0), saturation = -0.15, lift = 0.08, contrast = 0.12,
            exposure = -0.08,
        ),
        "effect.look.antique" to Look(
            shadow = Vec3(0.050, 0.040, 0.020), highlight = Vec3(0.090, 0.070, 0.040),
            multiply = Vec3(1.06, 1.0, 0.84), saturation = -0.50, lift = 0.14, contrast = -0.25,
            exposure = 0.05,
        ),
        "effect.look.portra" to Look(
            shadow = Vec3(0.030, 0.010, 0.010), highlight = Vec3(0.050, 0.030, 0.000),
            multiply = Vec3(1.04, 1.0, 0.94), saturation = -0.22, lift = 0.10, contrast = -0.10,
            exposure = 0.10,
        ),
    )

    /** The look defined for [typeId], or null when [typeId] is not a look effect. */
    fun lookFor(typeId: String): Look? = looks[typeId]

    /** Every look type id. */
    val lookTypeIds: Set<String> = looks.keys

    /** Evaluate a look [recipe] on one pixel; [intensity] 0 leaves the color unchanged. */
    fun look(c: FloatArray, recipe: Look, intensity: Double): FloatArray {
        val i = intensity
        val l = EffectPixelMath.luma709(c[0], c[1], c[2]).toDouble()
        val w = smoothstep01((l - 0.15) / 0.70)
        val sx = recipe.shadow.x + (recipe.highlight.x - recipe.shadow.x) * w
        val sy = recipe.shadow.y + (recipe.highlight.y - recipe.shadow.y) * w
        val sz = recipe.shadow.z + (recipe.highlight.z - recipe.shadow.z) * w
        var r = c[0] + (sx * i).toFloat()
        var g = c[1] + (sy * i).toFloat()
        var b = c[2] + (sz * i).toFloat()
        r *= (1.0 + (recipe.multiply.x - 1.0) * i).toFloat()
        g *= (1.0 + (recipe.multiply.y - 1.0) * i).toFloat()
        b *= (1.0 + (recipe.multiply.z - 1.0) * i).toFloat()
        val s = EffectPixelMath.saturate(floatArrayOf(r, g, b), 1.0 + recipe.saturation * i)
        val lift = recipe.lift * i
        val keep = (1.0 - lift).toFloat()
        r = s[0] * keep + (LIFT_COLOR.x * lift).toFloat()
        g = s[1] * keep + (LIFT_COLOR.y * lift).toFloat()
        b = s[2] * keep + (LIFT_COLOR.z * lift).toFloat()
        val kf = (1.0 + recipe.contrast * i).toFloat()
        val gf = EffectPixelMath.pow2(recipe.exposure * i).toFloat()
        return floatArrayOf(
            EffectPixelMath.clamp01(EffectPixelMath.clamp01((r - 0.5f) * kf + 0.5f) * gf),
            EffectPixelMath.clamp01(EffectPixelMath.clamp01((g - 0.5f) * kf + 0.5f) * gf),
            EffectPixelMath.clamp01(EffectPixelMath.clamp01((b - 0.5f) * kf + 0.5f) * gf),
        )
    }

    /** The GLSL smoothstep(0, 1, x): clamp then 3t^2 - 2t^3. */
    fun smoothstep01(t: Double): Double {
        val x = t.coerceIn(0.0, 1.0)
        return x * x * (3.0 - 2.0 * x)
    }
}
