package app.clipforge.core.model.rendering

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Chroma keyer, version 2. A pixel is background when its colour lies on the key's "axis": it
 * carries enough of the sampled key hue (the chroma projected on the key direction), does not
 * stray far from that hue (the chroma across it) and keeps the key's dominant channel on top.
 * Distances are measured in units of the key's own chroma, so the same settings work for a
 * saturated or a pale screen; shadows of the screen keep the hue with less chroma, which the
 * shadow tolerance credits. Every function is mirrored formula-for-formula by the GLSL of
 * ChromaKeyPass (media) — preview and export run that shader; this object is the CPU reference.
 *
 * Version 1 ([ChromaKey.alphaFor], a hue-distance keyer) stays for projects saved before this
 * keyer existed: [ChromaKey.Settings.keyerVersion] is 1 for them and 2 for every new key.
 */
object ChromaKeyer {

    /** Key-hue amount a background pixel must carry, as a fraction of the key's chroma. */
    const val AMOUNT_MIN = 0.5

    /** How much a dark pixel's key-hue amount counts (the screen's shadows stay keyed). */
    const val SHADOW_BOOST = 2.0

    /** How far below the others the key's dominant channel may fall before a pixel is kept. */
    const val GUARD = 0.05

    /** A pixel with less matte than this takes no decontamination (nothing to recover). */
    private const val DECONTAMINATE_MIN = 0.05

    /** BT.709 luma weights, in channel order (r, g, b). */
    private val LUMA = doubleArrayOf(0.2126, 0.7152, 0.0722)

    /** Key colours with less chroma than this are treated as achromatic (luma keys). */
    private const val ACHROMATIC_KEY = 0.06

    /** The sampled key reduced to what the per-pixel math needs (the shader's uniforms). */
    class Key(
        /** Unit direction of the key chroma in the (Cb, Cr) plane; both 0 for a luma key. */
        val dirX: Double,
        val dirY: Double,
        /** Length of the key chroma (0 for a luma key). */
        val chroma: Double,
        val y: Double,
        /** Luma span a luma key measures against. */
        val span: Double,
        /** The key's dominant channel (0 r, 1 g, 2 b), or -1 for a luma key. */
        val dominant: Int,
    )

    fun keyOf(settings: ChromaKey.Settings): Key {
        val y = luma(settings.keyR, settings.keyG, settings.keyB)
        val cb = settings.keyB - y
        val cr = settings.keyR - y
        val chroma = sqrt(cb * cb + cr * cr)
        if (chroma < ACHROMATIC_KEY) return Key(0.0, 0.0, chroma, y, max(y, 1.0 - y).coerceAtLeast(1e-3), -1)
        val c = doubleArrayOf(settings.keyR.toDouble(), settings.keyG.toDouble(), settings.keyB.toDouble())
        return Key(cb / chroma, cr / chroma, chroma, y, 1.0, (0..2).maxBy { c[it] })
    }

    /** Matte of a pixel (0 = background, 1 = foreground) under [settings]. */
    fun alphaFor(r: Float, g: Float, b: Float, settings: ChromaKey.Settings): Double =
        alphaFor(keyOf(settings), r, g, b, settings)

    fun alphaFor(k: Key, r: Float, g: Float, b: Float, settings: ChromaKey.Settings): Double {
        val d = distance(k, r, g, b, settings)
        var a = smoothstep(settings.clipBlack, settings.clipWhite, d)
        if (k.dominant >= 0) {
            // Guard: the key's dominant channel must lead the pixel too. Blue sits close to a
            // green key in the chroma plane but is led by blue — it never keys against green.
            val c = doubleArrayOf(r.toDouble(), g.toDouble(), b.toDouble())
            val others = (0..2).filter { it != k.dominant }
            val excess = c[k.dominant] - max(c[others[0]], c[others[1]])
            a = max(a, 1.0 - smoothstep(-GUARD, 0.0, excess))
        }
        return a
    }

    /**
     * Distance of a pixel from the key, in key-chroma units (below the clip black = background).
     * Luma keys (black / white / gray screens) measure the luma distance instead.
     */
    fun distance(k: Key, r: Float, g: Float, b: Float, settings: ChromaKey.Settings): Double {
        val y = luma(r, g, b)
        val cb = b - y
        val cr = r - y
        if (k.dominant < 0) return abs(y - k.y) / k.span + minOf(1.0, sqrt(cb * cb + cr * cr) * 2.0)
        val u = cb * k.dirX + cr * k.dirY
        val v = sqrt(max(0.0, cb * cb + cr * cr - u * u))
        // A shadow of the screen keeps the hue with less chroma: the darker the pixel, the more
        // its key-hue amount counts. Black has no key hue at all and stays foreground.
        val bright = (y / k.y).coerceIn(0.0, 1.0)
        val boosted = u * (1.0 + settings.shadow * SHADOW_BOOST * (1.0 - bright))
        val gap = max(0.0, AMOUNT_MIN * k.chroma - boosted)
        val across = v / settings.strength.coerceAtLeast(0.25)
        return sqrt(gap * gap + across * across) / k.chroma
    }

    /**
     * The foreground colour of a pixel with matte [alpha]: the backdrop's share of an edge pixel
     * is removed (decontamination), then the key's spill is suppressed with its luminance kept —
     * in proportion to how much the pixel is on the key hue and how close it is to the matte edge.
     * Luma keys skip the despill (no colour to spill).
     */
    fun refineColour(
        k: Key,
        r: Float,
        g: Float,
        b: Float,
        alpha: Double,
        settings: ChromaKey.Settings,
    ): Triple<Float, Float, Float> {
        val a = alpha.coerceIn(0.0, 1.0)
        var c = doubleArrayOf(r.toDouble(), g.toDouble(), b.toDouble())
        if (a >= DECONTAMINATE_MIN) {
            // The backdrop behind an edge pixel: the key, dimmed to the pixel's own brightness.
            val scale = (luma(r, g, b) / k.y).coerceIn(0.0, 1.0)
            for (i in 0..2) {
                val backdrop = keyChannel(settings, i) * scale
                c[i] = ((c[i] - backdrop * (1.0 - a)) / a).coerceIn(0.0, 1.0)
            }
        }
        if (k.dominant < 0 || settings.despill <= 0.0) return Triple(c[0].toFloat(), c[1].toFloat(), c[2].toFloat())
        val weight = spillWeight(k, c, a, settings)
        val others = (0..2).filter { it != k.dominant }
        val excess = c[k.dominant] - max(c[others[0]], c[others[1]])
        if (excess <= 0.0 || weight <= 0.0) return Triple(c[0].toFloat(), c[1].toFloat(), c[2].toFloat())
        val cut = excess * weight
        c[k.dominant] -= cut
        // The luma the cut removed returns to the other two channels, following their present
        // balance (or their luma weights when both are dark) so the total luma stays the same.
        val lost = LUMA[k.dominant] * cut
        val weights = others.map { max(c[it], LUMA[it]) }
        val scale = lost / (LUMA[others[0]] * weights[0] + LUMA[others[1]] * weights[1]).coerceAtLeast(1e-6)
        for (i in others.indices) c[others[i]] = (c[others[i]] + scale * weights[i]).coerceIn(0.0, 1.0)
        return Triple(c[0].toFloat(), c[1].toFloat(), c[2].toFloat())
    }

    /** How much of the key hue a colour in [c] carries along the key direction, in key-chroma units. */
    private fun spillWeight(k: Key, c: DoubleArray, alpha: Double, settings: ChromaKey.Settings): Double {
        val y = LUMA[0] * c[0] + LUMA[1] * c[1] + LUMA[2] * c[2]
        val cb = c[2] - y
        val cr = c[0] - y
        val along = cb * k.dirX + cr * k.dirY
        val u = along / k.chroma
        val v = sqrt(max(0.0, cb * cb + cr * cr - along * along)) / k.chroma
        val onHue = (1.0 - smoothstep(0.0, 0.5, v)) * smoothstep(0.0, 0.1, u)
        return settings.despill * onHue * (0.4 + 0.6 * (1.0 - alpha))
    }

    private fun keyChannel(settings: ChromaKey.Settings, index: Int): Double = when (index) {
        0 -> settings.keyR.toDouble()
        1 -> settings.keyG.toDouble()
        else -> settings.keyB.toDouble()
    }

    private fun luma(r: Float, g: Float, b: Float): Double = LUMA[0] * r + LUMA[1] * g + LUMA[2] * b

    private fun smoothstep(edge0: Double, edge1: Double, x: Double): Double {
        val t = ((x - edge0) / (edge1 - edge0).coerceAtLeast(1e-6)).coerceIn(0.0, 1.0)
        return t * t * (3.0 - 2.0 * t)
    }
}
