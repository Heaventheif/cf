package app.clipforge.media.effects

/**
 * GLSL bodies of the multi-parameter color effects (levels, curves, white balance, color
 * balance, split toning, selective color, HSL channels, color isolation, color replace).
 * Every body mirrors its CPU twin in app.clipforge.core.model.effects.EffectColorGradeMath
 * formula for formula: the intensity [EffectShaderCatalog.EffectGlsl.u] blends the result into
 * the picture (0 = untouched) and the extra parameters arrive through [EffectShaderCatalog.EffectGlsl.p].
 */
// One function per effect by design (ARCH-22): the object is a registry, not a god object.
@Suppress("TooManyFunctions")
internal object EffectColorGradeShaders {

    /** Body generators by type id. */
    val bodies: Map<String, (EffectShaderCatalog.EffectGlsl) -> String> = mapOf(
        "effect.levels" to ::levels,
        "effect.curves.master" to ::curvesMaster,
        "effect.curves.rgb" to ::curvesRgb,
        "effect.whitebalance" to ::whiteBalance,
        "effect.colorbalance" to ::colorBalance,
        "effect.splittone" to ::splitTone,
        "effect.selectivecolor" to ::selectiveColor,
        "effect.hsl" to ::hslChannels,
        "effect.colorisolation" to ::colorIsolation,
        "effect.colorreplace" to ::colorReplace,
    )

    /** `color = mix(color, graded, k)` with the validated intensity. */
    private fun blend(g: EffectShaderCatalog.EffectGlsl, graded: String): String = glslBlock(
        """
            float k = clamp(${g.u}, 0.0, 1.0);
            vec3 graded = $graded;
            color = mix(color, graded, k);
        """,
    )

    private fun levels(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
            float k = clamp(${g.u}, 0.0, 1.0);
            float black = clamp(${g.p("black")}, 0.0, 0.5);
            float white = max(clamp(${g.p("white")}, 0.5, 1.0), black + 0.01);
            float gamma = max(${g.p("gamma")}, 0.05);
            vec3 graded = pow(clamp((color - black) / (white - black), 0.0, 1.0), vec3(1.0 / gamma));
            color = mix(color, graded, k);
        """,
    )

    private fun curvesMaster(g: EffectShaderCatalog.EffectGlsl): String {
        val gamma = "max(${g.p("gamma")}, 0.05)"
        return blend(
            g,
            """
            clamp(
                pow(clamp(color + ${g.p("lift")} * 0.5 * (1.0 - color), 0.0, 1.0), vec3(1.0 / $gamma))
                    * (1.0 + ${g.p("gain")} * 0.5),
                0.0, 1.0)
            """,
        )
    }

    private fun curvesRgb(g: EffectShaderCatalog.EffectGlsl): String = blend(
        g,
        """
            clamp(vec3(
                clamp(color.r + ${g.p("liftR")} * 0.5 * (1.0 - color.r), 0.0, 1.0) * (1.0 + ${g.p("gainR")} * 0.5),
                clamp(color.g + ${g.p("liftG")} * 0.5 * (1.0 - color.g), 0.0, 1.0) * (1.0 + ${g.p("gainG")} * 0.5),
                clamp(color.b + ${g.p("liftB")} * 0.5 * (1.0 - color.b), 0.0, 1.0) * (1.0 + ${g.p("gainB")} * 0.5)),
            0.0, 1.0)
        """,
    )

    private fun whiteBalance(g: EffectShaderCatalog.EffectGlsl): String = blend(
        g,
        """
            clamp(color * vec3(1.0 + ${g.p("temperature")} * 0.25,
                              1.0 + ${g.p("tint")} * 0.1,
                              1.0 - ${g.p("temperature")} * 0.25), 0.0, 1.0)
        """,
    )

    private fun colorBalance(g: EffectShaderCatalog.EffectGlsl): String = blend(
        g,
        "clamp(color + vec3(${g.p("red")}, ${g.p("green")}, ${g.p("blue")}) * 0.2, 0.0, 1.0)",
    )

    private fun splitTone(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
            float k = clamp(${g.u}, 0.0, 1.0);
            float l = epLuma(color);
            // Balance slides the shadow / highlight split point.
            float w = smoothstep(0.15 + ${g.p("balance")} * 0.2, 0.85 + ${g.p("balance")} * 0.2, l);
            vec3 shadowTint = epRgb(vec3(${g.p("shadowHue")}, 1.0, 1.0));
            vec3 highlightTint = epRgb(vec3(${g.p("highlightHue")}, 1.0, 1.0));
            vec3 graded = clamp(color + shadowTint * 0.15 * (1.0 - w) + highlightTint * 0.15 * w, 0.0, 1.0);
            color = mix(color, graded, k);
        """,
    )

    private fun selectiveColor(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
            float k = clamp(${g.u}, 0.0, 1.0);
            vec3 hsv = epHsv(color);
            float range = max(${g.p("range")}, 0.01);
            float d = epHueDist(hsv.x, ${g.p("hue")});
            float w = 1.0 - smoothstep(range * 0.5, range, d);
            hsv.y = clamp(hsv.y * (1.0 + ${g.p("saturation")} * w), 0.0, 1.0);
            hsv.z = clamp(hsv.z + ${g.p("lightness")} * w * 0.25, 0.0, 1.0);
            color = mix(color, epRgb(hsv), k);
        """,
    )

    private fun hslChannels(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
            float k = clamp(${g.u}, 0.0, 1.0);
            vec3 hsv = epHsv(color);
            float shift = ${g.p("reds")} * hueWindow(hsv.x, 0.0)
                        + ${g.p("yellows")} * hueWindow(hsv.x, 0.16667)
                        + ${g.p("greens")} * hueWindow(hsv.x, 0.33333)
                        + ${g.p("cyans")} * hueWindow(hsv.x, 0.5)
                        + ${g.p("blues")} * hueWindow(hsv.x, 0.66667)
                        + ${g.p("magentas")} * hueWindow(hsv.x, 0.83333);
            hsv.y = clamp(hsv.y * (1.0 + shift * k), 0.0, 1.0);
            color = epRgb(hsv);
        """,
    )

    private fun colorIsolation(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
            float k = clamp(${g.u}, 0.0, 1.0);
            vec3 hsv = epHsv(color);
            float range = max(${g.p("range")}, 0.01);
            float d = epHueDist(hsv.x, ${g.p("hue")});
            float w = 1.0 - smoothstep(range * 0.5, range, d);
            hsv.y = hsv.y * mix(1.0 - k, 1.0, w);
            color = epRgb(hsv);
        """,
    )

    private fun colorReplace(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
            float k = clamp(${g.u}, 0.0, 1.0);
            vec3 hsv = epHsv(color);
            float range = max(${g.p("range")}, 0.01);
            float d = epHueDist(hsv.x, ${g.p("hue")});
            float w = (1.0 - smoothstep(range * 0.5, range, d)) * k;
            hsv.x = fract(mix(hsv.x, ${g.p("targetHue")}, w));
            color = epRgb(hsv);
        """,
    )
}
