package app.clipforge.media.effects

/**
 * GLSL bodies of the light family: glows, blooms and flares add light on top of the pixel, the
 * recovery and pulse bodies remap it. Every additive term scales with the intensity, so 0 is the
 * untouched picture; the chain clamps the result after the body.
 */
// One function per effect by design (ARCH-22): the object is a registry, not a god object.
@Suppress("TooManyFunctions")
internal object EffectLightShaders {

    val bodies: Map<String, (EffectShaderCatalog.EffectGlsl) -> String> = mapOf(
        "effect.glow.soft" to ::softGlow,
        "effect.glow.neon" to ::neonGlow,
        "effect.bloom" to ::bloom,
        "effect.lensflare" to ::lensFlare,
        "effect.lightrays" to ::lightRays,
        "effect.godrays" to ::godRays,
        "effect.glare" to ::glare,
        "effect.highlights" to ::highlights,
        "effect.shadows" to ::shadows,
        "effect.flare.anamorphic" to ::anamorphicFlare,
        "effect.streaks" to ::streaks,
        "effect.flash" to ::flash,
        "effect.flicker" to ::flicker,
        "effect.strobe" to ::strobe,
    )

    /** Soft glow: a wide ring average, lifted a touch, screened over the pixel. */
    private fun softGlow(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float rad = 4.0 + 14.0 * k;
            vec3 blurred = vec3(0.0);
            for (int i = 0; i < 8; i++) {
                float a = 6.2831853 * float(i) / 8.0;
                blurred += epSample(uv, vec2(cos(a), sin(a)) * rad);
            }
            color = mix(color, max(color, blurred / 8.0 * 1.05), 0.6 * k);
        }
        """,
    )

    /**
     * Neon glow: a Sobel edge map, dilated over a ring, painted with the pixel's own hue. The
     * neighbor edges use a two-tap gradient along the ray so the body stays inside 24 samples.
     */
    private fun neonGlow(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float gain = 1.0 + 3.0 * k;
            float tl = epLuma(epSample(uv, vec2(-1.0, 1.0)));
            float t = epLuma(epSample(uv, vec2(0.0, 1.0)));
            float tr = epLuma(epSample(uv, vec2(1.0, 1.0)));
            float l = epLuma(epSample(uv, vec2(-1.0, 0.0)));
            float r = epLuma(epSample(uv, vec2(1.0, 0.0)));
            float bl = epLuma(epSample(uv, vec2(-1.0, -1.0)));
            float b = epLuma(epSample(uv, vec2(0.0, -1.0)));
            float br = epLuma(epSample(uv, vec2(1.0, -1.0)));
            float gx = (tr + 2.0 * r + br) - (tl + 2.0 * l + bl);
            float gy = (bl + 2.0 * b + br) - (tl + 2.0 * t + tr);
            float e = clamp(length(vec2(gx, gy)) * gain, 0.0, 1.0);
            float rad = 3.0 + 5.0 * k;
            float dilated = e;
            for (int i = 0; i < 8; i++) {
                float a = 0.7853982 * float(i);
                vec2 dir = vec2(cos(a), sin(a));
                float lo = epLuma(epSample(uv, dir * (rad - 1.0)));
                float hi = epLuma(epSample(uv, dir * (rad + 1.0)));
                dilated = max(dilated, clamp(abs(hi - lo) * 2.0 * gain, 0.0, 1.0));
            }
            color += (normalize(color + vec3(0.001)) * 0.7 + 0.3) * dilated * k * 1.5;
        }
        """,
    )

    /** Bloom: a bright pass averaged over a wide ring, screened over the pixel. */
    private fun bloom(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float rad = 8.0 + 20.0 * k;
            vec3 acc = max(color - 0.65, vec3(0.0));
            for (int i = 0; i < 12; i++) {
                float a = 6.2831853 * (float(i) + 0.5) / 12.0;
                acc += max(epSample(uv, vec2(cos(a), sin(a)) * rad) - 0.65, vec3(0.0));
            }
            vec3 bloom = acc / 13.0 * (0.5 + k);
            color = 1.0 - (1.0 - clamp(color, 0.0, 1.0)) * (1.0 - bloom);
        }
        """,
    )

    /** Procedural lens flare: a warm core, four tinted ghosts and a horizontal streak, additive. */
    private fun lensFlare(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            vec2 light = vec2(0.72, 0.62);
            float d = length(vUV - light);
            vec3 flare = vec3(1.0, 0.85, 0.6) * (0.25 / (1.0 + 60.0 * d * d));
            float g0 = 1.0 - smoothstep(0.02, 0.05, length(vUV - mix(light, vec2(0.5), 0.4)));
            float g1 = 1.0 - smoothstep(0.03, 0.08, length(vUV - mix(light, vec2(0.5), 0.7)));
            float g2 = 1.0 - smoothstep(0.02, 0.06, length(vUV - mix(light, vec2(0.5), 1.3)));
            float g3 = 1.0 - smoothstep(0.015, 0.04, length(vUV - mix(light, vec2(0.5), 1.7)));
            flare += vec3(0.2, 0.9, 1.0) * g0 * 0.35
                   + vec3(0.3, 0.5, 1.0) * g1 * 0.3
                   + vec3(0.6, 0.8, 1.0) * g2 * 0.35
                   + vec3(0.2, 0.6, 1.0) * g3 * 0.4;
            float streak = exp(-abs(vUV.y - light.y) * 40.0) * exp(-abs(vUV.x - light.x) * 3.0);
            flare += vec3(1.0, 0.8, 0.55) * streak * 0.35;
            color += flare * k;
        }
        """,
    )

    /** Light rays: the bright pass sampled from the light towards the pixel, fading per step. */
    private fun lightRays(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            vec2 light = vec2(0.5, 0.4);
            vec3 acc = vec3(0.0);
            float wsum = 0.0;
            float w = 1.0;
            for (int i = 0; i < 16; i++) {
                float t = (float(i) + 0.5) / 16.0;
                vec3 c = texture(uTexture, epCropUv(clamp(mix(light, vUV, t), 0.0, 1.0))).rgb;
                acc += max(c - 0.7, vec3(0.0)) * w;
                wsum += w;
                w *= 0.9;
            }
            color += acc / wsum * k * 1.2;
        }
        """,
    )

    /** God rays: 24 samples reaching past the pixel, a fast decay and a high bright threshold. */
    private fun godRays(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            vec2 light = vec2(0.5, 0.4);
            vec3 acc = vec3(0.0);
            float wsum = 0.0;
            float w = 1.0;
            for (int i = 0; i < 24; i++) {
                float t = ((float(i) + 0.5) / 24.0) * 1.3;
                vec3 c = texture(uTexture, epCropUv(clamp(mix(light, vUV, t), 0.0, 1.0))).rgb;
                acc += max(c - 0.8, vec3(0.0)) * w;
                wsum += w;
                w *= 0.64;
            }
            color += acc / wsum * vec3(1.0, 0.95, 0.8) * k * 1.2;
        }
        """,
    )

    /** Glare: a cross of four streaks on the bright pass. */
    private fun glare(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float rad = 6.0 + 18.0 * k;
            vec3 acc = vec3(0.0);
            for (int i = 0; i < 6; i++) {
                float t = ((float(i) + 1.0) / 6.0) * rad;
                acc += max(epSample(uv, vec2(t, 0.0)) - 0.6, vec3(0.0))
                     + max(epSample(uv, vec2(-t, 0.0)) - 0.6, vec3(0.0))
                     + max(epSample(uv, vec2(0.0, t)) - 0.6, vec3(0.0))
                     + max(epSample(uv, vec2(0.0, -t)) - 0.6, vec3(0.0));
            }
            color += acc / 24.0 * k * 1.5;
        }
        """,
    )

    /** Highlight recovery: compresses everything above 0.6. */
    private fun highlights(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float h = smoothstep(0.6, 1.0, epLuma(color));
        vec3 compressed = min(color, 0.6 + (color - 0.6) * 0.4);
        color = mix(color, compressed, h * k);
        """,
    )

    /** Shadow recovery: lifts the darkest pixels by up to 0.25. */
    private fun shadows(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float s = 1.0 - smoothstep(0.0, 0.45, epLuma(color));
        color += 0.25 * k * s;
        """,
    )

    /** Anamorphic flare: a horizontal streak of the bright pass, tinted blue. */
    private fun anamorphicFlare(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float rad = 6.0 + 24.0 * k;
            vec3 acc = vec3(0.0);
            float wsum = 0.0;
            for (int i = 0; i < 16; i++) {
                float t = (float(i) / 15.0) * 2.0 - 1.0;
                float w = exp(-abs(t) * 2.5);
                acc += max(epSample(uv, vec2(t * rad, 0.0)) - 0.6, vec3(0.0)) * w;
                wsum += w;
            }
            color += acc / wsum * vec3(0.6, 0.8, 1.0) * k * 0.8;
        }
        """,
    )

    /** Light streaks: a horizontal and a vertical streak of the bright pass. */
    private fun streaks(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float rad = 6.0 + 18.0 * k;
            vec3 acc = vec3(0.0);
            for (int i = 0; i < 8; i++) {
                float t = ((float(i) + 1.0) / 8.0) * rad;
                acc += max(epSample(uv, vec2(t, 0.0)) - 0.65, vec3(0.0))
                     + max(epSample(uv, vec2(-t, 0.0)) - 0.65, vec3(0.0))
                     + max(epSample(uv, vec2(0.0, t)) - 0.65, vec3(0.0))
                     + max(epSample(uv, vec2(0.0, -t)) - 0.65, vec3(0.0));
            }
            color += acc / 32.0 * k * 1.5;
        }
        """,
    )

    /** One soft flash per second. */
    private fun flash(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float f = pow(max(sin(uClipTime * 6.2831853), 0.0), 8.0);
        color += f * k;
        """,
    )

    /** Random per-frame gain wobble at 24 fps. */
    private fun flicker(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float gain = 1.0 + (epHash(vec2(floor(uClipTime * 24.0), 1.0)) - 0.5) * 0.5 * k;
        color *= gain;
        """,
    )

    /** Strobe: two on / off pulses per second; the off level follows the intensity. */
    private fun strobe(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float on = step(0.5, fract(uClipTime * 2.0));
        color *= mix(1.0, on, k);
        """,
    )
}
