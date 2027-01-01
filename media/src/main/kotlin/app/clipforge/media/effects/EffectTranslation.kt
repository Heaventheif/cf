@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.clipforge.media.effects


import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.HslAdjustment
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.effects.EffectMath

/**
 * EffectTranslation (P4-3): translates the project's effect chain into REAL Media3 Transformer
 * effects for the EXPORT path.
 */
object EffectTranslation {

    enum class MappedKind { BRIGHTNESS, CONTRAST, HSL_SATURATION }

    /**
     * The ADDITIVE color family (temperature/tint): rendered through [CustomShaderEffect]'s
     * EffectShaders GLSL — the EXACT additive formulas the GL preview uses (color.r += uEff × 0.1 …).
     * Media3's RgbAdjustment is scale-only and could not express the additive offsets, so the
     * Transformer export used to diverge from the preview (Phase 3.1 parity fix).
     */
    private val ADDITIVE_SHADER_TYPES = setOf("effect.temperature", "effect.tint")

    /**
     * Effects rendered through CustomShaderEffect (the GL shader family): every effect the schema
     * marks TRANSFORMER_CUSTOM_SHADER except the additive pair above. Derived from the schema so a
     * new catalog effect is routed here without a second list to maintain.
     */
    private val GL_ONLY_TYPES: Set<String> =
        app.clipforge.core.model.feature.EffectParameterSchema.shaderTypeIds - ADDITIVE_SHADER_TYPES

    /**
     * ORDER CAPABILITY (the router's gate): TRUE when [effects] can be expressed by what
     * [planFor] + the Transformer builder emit — WITHOUT changing what the preview shows.
     *
     * What is emitted (and therefore the only order the export can honor):
     *   [additive Brightness entries, in chain position]
     *   → [contrast] → [saturation] → [ONE CustomShaderEffect for the shader family
     *   (blur/sharpen/vignette/colorgrade/temperature/tint + the EffectShaderCatalog), in chain
     *   order within it].
     *
     * A chain is NOT expressible (it must route to the GL composition backend) when:
     *  1. a stock effect comes AFTER a shader-family one (stock always runs first);
     *  2. the stock effects are not in that emitted order: brightness
     *     (rank 0) before contrast (rank 1) before saturation (rank 2). Additive brightness
     *     does not commute with contrast, so [contrast, brightness] would export reversed;
     *  3. contrast or saturation repeats ([planFor] keeps only the LAST entry).
     *
     * Material means "planFor emits something": brightness with a non-zero offset, contrast /
     * saturation at a non-zero intensity. Shader-family effects (incl. temperature/tint) and
     * unknown type ids are ignored here — they fold into the trailing CustomShaderEffect in
     * chain order, exactly as the preview applies them.
     */
    fun canTranslateInOrder(effects: List<EffectInstance>): Boolean {
        var sawShaderFamily = false
        var rank = 0
        var contrastCount = 0
        var saturationCount = 0
        for (effect in effects) {
            if (!effect.enabled) continue
            val intensity = app.clipforge.core.model.feature.EffectParameterSchema.intensityOf(effect)
            val type = effect.typeId
            if (type in GL_ONLY_TYPES || type in ADDITIVE_SHADER_TYPES) {
                sawShaderFamily = true
                continue
            }
            val stockRank = when (type) {
                "effect.brightness" -> if (intensity.coerceIn(-1.0, 1.0) != 0.0) 0 else continue
                "effect.contrast" -> if (intensity != 0.0) 1 else continue
                "effect.saturation" -> if (intensity != 0.0) 2 else continue
                else -> continue   // unknown types: planFor ignores them; so does this check
            }
            // (1) stock after the shader family, (2) stock out of the emitted order.
            if (sawShaderFamily || stockRank < rank) return false
            rank = stockRank
            when (type) {
                "effect.contrast" -> contrastCount++
                "effect.saturation" -> saturationCount++
            }
        }
        return contrastCount <= 1 && saturationCount <= 1
    }

    /** Pure translation result for one chain (no Media3 objects). */
    data class Mapped(
        val kind: MappedKind,
        val brightness: Float? = null,
        val contrast: Float? = null,
        val saturation: Float? = null,
    )

    /** Pure mapping of a chain to Media3 effect families + parameters. */
    fun planFor(effects: List<EffectInstance>): List<Mapped> {
        var saturation: Float? = null
        var contrast: Float? = null
        val out = mutableListOf<Mapped>()

        effects.filter { it.enabled }.forEach { effect ->
            // Unified parameter key: resolve through the schema so preview shaders and this export
            // translation agree on the "intensity" key (legacy "amount" is a read-only fallback).
            val intensity =
                app.clipforge.core.model.feature.EffectParameterSchema.intensityOf(effect).toFloat()
            when (effect.typeId) {
                "effect.brightness" -> {
                    // Additive brightness — exactly EffectShaders (color.rgb + uEff) and
                    // EffectMath.brightness (clamp01(c + intensity)), which is what the preview
                    // shows. Media3's stock Brightness adds the value to every channel. The old
                    // multiplicative gain (1 + intensity) left black pixels black and pushed
                    // highlights much harder than shadows.
                    val offset = intensity.coerceIn(-1f, 1f)
                    if (offset != 0f) out += Mapped(MappedKind.BRIGHTNESS, brightness = offset)
                }
                "effect.saturation" -> if (intensity != 0f) saturation = intensity
                "effect.contrast" -> if (intensity != 0f) contrast = intensity
                // Phase 3.1: temperature/tint are ADDITIVE in the GL preview — they translate
                // through CustomShaderEffect's EffectShaders GLSL, NOT through scale-only
                // RgbAdjustment (which diverged from the preview). Blur/sharpen/vignette/
                // colorgrade likewise export via CustomShaderEffect; see
                // TransformerExportService.buildVideoItem.
                else -> return@forEach
            }
        }

        contrast?.let { out += Mapped(MappedKind.CONTRAST, contrast = it.coerceIn(-1f, 1f)) }
        saturation?.let { out += Mapped(MappedKind.HSL_SATURATION, saturation = it.coerceIn(-1f, 1f)) }
        return out
    }

    /**
     * Media3 effects for one clip's chain (runtime; touches android.opengl). Brightness maps to
     * the stock additive [Brightness] (−1..1); the other families as before. The additive color
     * family (temperature/tint) and the shader family are rendered by [CustomShaderEffect].
     */
    fun toMedia3Effects(effects: List<EffectInstance>): List<androidx.media3.effect.GlEffect> =
        planFor(effects).map { m ->
            when (m.kind) {
                MappedKind.BRIGHTNESS -> Brightness(m.brightness!!)
                MappedKind.CONTRAST -> Contrast(m.contrast!!)
                MappedKind.HSL_SATURATION -> HslAdjustment.Builder()
                    .adjustSaturation(m.saturation!!)
                    .build()
            }
        }
}
