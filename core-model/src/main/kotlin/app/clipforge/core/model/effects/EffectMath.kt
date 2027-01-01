package app.clipforge.core.model.effects

import app.clipforge.core.model.feature.EffectParameterSchema
import app.clipforge.core.model.project.EffectInstance

/**
 * Effect math in pure Kotlin: the SAME normalized parameter space (−1..1 / 0..1) used by GL
 * shaders and by CPU evaluation.
 */
object EffectMath {

    // Color adjustments (per-pixel, normalized params)

    /** intensity −1..1: 0 = original, +1 = +100% brightness, −1 = nearly black. */
    fun brightness(r: Float, g: Float, b: Float, intensity: Double): Triple<Float, Float, Float> {
        val f = intensity.toFloat()
        return Triple(clamp01(r + f), clamp01(g + f), clamp01(b + f))
    }

    /** intensity −1..1: 0 = original, ±1 = full contrast stretch around 0.5 pivot. */
    fun contrast(r: Float, g: Float, b: Float, intensity: Double): Triple<Float, Float, Float> {
        val c = 1.0 + intensity
        return Triple(
            clamp01(((r - 0.5f) * c.toFloat()) + 0.5f),
            clamp01(((g - 0.5f) * c.toFloat()) + 0.5f),
            clamp01(((b - 0.5f) * c.toFloat()) + 0.5f),
        )
    }

    /** intensity −1..1: 0 = grayscale, +1 = full saturation boost, −1 = grayscale (mirrored). */
    fun saturation(r: Float, g: Float, b: Float, intensity: Double): Triple<Float, Float, Float> {
        val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
        val s = (1.0 + intensity).toFloat().coerceAtLeast(0f)
        return Triple(
            clamp01(lum + (r - lum) * s),
            clamp01(lum + (g - lum) * s),
            clamp01(lum + (b - lum) * s),
        )
    }

    /** intensity −1..1: warm (amber) ↔ cool (blue) white-balance shift. */
    fun temperature(r: Float, g: Float, b: Float, intensity: Double): Triple<Float, Float, Float> {
        val t = intensity.toFloat()
        return Triple(clamp01(r + t * 0.1f), g, clamp01(b - t * 0.1f))
    }

    /** intensity −1..1: green ↔ magenta tint. */
    fun tint(r: Float, g: Float, b: Float, intensity: Double): Triple<Float, Float, Float> {
        val t = intensity.toFloat()
        return Triple(clamp01(r + t * 0.05f), clamp01(g - t * 0.1f), clamp01(b + t * 0.05f))
    }

    // effects

    // Filter presets: parameter bundles over effects with ONE "intensity" parameter (the five
    // color controls plus the single-parameter looks). Every key maps to "effect.<key>".

    data class FilterPreset(
        val id: String,
        val displayName: String,
        val parameters: Map<String, Double>,
    )

    val filterPresets: List<FilterPreset> = listOf(
        FilterPreset("filter.neutral", "Neutral", emptyMap()),
        FilterPreset("filter.vivid", "Vivid", mapOf(
            "saturation" to 0.35, "contrast" to 0.15, "brightness" to 0.02)),
        FilterPreset("filter.warm", "Warm", mapOf(
            "temperature" to 0.5, "saturation" to 0.1)),
        FilterPreset("filter.cold", "Cold", mapOf(
            "temperature" to -0.5, "contrast" to 0.1)),
        FilterPreset("filter.noir", "Noir", mapOf(
            "saturation" to -1.0, "contrast" to 0.45)),
        FilterPreset("filter.fade", "Fade", mapOf(
            "contrast" to -0.2, "brightness" to 0.08, "saturation" to -0.15)),
        FilterPreset("filter.dramatic", "Dramatic", mapOf(
            "contrast" to 0.3, "saturation" to 0.25, "vibrance" to 0.2)),
        FilterPreset("filter.pastel", "Pastel", mapOf(
            "saturation" to -0.25, "brightness" to 0.08, "temperature" to 0.15)),
        FilterPreset("filter.mono", "Mono", mapOf("grayscale" to 1.0)),
        FilterPreset("filter.lomo", "Lomo", mapOf(
            "vignette" to 0.6, "contrast" to 0.25, "saturation" to 0.3)),
        FilterPreset("filter.tealorange", "Teal & Orange", mapOf("look.tealorange" to 1.0)),
        FilterPreset("filter.cinematic", "Cinematic", mapOf("look.cinematic" to 0.8)),
        FilterPreset("filter.vintage", "Vintage", mapOf("look.vintage" to 0.9)),
        FilterPreset("filter.golden", "Golden", mapOf("look.goldenhour" to 0.8)),
        FilterPreset("filter.arctic", "Arctic", mapOf("look.arctic" to 0.8)),
    )

    /**
     * Effect types a filter preset can drive: exactly the schema effects with a single
     * "intensity" parameter (a preset key `k` addresses `effect.k`).
     */
    val presetCapableTypeIds: Set<String> =
        EffectParameterSchema.all
            .filter { it.params.map { p -> p.key } == listOf("intensity") }
            .mapTo(LinkedHashSet()) { it.typeId }

    /**
     * Applies a whole effect chain (in order) to one pixel. Intensity scaling: `strength` 0..1
     * blends between original and fully-applied result.
     */
    fun applyChain(
        r: Float, g: Float, b: Float,
        effects: List<EffectInstance>,
        strength: Double = 1.0,
    ): Triple<Float, Float, Float> {
        var (cr, cg, cb) = Triple(r, g, b)
        for (effect in effects) {
            if (effect.enabled) {
                val intensity = EffectParameterSchema.intensityOf(effect) * strength
                val result = when (effect.typeId) {
                    "effect.brightness" -> brightness(cr, cg, cb, intensity)
                    "effect.contrast" -> contrast(cr, cg, cb, intensity)
                    "effect.saturation" -> saturation(cr, cg, cb, intensity)
                    "effect.temperature" -> temperature(cr, cg, cb, intensity)
                    "effect.tint" -> tint(cr, cg, cb, intensity)
                    // Every other point-color effect (exposure, gamma, looks, ...) has its
                    // CPU twin in EffectPixelMath; kernel/geometry effects return null here.
                    else -> pointColor(effect.typeId, cr, cg, cb, intensity)
                }
                if (result != null) {
                    cr = result.first; cg = result.second; cb = result.third
                }
            }
        }
        return Triple(cr, cg, cb)
    }

    private fun clamp01(v: Float): Float = v.coerceIn(0f, 1f)

    private fun pointColor(
        typeId: String,
        r: Float,
        g: Float,
        b: Float,
        intensity: Double,
    ): Triple<Float, Float, Float>? =
        EffectPixelMath.apply(typeId, r, g, b, intensity)?.let { Triple(it.r, it.g, it.b) }
}
