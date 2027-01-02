package app.clipforge.media.effects

import app.clipforge.core.model.effects.EffectLooks
import app.clipforge.core.model.feature.EffectParameterSchema

/**
 * GLSL for every effect added after the original nine. [EffectShaders.generate] splices one
 * entry per effect into the SAME fragment body the composition shader and the Transformer's
 * CustomShaderEffect use, so an effect looks identical in preview and export.
 *
 * Conventions for every body (all operate on the `vec3 color` of the current pixel):
 *  - the effect intensity arrives as the float uniform named by [EffectGlsl.u];
 *  - every extra schema parameter arrives as its own float uniform ([EffectGlsl.p]);
 *  - neighbor taps go through [FUNCTIONS] `epSample`, which keeps every tap inside the crop window;
 *  - geometry effects resample the source and blend the result in with the intensity, so 0 is
 *    the untouched picture;
 *  - `vUV` is the layer-local 0..1 coordinate, `uv` the cropped source coordinate;
 *  - `uClipTime` is the clip-local time in seconds (the ONLY time source an animated body reads).
 *
 * The bodies live per family: [EffectToneShaders], [EffectColorShaders], [EffectOverlayShaders],
 * [EffectKernelShaders], [EffectGeometryShaders], [EffectLookShaders] and the 2026-12-31
 * extension families (`EffectBlurShaders`, `EffectLightShaders`, `EffectDistortShaders`,
 * `EffectRetroShaders`, `EffectStylizeShaders`, `EffectColorGradeShaders`, `EffectExtraShaders`). Point-color bodies
 * mirror the CPU twins in app.clipforge.core.model.effects formula for formula (the looks are
 * generated from the SAME recipe data); kernel and geometry effects have no CPU twin.
 */
object EffectShaderCatalog {

    /** Generated GLSL of one catalog effect. */
    data class Entry(
        val body: String,
        /** True when the body samples neighbors (the generator declares uTexelStep). */
        val needsTexel: Boolean,
    )

    /**
     * The uniform names of ONE catalog effect, handed to its body generator. [u] is the
     * intensity uniform; [p] resolves an extra parameter key to its uniform.
     */
    class EffectGlsl(internal val u: String, internal val extraParams: Map<String, String>) {
        /** Uniform name of the extra parameter [key]; a key the schema does not define is a bug. */
        fun p(key: String): String = extraParams[key] ?: error("effect body asked for unknown parameter '$key'")
    }

    /** Helper functions every catalog body may call; declared once per program. */
    const val FUNCTIONS = """
        float epLuma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
        float epHash(vec2 p) { return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453); }
        float epHash3(vec3 p) { return fract(sin(dot(p, vec3(12.9898, 78.233, 37.719))) * 43758.5453); }
        vec2 epCropUv(vec2 s) { return vec2(uCrop.x + s.x * uCrop.z, uCrop.y + s.y * uCrop.w); }
        vec3 epSample(vec2 at, vec2 d) {
            vec2 mn = min(uCrop.xy, uCrop.xy + uCrop.zw);
            vec2 mx = max(uCrop.xy, uCrop.xy + uCrop.zw);
            return texture(uTexture, clamp(at + d * uTexelStep, mn, mx)).rgb;
        }
        // Value noise and a three-octave fbm in the 0..1 range (liquid / heat / turbulence bodies).
        float epNoise(vec2 p) {
            vec2 i = floor(p);
            vec2 f = fract(p);
            vec2 w = f * f * (3.0 - 2.0 * f);
            float a = epHash(i);
            float b = epHash(i + vec2(1.0, 0.0));
            float c = epHash(i + vec2(0.0, 1.0));
            float d = epHash(i + vec2(1.0, 1.0));
            return mix(mix(a, b, w.x), mix(c, d, w.x), w.y);
        }
        float epFbm(vec2 p) {
            return epNoise(p) * 0.5 + epNoise(p * 2.03 + 7.1) * 0.3 + epNoise(p * 4.11 + 3.3) * 0.2;
        }
        // RGB <-> HSV (h in 0..1, s and v in 0..1): the hue-selective grading bodies.
        vec3 epHsv(vec3 c) {
            float mx = max(c.r, max(c.g, c.b));
            float mn = min(c.r, min(c.g, c.b));
            float d = mx - mn;
            float h = 0.0;
            if (d > 1e-6) {
                if (mx == c.r) h = fract((c.g - c.b) / (6.0 * d));
                else if (mx == c.g) h = fract((c.b - c.r) / (6.0 * d) + 1.0 / 3.0);
                else h = fract((c.r - c.g) / (6.0 * d) + 2.0 / 3.0);
            }
            float s = mx > 1e-6 ? d / mx : 0.0;
            return vec3(h, s, mx);
        }
        // Shortest hue distance on the 0..1 hue circle and the triangular band window of the HSL body.
        float epHueDist(float a, float b) {
            float d = abs(a - b);
            return min(d, 1.0 - d);
        }
        float hueWindow(float h, float center) { return max(0.0, 1.0 - epHueDist(h, center) * 6.0); }
        vec3 epRgb(vec3 hsv) {
            vec3 k = mod(vec3(0.0, 2.0 / 3.0, 1.0 / 3.0) + hsv.x, 1.0) * 6.0;
            vec3 p = abs(k - vec3(3.0));
            vec3 c = clamp(p - vec3(1.0), 0.0, 1.0);
            return (c * hsv.y + (1.0 - hsv.y)) * hsv.z;
        }
    """

    /** Uniform name of extra parameter [key] of the effect at chain position [index]. */
    internal fun paramUniformName(index: Int, key: String): String =
        "uEff${index}_${key.filter { it.isLetterOrDigit() || it == '_' }}"

    /** The single-intensity families written before the 2026-12-31 extension (uniform name -> GLSL). */
    private val LEGACY_BODIES: Map<String, (String) -> String> = mapOf(
        "effect.exposure" to EffectToneShaders::exposure,
        "effect.gamma" to EffectToneShaders::gamma,
        "effect.vibrance" to EffectToneShaders::vibrance,
        "effect.hue" to EffectToneShaders::hue,
        "effect.posterize" to EffectToneShaders::posterize,
        "effect.threshold" to EffectToneShaders::threshold,
        "effect.toon" to EffectToneShaders::toon,
        "effect.sepia" to EffectColorShaders::sepia,
        "effect.grayscale" to EffectColorShaders::grayscale,
        "effect.invert" to EffectColorShaders::invert,
        "effect.duotone" to EffectColorShaders::duotone,
        "effect.grain" to EffectOverlayShaders::grain,
        "effect.scanlines" to EffectOverlayShaders::scanlines,
        "effect.lightleak" to EffectOverlayShaders::lightleak,
        "effect.clarity" to EffectKernelShaders::clarity,
        "effect.glow" to EffectKernelShaders::glow,
        "effect.halftone" to EffectKernelShaders::halftone,
        "effect.dither" to EffectKernelShaders::dither,
        "effect.watercolor" to EffectKernelShaders::watercolor,
        "effect.emboss" to EffectKernelShaders::emboss,
        "effect.edges" to EffectKernelShaders::edges,
        "effect.sketch" to EffectKernelShaders::sketch,
        "effect.tiltshift" to EffectKernelShaders::tiltShift,
        "effect.pixelate" to EffectGeometryShaders::pixelate,
        "effect.fisheye" to EffectGeometryShaders::fisheye,
        "effect.bulge" to EffectGeometryShaders::bulge,
        "effect.swirl" to EffectGeometryShaders::swirl,
        "effect.wave" to EffectGeometryShaders::wave,
        "effect.kaleidoscope" to EffectGeometryShaders::kaleidoscope,
        "effect.mirror" to EffectGeometryShaders::mirror,
        "effect.chromatic" to EffectGeometryShaders::chromatic,
        "effect.crt" to EffectGeometryShaders::crt,
    )

    /** Extension families: each object owns its own `bodies` map (type id -> body generator). */
    private val EXTENSION_FAMILIES: List<Map<String, (EffectGlsl) -> String>> = listOf(
        EffectBlurShaders.bodies,
        EffectLightShaders.bodies,
        EffectDistortShaders.bodies,
        EffectRetroShaders.bodies,
        EffectStylizeShaders.bodies,
        EffectColorGradeShaders.bodies,
        EffectExtraShaders.bodies,
    )

    private val extensionBodies: Map<String, (EffectGlsl) -> String> =
        EXTENSION_FAMILIES.flatMap { it.entries }.associate { it.key to it.value }

    init {
        val duplicates = EXTENSION_FAMILIES.flatMap { it.keys }.groupingBy { it }.eachCount().filterValues { it > 1 }
        check(duplicates.isEmpty()) { "an effect body is defined twice: ${duplicates.keys}" }
    }

    /** Every type id this catalog renders. */
    val typeIds: Set<String> = LEGACY_BODIES.keys + extensionBodies.keys + EffectLooks.lookTypeIds

    /** True when [typeId] samples neighbors of the pixel (uTexelStep must be declared). */
    fun needsTexel(typeId: String): Boolean = entryFor(typeId, 0)?.needsTexel ?: false

    /**
     * The GLSL for [typeId] at chain position [index]: its intensity uniform is `uEff<index>`,
     * its extra parameters `uEff<index>_<key>`.
     */
    fun entryFor(typeId: String, index: Int, extraParams: Map<String, String> = emptyMap()): Entry? {
        val glsl = EffectGlsl("uEff$index", extraParams)
        val body = when {
            typeId in EffectLooks.lookTypeIds -> EffectLookShaders.look(typeId, glsl.u)
            typeId in LEGACY_BODIES -> LEGACY_BODIES.getValue(typeId).invoke(glsl.u)
            else -> extensionBodies[typeId]?.invoke(glsl) ?: return null
        }
        return Entry(body, needsTexel = body.contains("epSample(") || body.contains("uTexelStep"))
    }
}

/** A braced block with trimmed, indented lines: locals never leak between effects. */
internal fun glslBlock(code: String): String =
    "{\n" + code.trimIndent().prependIndent("    ") + "\n}\n"
