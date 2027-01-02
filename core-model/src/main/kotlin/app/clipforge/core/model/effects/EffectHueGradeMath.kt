package app.clipforge.core.model.effects

/**
 * CPU twins of the HUE-selective color effects (selective color, HSL channels, color isolation,
 * color replace): formula for formula the GLSL in app.clipforge.media.effects.EffectColorGradeShaders.
 * The HSV / hue primitives come from [EffectColorGradeMath].
 */
object EffectHueGradeMath {

    private fun hueWeight(h: Float, hue: Double, range: Double): Float {
        val r = maxOf(range, 0.01).toFloat()
        return 1f - ColorSpaces.smoothstep(r * 0.5f, r, ColorSpaces.hueDistance(h, hue.toFloat()))
    }

    fun selectiveColor(
        c: FloatArray,
        k: Double,
        hue: Double,
        range: Double,
        saturation: Double,
        lightness: Double,
    ): FloatArray {
        val hsv = ColorSpaces.hsv(c)
        val w = hueWeight(hsv[0], hue, range)
        hsv[1] = EffectColorGradeMath.clamp01(hsv[1] * (1f + saturation.toFloat() * w))
        hsv[2] = EffectColorGradeMath.clamp01(hsv[2] + lightness.toFloat() * w * 0.25f)
        return EffectColorGradeMath.blend(c, ColorSpaces.rgb(hsv), k.toFloat())
    }

    private fun window(h: Float, center: Float): Float = maxOf(0f, 1f - ColorSpaces.hueDistance(h, center) * 6f)

    fun hslChannels(
        c: FloatArray,
        k: Double,
        reds: Double, yellows: Double, greens: Double,
        cyans: Double, blues: Double, magentas: Double,
    ): FloatArray {
        val hsv = ColorSpaces.hsv(c)
        val h = hsv[0]
        val shift = reds.toFloat() * window(h, 0f) +
            yellows.toFloat() * window(h, 1f / 6f) +
            greens.toFloat() * window(h, 2f / 6f) +
            cyans.toFloat() * window(h, 0.5f) +
            blues.toFloat() * window(h, 4f / 6f) +
            magentas.toFloat() * window(h, 5f / 6f)
        hsv[1] = EffectColorGradeMath.clamp01(hsv[1] * (1f + shift * k.toFloat()))
        return ColorSpaces.rgb(hsv)
    }

    fun colorIsolation(c: FloatArray, k: Double, hue: Double, range: Double): FloatArray {
        val hsv = ColorSpaces.hsv(c)
        val w = hueWeight(hsv[0], hue, range)
        val keep = (1f - k.toFloat()) + k.toFloat() * w
        hsv[1] = EffectColorGradeMath.clamp01(hsv[1] * keep)
        return ColorSpaces.rgb(hsv)
    }

    fun colorReplace(c: FloatArray, k: Double, hue: Double, targetHue: Double, range: Double): FloatArray {
        val hsv = ColorSpaces.hsv(c)
        val w = hueWeight(hsv[0], hue, range) * k.toFloat()
        hsv[0] = ColorSpaces.fract(hsv[0] + (targetHue.toFloat() - hsv[0]) * w)
        return ColorSpaces.rgb(hsv)
    }

}
