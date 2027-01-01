package app.clipforge.core.model.rendering

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import app.clipforge.core.model.animation.KeyframeEvaluator

/**
 * Blend modes + Chroma key math — the exact formulas the GL shaders use (single source of
 * truth, so preview == export). All inputs/outputs are normalized 0..1 RGBA.
 */
object BlendModes {

    /** dst = backdrop, src = layer being composited, alpha = layer opacity 0..1. */
    fun blend(mode: BlendMode, dstR: Float, dstG: Float, dstB: Float,
              srcR: Float, srcG: Float, srcB: Float, alpha: Float): Triple<Float, Float, Float> {
        val r: Float
        val g: Float
        val b: Float
        when (mode) {
            BlendMode.NORMAL -> { r = srcR; g = srcG; b = srcB }
            BlendMode.MULTIPLY -> { r = dstR * srcR; g = dstG * srcG; b = dstB * srcB }
            BlendMode.SCREEN -> {
                r = 1 - (1 - dstR) * (1 - srcR); g = 1 - (1 - dstG) * (1 - srcG); b = 1 - (1 - dstB) * (1 - srcB)
            }
            BlendMode.OVERLAY -> {
                r = overlay(dstR, srcR); g = overlay(dstG, srcG); b = overlay(dstB, srcB)
            }
            BlendMode.ADD -> {
                r = dstR + srcR; g = dstG + srcG; b = dstB + srcB
            }
            BlendMode.DARKEN -> { r = min(dstR, srcR); g = min(dstG, srcG); b = min(dstB, srcB) }
            BlendMode.LIGHTEN -> { r = maxOf(dstR, srcR); g = maxOf(dstG, srcG); b = maxOf(dstB, srcB) }
        }
        // Standard alpha compositing onto the blend result.
        return Triple(
            (dstR * (1 - alpha) + r * alpha).coerceIn(0f, 1f),
            (dstG * (1 - alpha) + g * alpha).coerceIn(0f, 1f),
            (dstB * (1 - alpha) + b * alpha).coerceIn(0f, 1f),
        )
    }

    private fun overlay(dst: Float, src: Float): Float =
        if (dst <= 0.5f) 2f * dst * src else 1f - 2f * (1f - dst) * (1f - src)

    enum class BlendMode { NORMAL, MULTIPLY, SCREEN, OVERLAY, ADD, DARKEN, LIGHTEN }
}

/**
 * Chroma key in the luma/chroma (opponent) plane. Shaded backdrop pixels keep the key HUE, so
 * they key like the lit backdrop; the key amount is scaled by the pixel's chroma-to-luma ratio so
 * neutral pixels (gray clothing, a white shirt carrying spill) stay opaque. Achromatic keys
 * (black / white / gray) key on luma distance instead. Every function here is mirrored
 * formula-for-formula by the GLSL in ShaderSources.
 */
object ChromaKey {

    data class Settings(
        val keyR: Float = 0f, val keyG: Float = 1f, val keyB: Float = 0f,   // green
        val tolerance: Double = 0.35,   // 0..1
        val softness: Double = 0.15,    // 0..1 feather width
        val spillSuppression: Double = 0.5,   // 0..1
        /** -1..1: positive chokes (shrinks) the matte, negative expands it. */
        val edgeShift: Double = 0.0,
        /** 0..1: matte blur radius in texels (GPU only; the per-pixel reference is unblurred). */
        val edgeFeather: Double = 0.0,
        /**
         * Keyer generation: [KEYER_V2] (ChromaKeyer) for every new key, [KEYER_V1] (the hue
         * keyer above) for projects saved before the second keyer existed — their look is kept.
         */
        val keyerVersion: Int = KEYER_V2,
        /** Keyer v2, 0.25..8: hue tolerance (higher keys more off-hue shades of the screen). */
        val strength: Double = 1.0,
        /** Keyer v2, 0..1: tolerance for the screen's shadows (dark pixels may carry less key hue). */
        val shadow: Double = 0.6,
        /** Keyer v2, 0..0.5: key distances below this are fully background. */
        val clipBlack: Double = 0.03,
        /** Keyer v2, 0.05..1: key distances above this are fully foreground. */
        val clipWhite: Double = 0.35,
        /** Keyer v2, -1..1: matte choke in pixels (positive erodes, negative dilates). */
        val choke: Double = 0.0,
        /** Keyer v2, 0..1: spill suppression, luminance preserving. */
        val despill: Double = 0.5,
    )

    /** Key colors with less chroma than this are treated as achromatic (luma keys). */
    private const val ACHROMATIC_KEY = 0.06

    /** The hue-distance keyer of projects saved before ChromaKeyer existed. */
    const val KEYER_V1 = 1

    /** ChromaKeyer (the key-relative chroma-plane keyer). */
    const val KEYER_V2 = 2

    /** A key whose dominant channel barely leads cannot define a spill direction. */
    private const val DOMINANT_KEY_MARGIN = 0.1

    /**
     * Keyed alpha (0 = transparent, 1 = kept) for a pixel. Within tolerance of the key color -> 0,
     * beyond tolerance + softness -> 1, with a smooth ramp between.
     */
    fun alphaFor(r: Float, g: Float, b: Float, settings: Settings): Double {
        val d = colorDistance(r, g, b, settings) - settings.edgeShift
        val hard = settings.tolerance
        val soft = settings.tolerance + settings.softness
        return when {
            d <= hard -> 0.0
            d >= soft -> 1.0
            else -> smoothstep01((d - hard) / (soft - hard).coerceAtLeast(1e-6))
        }
    }

    /**
     * Dissimilarity to the key color: 0 for the key color and its shaded variants, growing with
     * hue difference and with how neutral the pixel is (range about 0..3).
     */
    fun colorDistance(r: Float, g: Float, b: Float, settings: Settings): Double {
        val y = luma(r, g, b)
        val cb = b - y
        val cr = r - y
        val chroma = hypot(cb, cr)
        val (keyY, keyCb, keyCr) = keyPlane(settings)
        val keyChroma = hypot(keyCb, keyCr)
        if (keyChroma < ACHROMATIC_KEY) {
            val span = maxOf(keyY, 1.0 - keyY).coerceAtLeast(1e-3)
            val lumaDistance = abs(y - keyY) / span
            return lumaDistance + minOf(1.0, chroma * 2.0)
        }
        val cosHue = if (chroma > 1e-4) {
            ((cb * keyCb + cr * keyCr) / (chroma * keyChroma)).coerceIn(-1.0, 1.0)
        } else {
            -1.0   // no chroma: treat as the opposite hue
        }
        val hueDistance = sqrt((0.5 - 0.5 * cosHue).coerceAtLeast(0.0))
        val saturation = chroma / (y + 0.1)
        val saturationScore = smoothstep01((saturation - 0.15) / 0.30)
        return hueDistance * 2.0 + (1.0 - saturationScore)
    }

    /**
     * Decode the persisted extras "chromaKey" JSON (the reader RenderScene kept private, moved
     * here so the editor UI reads the SAME values the renderer executes; one decode for both).
     * Fields added later decode to their defaults when absent, so older projects load unchanged.
     */
    fun decode(element: kotlinx.serialization.json.JsonElement?): Settings? {
        val obj = element as? kotlinx.serialization.json.JsonObject ?: return null
        // Every number goes through SettingNumbers: a NaN/Infinity (lenient JSON, hand-edited or
        // imported files) becomes the default, an out-of-range value is clamped — never a GLSL uniform.
        fun d(field: String, fallback: Double, range: ClosedFloatingPointRange<Double> = 0.0..1.0): Double =
            SettingNumbers.field(obj, field, fallback, range)
        fun f(field: String, fallback: Float): Float =
            SettingNumbers.field(obj, field, fallback.toDouble(), 0.0..1.0).toFloat()
        return Settings(
            keyR = f("keyR", 0f), keyG = f("keyG", 1f), keyB = f("keyB", 0f),
            tolerance = d("tolerance", 0.35),
            softness = d("softness", 0.15),
            spillSuppression = d("spillSuppression", 0.5),
            edgeShift = d("edgeShift", 0.0, -1.0..1.0),
            edgeFeather = d("edgeFeather", 0.0),
            // Absent in every project saved before the second keyer: those keep the v1 look.
            keyerVersion = d("keyerVersion", KEYER_V1.toDouble(), 1.0..2.0).toInt(),
            strength = d("strength", 1.0, 0.25..8.0),
            shadow = d("shadow", 0.6),
            clipBlack = d("clipBlack", 0.03, 0.0..0.5),
            clipWhite = d("clipWhite", 0.35, 0.05..1.0),
            choke = d("choke", 0.0, -1.0..1.0),
            despill = d("despill", 0.5),
        )
    }

    /** The key color in the luma/chroma plane (Y, Cb, Cr): the shader's uChromaKeyYCbCr uniform. */
    fun keyPlane(settings: Settings): Triple<Double, Double, Double> {
        val y = luma(settings.keyR, settings.keyG, settings.keyB)
        return Triple(y, settings.keyB - y, settings.keyR - y)
    }

    /** True for black / white / gray keys: they key on luma distance instead of hue. */
    fun isAchromatic(settings: Settings): Boolean {
        val (_, cb, cr) = keyPlane(settings)
        return hypot(cb, cr) < ACHROMATIC_KEY
    }

    /** Spill suppression for the default green key (kept for callers without a key color). */
    fun suppressSpill(r: Float, g: Float, b: Float, strength: Double): Triple<Float, Float, Float> =
        suppressSpill(r, g, b, strength, 0f, 1f, 0f)

    /**
     * The channel spill suppression pulls down: the key's dominant channel (0 r, 1 g, 2 b), or -1
     * when the key has no clear dominant channel (achromatic or near-gray keys) and spill is not
     * suppressed at all. The GL shader receives this index as a uniform (uChromaSpillChannel).
     */
    fun spillChannel(keyR: Float, keyG: Float, keyB: Float): Int {
        val k = floatArrayOf(keyR, keyG, keyB)
        val dominant = (0..2).maxBy { k[it] }
        val others = (0..2).filter { it != dominant }
        val margin = k[dominant] - max(k[others[0]], k[others[1]])
        return if (margin < DOMINANT_KEY_MARGIN) -1 else dominant
    }

    /**
     * Spill suppression: the key's dominant channel is pulled down to the higher of the other two
     * wherever it exceeds it (the classic green despill, generalized to blue and red keys).
     * Keys without a dominant channel have no spill direction and leave the color untouched.
     */
    fun suppressSpill(
        r: Float,
        g: Float,
        b: Float,
        strength: Double,
        keyR: Float,
        keyG: Float,
        keyB: Float,
    ): Triple<Float, Float, Float> {
        val dominant = spillChannel(keyR, keyG, keyB)
        if (strength <= 0.0 || dominant < 0) return Triple(r, g, b)
        val c = floatArrayOf(r, g, b)
        val others = (0..2).filter { it != dominant }
        val excess = c[dominant] - max(c[others[0]], c[others[1]])
        if (excess > 0f) c[dominant] = (c[dominant] - excess * strength.toFloat()).coerceAtLeast(0f)
        return Triple(c[0], c[1], c[2])
    }

}

/**
 * Masks: rectangular and elliptical shapes with feather + invert; keyframe-ready (parameters
 * are plain numbers evaluated over time by KeyframeEvaluator if animated).
 */
object Masks {

    data class Mask(
        val shape: Shape,
        /**
         * Mask-space coordinates (0..1). the mask is evaluated in the LAYER's local space — it follows
         * the clip's transform (position/scale/rotation), matching the editor's mask hint.
         */
        val centerX: Float = 0.5f, val centerY: Float = 0.5f,
        val halfWidth: Float = 0.3f, val halfHeight: Float = 0.3f,
        val feather: Double = 0.05,    // 0..1 edge softness
        val invert: Boolean = false,
    ) {
        enum class Shape { RECTANGLE, ELLIPSE }
    }

    /**
     * Decode the persisted extras "mask" JSON (the reader RenderScene kept private, moved here so
     * the editor UI reads the SAME values the renderer executes; one decode for both).
     */
    fun decode(element: kotlinx.serialization.json.JsonElement?): Mask? {
        val obj = element as? kotlinx.serialization.json.JsonObject ?: return null
        // SettingNumbers: non-finite values become defaults, the rest is clamped to the slider ranges.
        fun d(field: String, fallback: Double, range: ClosedFloatingPointRange<Double> = 0.0..1.0): Double =
            SettingNumbers.field(obj, field, fallback, range)
        val shapeName = (obj["shape"] as? kotlinx.serialization.json.JsonPrimitive)?.content
        val shape = when (shapeName?.uppercase()) {
            "RECTANGLE", "RECT" -> Mask.Shape.RECTANGLE
            "ELLIPSE", "OVAL" -> Mask.Shape.ELLIPSE
            else -> return null
        }
        return Mask(
            shape = shape,
            centerX = d("centerX", 0.5).toFloat(),
            centerY = d("centerY", 0.5).toFloat(),
            halfWidth = d("halfWidth", 0.25).toFloat(),
            halfHeight = d("halfHeight", 0.25).toFloat(),
            feather = d("feather", 0.0),
            invert = d("invert", 0.0) > 0.0,
        )
    }

    /**
     * Mask alpha (1 = visible) for a pixel at layer-local [x],[y] — the CPU twin of the shader's
     * maskAlpha() (same formula, same 0..1 space; the shader evaluates vUV, the layer's own quad
     * coordinates).
     */
    fun alphaAt(mask: Mask, x: Float, y: Float): Double {
        val inside: Double = when (mask.shape) {
            Mask.Shape.RECTANGLE -> {
                val dx = abs(x - mask.centerX) / mask.halfWidth
                val dy = abs(y - mask.centerY) / mask.halfHeight
                // 0 inside, 1 at the edge, >1 outside (Chebyshev-like).
                maxOf(dx, dy).toDouble()
            }
            Mask.Shape.ELLIPSE -> {
                val dx = ((x - mask.centerX) / mask.halfWidth).toDouble()
                val dy = ((y - mask.centerY) / mask.halfHeight).toDouble()
                sqrt(dx * dx + dy * dy)
            }
        }
        val a = when {
            inside <= 1.0 - mask.feather -> 1.0
            inside >= 1.0 + mask.feather -> 0.0
            else -> 1.0 - (inside - (1.0 - mask.feather)) / (2.0 * mask.feather).coerceAtLeast(1e-6)
        }
        return if (mask.invert) 1.0 - a else a
    }
}

// ChromaKey math helpers (file level so the object stays under the function-count gate).
private fun luma(r: Float, g: Float, b: Float): Double = 0.299 * r + 0.587 * g + 0.114 * b

private fun hypot(x: Double, y: Double): Double = sqrt(x * x + y * y)

private fun smoothstep01(t: Double): Double {
    val x = t.coerceIn(0.0, 1.0)
    return x * x * (3.0 - 2.0 * x)
}
