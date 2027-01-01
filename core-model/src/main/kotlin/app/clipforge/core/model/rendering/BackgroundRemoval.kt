package app.clipforge.core.model.rendering

import kotlin.math.max
import kotlin.math.min

/**
 * Background removal: an on-device person/subject matte replaces the clip's backdrop. The
 * settings persist in the clip's extras under [EXTRA_KEY]; the per-pixel matte math lives here
 * so the GL shader (ShaderSources) and the tests share one definition.
 */
object BackgroundRemoval {

    const val EXTRA_KEY = "backgroundRemoval"

    /** What shows through where the matte is transparent. */
    const val REPLACE_TRANSPARENT = "transparent"
    const val REPLACE_COLOR = "color"
    const val REPLACE_BLUR = "blur"

    /** A still image of the project's media sources, placed behind the subject. */
    const val REPLACE_IMAGE = "image"

    val REPLACEMENT_MODES: List<String> = listOf(REPLACE_TRANSPARENT, REPLACE_COLOR, REPLACE_BLUR, REPLACE_IMAGE)

    /** Background image placement: whole image inside the layer, or covering the layer. */
    const val FIT_CONTAIN = "fit"
    const val FIT_COVER = "fill"
    val BACKGROUND_FITS: List<String> = listOf(FIT_CONTAIN, FIT_COVER)

    /** Opaque black as the default color replacement (ARGB). */
    const val DEFAULT_REPLACEMENT_COLOR: Long = 0xFF000000

    /**
     * Segmentation input resolution (the longest side of the picture the model classifies), as a
     * quality/performance choice: LOW = 512, BALANCED = 768, HIGH = 1024 texels. Every side of
     * the model input is at least [Matte.MIN_SIDE] (ML Kit asks for at least 512 x 512): a wide
     * or tall picture is letterboxed into that input and its matte cropped back afterwards.
     * BALANCED is the default every project saved before the setting existed.
     */
    const val MATTE_LOW = "low"
    const val MATTE_BALANCED = "balanced"
    const val MATTE_HIGH = "high"
    val MATTE_RESOLUTIONS: List<String> = listOf(MATTE_LOW, MATTE_BALANCED, MATTE_HIGH)

    /** Longest side (texels) of the [MATTE_RESOLUTIONS] name; unknown names give the default. */
    fun matteMaxSide(resolution: String): Int = when (resolution) {
        MATTE_LOW -> Matte.MIN_SIDE
        MATTE_HIGH -> 1024
        else -> Matte.MAX_SIDE
    }

    /** The persisted resolution name, or the default when absent/unknown. */
    fun matteResolutionOf(name: String?): String =
        if (name != null && name in MATTE_RESOLUTIONS) name else MATTE_BALANCED

    data class Settings(
        /** 0..1 segmentation confidence at which the matte turns opaque. */
        val threshold: Double = 0.5,
        /** 0..1 width of the soft transition around [threshold]. */
        val edgeFeather: Double = 0.2,
        /** -1..1: positive chokes (shrinks) the matte, negative expands it. */
        val edgeShift: Double = 0.0,
        /** 0..1 blend of the previous video frame's matte (temporal stability). */
        val smoothing: Double = 0.5,
        /** Keep the backdrop and remove the subject instead. */
        val invert: Boolean = false,
        /** One of [REPLACEMENT_MODES]. */
        val replacement: String = REPLACE_TRANSPARENT,
        /** ARGB color used when [replacement] is [REPLACE_COLOR]. */
        val replacementColor: Long = DEFAULT_REPLACEMENT_COLOR,
        /** 0..1 backdrop blur amount when [replacement] is [REPLACE_BLUR]. */
        val backgroundBlur: Double = 0.5,
        /** One of [MATTE_RESOLUTIONS]: matte resolution versus inference speed. */
        val matteResolution: String = MATTE_BALANCED,
        /** Media-source id of the background image ([REPLACE_IMAGE]); null = no image yet. */
        val backgroundSourceId: String? = null,
        /** One of [BACKGROUND_FITS]. */
        val backgroundFit: String = FIT_COVER,
        /** -1..1 horizontal / vertical shift of the background image. */
        val backgroundPanX: Double = 0.0,
        val backgroundPanY: Double = 0.0,
        /** 1..4 enlargement of the background image. */
        val backgroundZoom: Double = 1.0,
    )

    /** Uniform index of the replacement mode (the order of [REPLACEMENT_MODES]). */
    fun replacementIndex(settings: Settings): Int =
        REPLACEMENT_MODES.indexOf(settings.replacement).coerceAtLeast(0)

    /**
     * Matte alpha for one confidence value: a smooth step of width [Settings.edgeFeather] around
     * the threshold moved by half the [Settings.edgeShift] (positive = choke: fewer opaque pixels).
     */
    fun alphaFor(confidence: Double, settings: Settings): Double {
        val (low, high) = matteRange(settings)
        val t = ((confidence - low) / (high - low)).coerceIn(0.0, 1.0)
        val a = t * t * (3.0 - 2.0 * t)
        return if (settings.invert) 1.0 - a else a
    }

    /**
     * The smoothstep window (low, high) of the matte: GLSL `smoothstep(low, high, confidence)`
     * gives the same value as [alphaFor] without the invert step. Shared by the renderer, which
     * uploads it as the uCutoutRange uniform, and the tests.
     */
    fun matteRange(settings: Settings): Pair<Double, Double> {
        val center = settings.threshold + settings.edgeShift * 0.5
        val half = max(settings.edgeFeather, 0.02) * 0.5
        return (center - half) to (center + half)
    }

    /** Decode the persisted extras JSON; null when absent or malformed. Unknown fields are ignored. */
    fun decode(element: kotlinx.serialization.json.JsonElement?): Settings? {
        val obj = element as? kotlinx.serialization.json.JsonObject ?: return null
        // SettingNumbers: non-finite values (NaN/Infinity from lenient or hand-edited JSON) become
        // defaults, out-of-range values are clamped — nothing illegal reaches the cutout uniforms.
        fun d(field: String, fallback: Double, range: ClosedFloatingPointRange<Double> = 0.0..1.0): Double =
            SettingNumbers.field(obj, field, fallback, range)
        val replacement = (obj["replacement"] as? kotlinx.serialization.json.JsonPrimitive)
            ?.content?.takeIf { it in REPLACEMENT_MODES } ?: REPLACE_TRANSPARENT
        val invert = (obj["invert"] as? kotlinx.serialization.json.JsonPrimitive)?.content
        // Written as a JSON double (4278190335.0) by the editor encoder.
        val color = (obj["replacementColor"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            ?.let { it.toLongOrNull() ?: it.toDoubleOrNull()?.toLong() }
        return Settings(
            threshold = d("threshold", 0.5),
            edgeFeather = d("edgeFeather", 0.2),
            edgeShift = d("edgeShift", 0.0, -1.0..1.0),
            smoothing = d("smoothing", 0.5),
            invert = invert == "true" || invert == "1.0",
            replacement = replacement,
            replacementColor = SettingNumbers.colorArgb(color, DEFAULT_REPLACEMENT_COLOR),
            backgroundBlur = d("backgroundBlur", 0.5),
            matteResolution = matteResolutionOf(
                (obj["matteResolution"] as? kotlinx.serialization.json.JsonPrimitive)?.content,
            ),
            backgroundSourceId = (obj["backgroundSourceId"] as? kotlinx.serialization.json.JsonPrimitive)
                ?.content?.takeIf { it.isNotBlank() },
            backgroundFit = (obj["backgroundFit"] as? kotlinx.serialization.json.JsonPrimitive)
                ?.content?.takeIf { it in BACKGROUND_FITS } ?: FIT_COVER,
            backgroundPanX = d("backgroundPanX", 0.0, -1.0..1.0),
            backgroundPanY = d("backgroundPanY", 0.0, -1.0..1.0),
            backgroundZoom = d("backgroundZoom", 1.0, 1.0..4.0),
        )
    }

    /**
     * Where a layer point ([u], [v] in 0..1) reads the background image: the image window that
     * fits or covers a layer of [layerAspect] (width / height), enlarged by [zoom] and shifted
     * by the pan. Returns the image (u, v) and whether the point lies inside the image (a
     * fitting image does not fill a layer of another aspect).
     */
    fun backgroundUv(
        u: Double,
        v: Double,
        layerAspect: Double,
        imageAspect: Double,
        fit: String,
        zoom: Double,
        panX: Double,
        panY: Double,
    ): Triple<Double, Double, Boolean> {
        val la = layerAspect.coerceAtLeast(1e-3)
        val ia = imageAspect.coerceAtLeast(1e-3)
        val z = zoom.coerceIn(1.0, 4.0)
        // The image window (in image UV) that has the layer's aspect: largest inside the image
        // for cover, the whole image for fit (then one side reaches beyond it).
        val winH = if (fit == FIT_CONTAIN) max(1.0, ia / la) else min(1.0, ia / la)
        val winW = winH * la / ia
        // The pan is a fraction of the visible (zoomed) window.
        val bu = 0.5 + ((u - 0.5 + panX * 0.5) / z) * winW
        val bv = 0.5 + ((v - 0.5 + panY * 0.5) / z) * winH
        val inside = bu >= 0.0 && bu <= 1.0 && bv >= 0.0 && bv <= 1.0
        return Triple(bu, bv, inside)
    }

    /** Pure matte helpers: resolution, temporal smoothing and byte packing for the mask texture. */
    object Matte {

        /** Longest side of the default (BALANCED) segmentation input; larger has finer edges. */
        const val MAX_SIDE = 768

        /** Shortest side every model input has, whatever the source aspect (letterbox padding). */
        const val MIN_SIDE = 512

        /**
         * The model input of a source of [width] x [height] pixels: the picture, scaled so its
         * longest side is [maxSide], centred inside an input whose sides are never below
         * [MIN_SIDE].
         */
        data class InputSize(val contentW: Int, val contentH: Int, val inputW: Int, val inputH: Int) {
            /** Left / top offset of the picture inside the input, in texels (same on both sides). */
            val padX: Int get() = (inputW - contentW) / 2
            val padY: Int get() = (inputH - contentH) / 2
        }

        /**
         * Aspect-preserving segmentation input for a source of [width] x [height] pixels: the
         * longest side becomes [maxSide], the other side is padded up to [MIN_SIDE].
         */
        fun inputSizeFor(width: Int, height: Int, maxSide: Int = MAX_SIDE): InputSize {
            if (width <= 0 || height <= 0) return InputSize(1, 1, MIN_SIDE, MIN_SIDE)
            val scale = maxSide.toDouble() / max(width, height)
            val w = max(1, (width * scale).toInt())
            val h = max(1, (height * scale).toInt())
            return InputSize(w, h, max(w, MIN_SIDE), max(h, MIN_SIDE))
        }

        /**
         * Aspect-preserving matte size (the picture part of [inputSizeFor]) for a source of
         * [width] x [height] pixels.
         */
        fun sizeFor(width: Int, height: Int, maxSide: Int = MAX_SIDE): Pair<Int, Int> =
            inputSizeFor(width, height, maxSide).let { it.contentW to it.contentH }

        /**
         * The picture part of a letterboxed [mask] ([size] entries per row, top-down): the padding
         * columns and rows are dropped. A mask of another size is returned unchanged.
         */
        fun cropContent(mask: FloatArray, size: InputSize): FloatArray {
            if (mask.size != size.inputW * size.inputH) return mask
            val out = FloatArray(size.contentW * size.contentH)
            for (y in 0 until size.contentH) {
                val from = (size.padY + y) * size.inputW + size.padX
                System.arraycopy(mask, from, out, y * size.contentW, size.contentW)
            }
            return out
        }

        /**
         * Temporal blend of a new segmentation over the previous matte. [amount] 0 keeps the new
         * frame only, 1 keeps the previous one. A missing or differently sized previous matte
         * (first frame, source change) returns [next] unchanged.
         */
        fun smooth(previous: FloatArray?, next: FloatArray, amount: Double): FloatArray {
            if (previous == null || previous.size != next.size) return next
            val keep = amount.coerceIn(0.0, 0.9).toFloat()
            if (keep <= 0f) return next
            val out = FloatArray(next.size)
            for (i in next.indices) out[i] = next[i] + (previous[i] - next[i]) * keep
            return out
        }

        /** Confidence values packed for a single-channel 8-bit texture (row-major). */
        fun toBytes(confidence: FloatArray): ByteArray = ByteArray(confidence.size) { i ->
            (confidence[i].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte()
        }

        /**
         * Sample a row-major [width] x [height] matte bilinearly at normalized (u, v).
         * Used by the CPU reference; the GPU relies on hardware linear filtering.
         */
        fun bilinear(mask: FloatArray, width: Int, height: Int, u: Float, v: Float): Float {
            if (mask.isEmpty() || width <= 0 || height <= 0) return 0f
            val x = (u.coerceIn(0f, 1f) * (width - 1)).toDouble()
            val y = (v.coerceIn(0f, 1f) * (height - 1)).toDouble()
            val x0 = x.toInt(); val y0 = y.toInt()
            val x1 = minOf(x0 + 1, width - 1); val y1 = minOf(y0 + 1, height - 1)
            val fx = (x - x0).toFloat(); val fy = (y - y0).toFloat()
            val top = mask[y0 * width + x0] * (1 - fx) + mask[y0 * width + x1] * fx
            val bottom = mask[y1 * width + x0] * (1 - fx) + mask[y1 * width + x1] * fx
            return top * (1 - fy) + bottom * fy
        }
    }
}
