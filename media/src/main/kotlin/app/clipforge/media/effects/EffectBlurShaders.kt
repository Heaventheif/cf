package app.clipforge.media.effects

/**
 * GLSL bodies of the blur family. Every kernel samples its taps through the catalog's epSample
 * helper (kept inside the crop window) and blends the result in with the intensity, so 0 is the
 * untouched picture. The texel radius of every kernel scales with `2 + 24 * k`.
 */
// One function per effect by design (ARCH-22): the object is a registry, not a god object.
@Suppress("TooManyFunctions")
internal object EffectBlurShaders {

    val bodies: Map<String, (EffectShaderCatalog.EffectGlsl) -> String> = mapOf(
        "effect.blur.gaussian" to ::gaussian,
        "effect.blur.box" to ::box,
        "effect.blur.radial" to ::radial,
        "effect.blur.zoom" to ::zoom,
        "effect.blur.lens" to ::lens,
        "effect.blur.bokeh" to ::bokeh,
        "effect.blur.surface" to ::surface,
        "effect.blur.edgepreserve" to ::edgePreserve,
        "effect.blur.variable" to ::variable,
        "effect.blur.depth" to ::depth,
        "effect.blur.motion" to ::motion,
        "effect.blur.directional" to ::directional,
    )

    /** 3x3 Gaussian (1 2 1 / 2 4 2 / 1 2 1) with taps spaced `r` texels; the pixel is the center. */
    private fun gaussian(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float r = 2.0 + 24.0 * k;
        if (k > 0.001) {
            vec3 blurred = color * 4.0
                + (epSample(uv, vec2(r, 0.0)) + epSample(uv, vec2(-r, 0.0))
                    + epSample(uv, vec2(0.0, r)) + epSample(uv, vec2(0.0, -r))) * 2.0
                + epSample(uv, vec2(r, r)) + epSample(uv, vec2(-r, r))
                + epSample(uv, vec2(r, -r)) + epSample(uv, vec2(-r, -r));
            color = mix(color, blurred / 16.0, min(1.0, k * 3.0));
        }
        """,
    )

    /** 5x5 box, taps spaced `r * 0.6` texels. */
    private fun box(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float r = 2.0 + 24.0 * k;
        if (k > 0.001) {
            float sp = r * 0.6;
            vec3 acc = vec3(0.0);
            for (int i = 0; i < 5; i++) {
                for (int j = 0; j < 5; j++) {
                    acc += epSample(uv, (vec2(float(i), float(j)) - 2.0) * sp);
                }
            }
            color = mix(color, acc / 25.0, min(1.0, k * 2.0));
        }
        """,
    )

    /** 12 taps along the center -> pixel direction, spanning +-`r` texels. */
    private fun radial(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float r = 2.0 + 24.0 * k;
        if (k > 0.001) {
            // The direction is taken in texel space so the kernel stays round on any aspect ratio.
            vec2 dir = (vUV - 0.5) * uCrop.zw / uTexelStep;
            float len = length(dir);
            vec2 nd = dir / max(len, 0.0001);
            vec3 acc = vec3(0.0);
            for (int i = 0; i < 12; i++) {
                float t = (float(i) / 11.0) * 2.0 - 1.0;
                acc += epSample(uv, nd * (t * r));
            }
            color = mix(color, acc / 12.0, min(1.0, k * 2.0));
        }
        """,
    )

    /** 12 taps from the center through the pixel: the sample walks outward with `s` up to 0.35 * k. */
    private fun zoom(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float r = 2.0 + 24.0 * k;
        if (k > 0.001) {
            vec3 acc = vec3(0.0);
            for (int i = 0; i < 12; i++) {
                float s = (float(i) / 11.0) * 0.35 * k;
                vec2 sv = clamp(vUV + (vUV - 0.5) * s, 0.0, 1.0);
                acc += texture(uTexture, epCropUv(sv)).rgb;
            }
            color = mix(color, acc / 12.0, min(1.0, k * 3.0));
        }
        """,
    )

    /** Disc blur: 16 taps on a ring of radius `r` plus the center, softer towards the rim. */
    private fun lens(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float r = 2.0 + 24.0 * k;
        if (k > 0.001) {
            vec3 acc = color;
            float wsum = 1.0;
            for (int i = 0; i < 16; i++) {
                float a = 6.2831853 * float(i) / 16.0;
                // Ring taps sit at t == r, so the weight 1 - 0.5 * t / r is a constant 0.5.
                acc += epSample(uv, vec2(cos(a), sin(a)) * r) * 0.5;
                wsum += 0.5;
            }
            color = mix(color, acc / wsum, min(1.0, k * 2.0));
        }
        """,
    )

    /** Bokeh: two rings weighted by luma squared, so bright taps spread over the dark ones. */
    private fun bokeh(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float r = 2.0 + 24.0 * k;
        if (k > 0.001) {
            vec3 acc = vec3(0.0);
            float wsum = 0.0;
            for (int i = 0; i < 16; i++) {
                // Odd taps ride the inner ring, turned by half a step from the outer one.
                float inner = mod(float(i), 2.0);
                float rad = mix(r, r * 0.55, inner);
                float a = 6.2831853 * (float(i) + inner * 0.5) / 16.0;
                vec3 s = epSample(uv, vec2(cos(a), sin(a)) * rad);
                float w = 0.02 + epLuma(s) * epLuma(s);
                acc += s * w;
                wsum += w;
            }
            float wc = 0.02 + epLuma(color) * epLuma(color);
            acc += color * wc;
            wsum += wc;
            color = mix(color, acc / wsum, min(1.0, k * 2.0));
        }
        """,
    )

    /** Bilateral (surface) blur: 12 disc taps at `r * 0.5`, taps far from the center luma count less. */
    private fun surface(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float r = 2.0 + 24.0 * k;
        if (k > 0.001) {
            vec3 acc = color;
            float wsum = 1.0;
            for (int i = 0; i < 12; i++) {
                float a = 6.2831853 * float(i) / 12.0;
                vec3 s = epSample(uv, vec2(cos(a), sin(a)) * (r * 0.5));
                float dl = epLuma(s) - epLuma(color);
                float w = exp(-(dl * dl) / (0.01 + 0.05 * k));
                acc += s * w;
                wsum += w;
            }
            color = mix(color, acc / wsum, min(1.0, k * 2.0));
        }
        """,
    )

    /** Stronger bilateral blur: 16 disc taps at `r`, a tight luma gate keeps the edges. */
    private fun edgePreserve(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float r = 2.0 + 24.0 * k;
        if (k > 0.001) {
            vec3 acc = color;
            float wsum = 1.0;
            for (int i = 0; i < 16; i++) {
                float a = 6.2831853 * float(i) / 16.0;
                vec3 s = epSample(uv, vec2(cos(a), sin(a)) * r);
                float dl = epLuma(s) - epLuma(color);
                float w = exp(-(dl * 5.0) * (dl * 5.0));
                acc += s * w;
                wsum += w;
            }
            color = mix(color, acc / wsum, min(1.0, k * 2.0));
        }
        """,
    )

    /** Per-pixel radius `r * vUV.y`: sharp along the top edge, fully blurred along the bottom. */
    private fun variable(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float r = 2.0 + 24.0 * k;
        if (k > 0.001) {
            vec3 acc = vec3(0.0);
            for (int i = 0; i < 8; i++) {
                float a = 6.2831853 * float(i) / 8.0;
                acc += epSample(uv, vec2(cos(a), sin(a)) * (r * vUV.y));
            }
            color = mix(color, acc / 8.0, min(1.0, k * 2.0));
        }
        """,
    )

    /** Sharp inside a central ellipse; the blur radius grows towards the corners. */
    private fun depth(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float r = 2.0 + 24.0 * k;
        if (k > 0.001) {
            float f = smoothstep(0.25, 0.7, length((vUV - 0.5) * 2.0));
            vec3 acc = vec3(0.0);
            for (int i = 0; i < 12; i++) {
                float a = 6.2831853 * float(i) / 12.0;
                acc += epSample(uv, vec2(cos(a), sin(a)) * (r * f));
            }
            color = mix(color, acc / 12.0, min(1.0, k * 2.0));
        }
        """,
    )

    /** 16 taps along the `angle` direction, spanning +-`r` texels. */
    private fun motion(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float r = 2.0 + 24.0 * k;
        if (k > 0.001) {
            float ang = radians(${g.p("angle")});
            vec2 dir = vec2(cos(ang), sin(ang));
            vec3 acc = vec3(0.0);
            for (int i = 0; i < 16; i++) {
                float t = (float(i) / 15.0) * 2.0 - 1.0;
                acc += epSample(uv, dir * (t * r));
            }
            color = mix(color, acc / 16.0, min(1.0, k * 2.0));
        }
        """,
    )

    /** 10 taps along the `angle` direction within +-`r * 0.5`, weighted like a Gaussian. */
    private fun directional(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float r = 2.0 + 24.0 * k;
        if (k > 0.001) {
            float ang = radians(${g.p("angle")});
            vec2 dir = vec2(cos(ang), sin(ang));
            vec3 acc = vec3(0.0);
            float wsum = 0.0;
            for (int i = 0; i < 10; i++) {
                float t = (float(i) / 9.0) * 2.0 - 1.0;
                float w = exp(-2.5 * t * t);
                acc += epSample(uv, dir * (t * r * 0.5)) * w;
                wsum += w;
            }
            color = mix(color, acc / wsum, min(1.0, k * 2.0));
        }
        """,
    )
}
