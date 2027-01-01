package app.clipforge.media.effects

/**
 * GLSL bodies of the distortion effects: each resamples the source at displaced coordinates and
 * blends the result in with the intensity (0 = untouched picture).
 */
// One function per effect by design (ARCH-22): the object is a registry, not a god object.
@Suppress("TooManyFunctions")
internal object EffectDistortShaders {

    val bodies: Map<String, (EffectShaderCatalog.EffectGlsl) -> String> = mapOf(
        "effect.distort.lens" to ::lens,
        "effect.distort.barrel" to ::barrel,
        "effect.distort.pincushion" to ::pincushion,
        "effect.distort.stretch" to ::stretch,
        "effect.distort.squeeze" to ::squeeze,
        "effect.distort.ripple" to ::ripple,
        "effect.distort.liquid" to ::liquid,
        "effect.distort.heat" to ::heat,
        "effect.distort.turbulence" to ::turbulence,
        "effect.distort.wave" to ::wave,
        "effect.distort.prism" to ::prism,
        "effect.distort.optical" to ::optical,
        "effect.distort.rolling" to ::rolling,
    )

    /** Signed lens: the sign of the intensity picks barrel (< 0) or pincushion (> 0). */
    private fun lens(g: EffectShaderCatalog.EffectGlsl): String =
        radialRemap(g.u, "-1.0", "1.0", "0.35 * k")

    private fun barrel(g: EffectShaderCatalog.EffectGlsl): String =
        radialRemap(g.u, "0.0", "1.0", "-0.35 * abs(k)")

    private fun pincushion(g: EffectShaderCatalog.EffectGlsl): String =
        radialRemap(g.u, "0.0", "1.0", "0.35 * abs(k)")

    private fun stretch(g: EffectShaderCatalog.EffectGlsl): String =
        resample(g.u, "sv.x = 0.5 + (vUV.x - 0.5) / (1.0 + 0.5 * k);")

    private fun squeeze(g: EffectShaderCatalog.EffectGlsl): String =
        resample(g.u, "sv.x = 0.5 + (vUV.x - 0.5) * (1.0 + 0.5 * k);")

    private fun ripple(g: EffectShaderCatalog.EffectGlsl): String = resample(
        g.u,
        """
        vec2 p = (vUV - 0.5) * 2.0;
        vec2 dir = normalize(p + vec2(0.00001));
        sv += dir * sin(length(p) * 20.0 - uClipTime * 6.0) * 0.02 * k;
        """,
    )

    private fun liquid(g: EffectShaderCatalog.EffectGlsl): String = resample(
        g.u,
        """
        float nx = epFbm(vUV * 4.0 + vec2(0.0, uClipTime * 0.3));
        float ny = epFbm(vUV * 4.0 + vec2(5.2, -uClipTime * 0.25));
        sv += (vec2(nx, ny) - 0.5) * 0.08 * k;
        """,
    )

    private fun heat(g: EffectShaderCatalog.EffectGlsl): String = resample(
        g.u,
        """
        float n = epNoise(vec2(vUV.x * 20.0, vUV.y * 12.0 - uClipTime * 2.5));
        sv.y += (n - 0.5) * 0.012 * k;
        """,
    )

    /** Two noise octaves; each octave feeds both axes through a second, offset noise tap. */
    private fun turbulence(g: EffectShaderCatalog.EffectGlsl): String = resample(
        g.u,
        """
        float t = uClipTime * 0.8;
        vec2 n1 = vec2(epNoise(vUV * 6.0 + vec2(t)), epNoise(vUV * 6.0 - vec2(t) + 3.1));
        vec2 n2 = vec2(epNoise(vUV * 13.0 - vec2(t * 1.3)), epNoise(vUV * 13.0 + vec2(t * 1.3) + 7.7));
        sv += (n1 - 0.5) * 0.06 * k + (n2 - 0.5) * 0.06 * k;
        """,
    )

    private fun wave(g: EffectShaderCatalog.EffectGlsl): String = resample(
        g.u,
        """
        sv.y += sin(vUV.x * 20.0 + uClipTime * 3.0) * 0.04 * k
            + sin(vUV.y * 9.0 - uClipTime * 2.0) * 0.02 * k;
        """,
    )

    /** Red and blue are sampled either side of the pixel along a 30-degree direction. */
    private fun prism(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            vec2 dir = vec2(0.8660254, 0.5) * (0.012 * k);
            vec3 rS = texture(uTexture, epCropUv(clamp(vUV - dir, 0.0, 1.0))).rgb;
            vec3 gS = texture(uTexture, epCropUv(vUV)).rgb;
            vec3 bS = texture(uTexture, epCropUv(clamp(vUV + dir, 0.0, 1.0))).rgb;
            color = vec3(rS.r, gS.g, bS.b);
        }
        """,
    )

    /** Barrel curl plus red pushed outward and blue inward along the radius. */
    private fun optical(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            vec2 p = (vUV - 0.5) * 2.0;
            vec2 base = clamp(0.5 + p * (1.0 - 0.15 * k * dot(p, p)) * 0.5, 0.0, 1.0);
            vec2 off = p * (0.004 * k);
            vec3 rS = texture(uTexture, epCropUv(clamp(base + off, 0.0, 1.0))).rgb;
            vec3 gS = texture(uTexture, epCropUv(base)).rgb;
            vec3 bS = texture(uTexture, epCropUv(clamp(base - off, 0.0, 1.0))).rgb;
            color = mix(color, vec3(rS.r, gS.g, bS.b), min(1.0, k * 3.0));
        }
        """,
    )

    private fun rolling(g: EffectShaderCatalog.EffectGlsl): String = resample(
        g.u,
        """
        sv.x += sin(vUV.y * 6.0 + uClipTime * 8.0) * 0.01 * k;
        sv.y += sin(vUV.x * 3.0 + uClipTime * 5.0) * 0.004 * k;
        """,
    )

    /** Radial remap: samples the source at `p * (1 + <bend> * |p|^2)` around the layer center. */
    private fun radialRemap(u: String, lo: String, hi: String, bend: String): String = glslBlock(
        """
        float k = clamp($u, $lo, $hi);
        if (abs(k) > 0.001) {
            vec2 p = (vUV - 0.5) * 2.0;
            vec2 sv = clamp(0.5 + p * (1.0 + $bend * dot(p, p)) * 0.5, 0.0, 1.0);
            color = mix(color, texture(uTexture, epCropUv(sv)).rgb, min(1.0, abs(k) * 3.0));
        }
        """,
    )

    /** Starts from `sv = vUV`, applies [displacement] statements and resamples through epCropUv. */
    private fun resample(u: String, displacement: String): String = glslBlock(
        """
        float k = clamp($u, 0.0, 1.0);
        if (k > 0.001) {
            vec2 sv = vUV;
            ${displacement.trimIndent().prependIndent("            ")}
            color = mix(color, texture(uTexture, epCropUv(clamp(sv, 0.0, 1.0))).rgb, min(1.0, k * 3.0));
        }
        """,
    )
}
