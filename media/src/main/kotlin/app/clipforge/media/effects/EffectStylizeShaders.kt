package app.clipforge.media.effects

/**
 * GLSL bodies of the 2026-12-31 stylize additions and image styles: light rays, star streaks,
 * the advanced kaleidoscope, reflection, inner shadow, fake extrusion, the glow kernels and
 * the look styles. Every body is the identity at intensity 0; [EffectGlsl.u] is the intensity
 * uniform. The bodies never write alpha, so effects that would need pixels outside the
 * picture stay inner (shadow, extrusion) or lightening (glows).
 */
// One function per effect by design (ARCH-22): the object is a registry, not a god object.
@Suppress("TooManyFunctions")
internal object EffectStylizeShaders {

    val bodies: Map<String, (EffectShaderCatalog.EffectGlsl) -> String> = mapOf(
        "effect.radiallight" to ::radialLight,
        "effect.star" to ::star,
        "effect.kaleidoscope.advanced" to ::kaleidoscopeAdvanced,
        "effect.reflection" to ::reflection,
        "effect.shadow" to ::shadow,
        "effect.extrude" to ::extrude,
        "effect.outlineglow" to ::outlineGlow,
        "effect.edgeglow" to ::edgeGlow,
        "effect.halation" to ::halation,
        "effect.chromaticbloom" to ::chromaticBloom,
        "effect.style.oilpainting" to ::oilPainting,
        "effect.style.pencil" to ::pencil,
        "effect.style.comic" to ::comic,
        "effect.style.hdr" to ::hdr,
        "effect.style.matte" to ::matte,
        "effect.style.softfocus" to ::softFocus,
        "effect.style.dreamy" to ::dreamy,
        "effect.style.posterart" to ::posterArt,
        "effect.style.halftoneadvanced" to ::halftoneAdvanced,
    )

    /** Soft light rays from the layer center, rotating slowly; they fade out toward the edges. */
    private fun radialLight(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            vec2 p = (vUV - 0.5) * 2.0;
            float a = atan(p.y, p.x);
            float rays = 0.5 + 0.5 * sin(a * 12.0 + uClipTime * 0.5);
            float fade = 1.0 - min(length(p), 1.0);
            color += vec3(rays * 0.25 * k * fade);
        }
        """,
    )

    /** Star filter: the bright pass is smeared along four directions with decaying weights. */
    private fun star(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float spacing = 4.0 + 26.0 * k;
            vec2 dirs[4] = vec2[4](vec2(1.0, 0.0), vec2(0.0, 1.0), vec2(0.7071, 0.7071), vec2(0.7071, -0.7071));
            vec3 acc = vec3(0.0);
            for (int d = 0; d < 4; d++) {
                for (int i = 0; i < 6; i++) {
                    float w = 1.0 - float(i) / 6.0;
                    acc += max(epSample(uv, dirs[d] * (spacing * (float(i) + 1.0))) - 0.7, vec3(0.0)) * w;
                }
            }
            color += acc * k * 1.5;
        }
        """,
    )

    /**
     * Kaleidoscope with 6..12 mirrored segments, a slow rotation of the whole picture and a radial
     * fold applied before mapping back to the source.
     */
    private fun kaleidoscopeAdvanced(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            vec2 p = (vUV - 0.5) * 2.0;
            float r = length(p);
            float n = 6.0 + floor(k * 6.0);
            float seg = 6.2831853 / n;
            float a = atan(p.y, p.x) + uClipTime * 0.2;
            a = abs(mod(a, seg) - seg * 0.5);
            r = abs(fract(r * (1.0 + k)) - 0.5) * 2.0;
            vec2 sv = clamp(0.5 + vec2(cos(a), sin(a)) * r * 0.5, 0.0, 1.0);
            color = mix(color, texture(uTexture, epCropUv(sv)).rgb, min(1.0, k * 3.0));
        }
        """,
    )

    /** The lower part of the layer mirrors the upper part across y = 0.55, fading toward the bottom. */
    private fun reflection(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001 && vUV.y < 0.55) {
            vec2 muv = epCropUv(clamp(vec2(vUV.x, 1.1 - vUV.y), 0.0, 1.0));
            vec3 mir = 0.5 * (texture(uTexture, muv).rgb + texture(uTexture, muv + vec2(0.0, uTexelStep.y)).rgb);
            color = mix(color, mir, 0.8 * k * (1.0 - smoothstep(0.2, 0.55, vUV.y)));
        }
        """,
    )

    /** Inner shadow: a brighter neighbor toward the top-left darkens the pixel. */
    private fun shadow(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float luma = epLuma(color);
            float dist = 4.0 + 16.0 * k;
            float sh = 0.0;
            for (int i = 0; i < 8; i++) {
                float fi = (float(i) + 1.0) / 8.0;
                vec3 tap = epSample(uv, vec2(-0.7071, 0.7071) * (dist * fi));
                sh = max(sh, max(epLuma(tap) - luma, 0.0) * (1.0 - float(i) / 8.0));
            }
            color = mix(color, color * 0.35, clamp(sh * k, 0.0, 1.0));
        }
        """,
    )

    /**
     * Fake 3D extrusion toward the bottom-right: a bright area up-left of a dark pixel lays a
     * dark bevel on it. The taps use the source `uv` so the offset stays one texel per pixel
     * whatever the crop window is.
     */
    private fun extrude(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float luma = epLuma(color);
            float edge = 0.0;
            for (int i = 0; i < 6; i++) {
                float fi = (float(i) + 1.0) * (2.0 + 8.0 * k);
                vec3 tap = epSample(uv, vec2(-1.0, 1.0) * fi);
                edge = max(edge, step(0.6, epLuma(tap)) * (1.0 - step(0.6, luma)) * (1.0 - float(i) / 6.0));
            }
            color = mix(color, color * 0.4 + vec3(0.05), edge * k);
        }
        """,
    )

    /** Neon outline: the edge map, dilated over a ring, tints pink and the edge itself adds white. */
    private fun outlineGlow(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            ${sobel("1.0 + 3.0 * k")}
            float dil = 0.0;
            float rad = 3.0 + 6.0 * k;
            float gain = 1.0 + 3.0 * k;
            for (int i = 0; i < 8; i++) {
                float ang = 6.2831853 * float(i) / 8.0;
                vec2 d = vec2(cos(ang), sin(ang));
                float la = epLuma(epSample(uv, d * rad));
                float lb = epLuma(epSample(uv, d * (rad + 2.0)));
                dil = max(dil, abs(la - lb) * gain);
            }
            dil = clamp(dil, 0.0, 1.0);
            color += (vec3(1.0, 0.55, 1.0) * dil + vec3(e * 0.5)) * k;
        }
        """,
    )

    /** Edge glow: the edge map averaged over a ring lights the pixel's own color plus a soft white. */
    private fun edgeGlow(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            ${sobel("1.0 + 3.0 * k")}
            float glow = e;
            float rad = 4.0 + 14.0 * k;
            float gain = 1.0 + 3.0 * k;
            for (int i = 0; i < 8; i++) {
                float ang = 6.2831853 * float(i) / 8.0;
                vec2 d = vec2(cos(ang), sin(ang));
                float la = epLuma(epSample(uv, d * rad));
                float lb = epLuma(epSample(uv, d * (rad + 2.0)));
                glow += clamp(abs(la - lb) * gain, 0.0, 1.0);
            }
            glow /= 9.0;
            color += color * glow * k * 2.0 + vec3(glow * k * 0.3);
        }
        """,
    )

    /** Color halation: the bright reds bleed into a soft red halo with a little green. */
    private fun halation(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float rad = 6.0 + 12.0 * k;
            float hb = 0.0;
            for (int i = 0; i < 8; i++) {
                float ang = 6.2831853 * float(i) / 8.0;
                vec3 s = epSample(uv, vec2(cos(ang), sin(ang)) * rad);
                hb += max(s.r - 0.6, 0.0);
            }
            hb /= 8.0;
            color += vec3(hb * k * 0.6, hb * k * 0.15, 0.0);
        }
        """,
    )

    /** Bloom with a wider radius for red than for green and blue (screen blend). */
    private fun chromaticBloom(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            vec3 acc = vec3(0.0);
            ${channelTaps("0", "8.0 + 24.0 * k", "r")}
            ${channelTaps("2", "6.0 + 18.0 * k", "g")}
            ${channelTaps("4", "4.0 + 12.0 * k", "b")}
            vec3 bloom = clamp(acc / 8.0 * k, 0.0, 1.0);
            color = 1.0 - (1.0 - clamp(color, 0.0, 1.0)) * (1.0 - bloom);
        }
        """,
    )

    /** Kuwahara-lite: bilateral smoothing on a disc, then posterized luma and a saturation lift. */
    private fun oilPainting(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float l = epLuma(color);
            float rad = 2.0 + 8.0 * k;
            float var0 = 0.01 + 0.03 * k;
            vec3 sum = color;
            float wsum = 1.0;
            for (int i = 0; i < 12; i++) {
                float ang = 6.2831853 * float(i) / 12.0;
                vec3 s = epSample(uv, vec2(cos(ang), sin(ang)) * rad);
                float dl = epLuma(s) - l;
                float w = exp(-(dl * dl) / var0);
                sum += s * w;
                wsum += w;
            }
            color = sum / wsum;
            float levels = 8.0 - 4.0 * k;
            float l2 = epLuma(color);
            color += vec3(floor(l2 * levels + 0.5) / levels - l2);
            float l3 = epLuma(color);
            color = vec3(l3) + (color - vec3(l3)) * (1.0 + 0.3 * k);
        }
        """,
    )

    /** Pencil on warm paper: the edge magnitude darkens the gray, plus a little paper grain. */
    private fun pencil(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            ${sobel("1.0 + 4.0 * k")}
            float gray = 0.93 - 0.75 * e * min(1.0, k * 2.0);
            gray += (epHash(floor(gl_FragCoord.xy * 0.5)) - 0.5) * 0.08;
            color = mix(color, vec3(gray) * vec3(1.0, 0.98, 0.94), min(1.0, k * 2.0));
        }
        """,
    )

    /** Comic book: three-step channels around the posterized luma band, more saturation, black outlines. */
    private fun comic(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float band = floor(clamp(epLuma(color), 0.0, 1.0) * 2.0 + 0.5) / 2.0;
            vec3 cq = clamp(band + floor((color - band) * 2.0 + 0.5) / 2.0, 0.0, 1.0);
            float l = epLuma(cq);
            cq = vec3(l) + (cq - vec3(l)) * (1.0 + 0.5 * k);
            ${sobel("1.0 + 4.0 * k")}
            cq = mix(cq, vec3(0.0), step(0.35, e) * min(1.0, k * 2.0));
            color = mix(color, cq, min(1.0, k * 2.0));
        }
        """,
    )

    /** HDR look: unsharp mask, vibrance and a touch of contrast. */
    private fun hdr(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            vec3 blur = color;
            for (int i = 0; i < 8; i++) {
                float ang = 6.2831853 * float(i) / 8.0;
                blur += epSample(uv, vec2(cos(ang), sin(ang)) * 8.0);
            }
            blur /= 9.0;
            color = color + (color - blur) * (2.0 * k);
            float l = epLuma(color);
            float sat = max(max(color.r, color.g), color.b) - min(min(color.r, color.g), color.b);
            color = vec3(l) + (color - vec3(l)) * (1.0 + 0.4 * k * (1.0 - sat));
            color = (color - 0.5) * (1.0 + 0.15 * k) + 0.5;
        }
        """,
    )

    /** Matte: lifted blacks, less saturation and less contrast. */
    private fun matte(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        color = color * (1.0 - 0.18 * k) + 0.12 * k;
        float l = epLuma(color);
        color = vec3(l) + (color - vec3(l)) * (1.0 - 0.2 * k);
        color = (color - 0.5) * (1.0 - 0.15 * k) + 0.5;
        """,
    )

    /** Soft focus: a wide blur blended in, plus a highlight bloom from the same taps. */
    private fun softFocus(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float rad = 6.0 + 10.0 * k;
            vec3 blur = color;
            vec3 acc = vec3(0.0);
            for (int i = 0; i < 12; i++) {
                float ang = 6.2831853 * float(i) / 12.0;
                vec3 s = epSample(uv, vec2(cos(ang), sin(ang)) * rad);
                blur += s;
                acc += max(s - 0.75, vec3(0.0));
            }
            blur /= 13.0;
            color = mix(color, blur, 0.6 * k);
            color += acc / 12.0 * 0.3 * k;
        }
        """,
    )

    /** Dreamy glow: a wide blur, a bloom and a warm tint. */
    private fun dreamy(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float rad = 8.0 + 16.0 * k;
            vec3 blur = color;
            vec3 acc = vec3(0.0);
            for (int i = 0; i < 8; i++) {
                float ang = 6.2831853 * float(i) / 8.0;
                vec3 s = epSample(uv, vec2(cos(ang), sin(ang)) * rad);
                blur += s;
                acc += max(s - 0.6, vec3(0.0));
            }
            blur /= 9.0;
            color = mix(color, blur, 0.5 * k);
            color += acc / 8.0 * 0.35 * k;
            color = mix(color, color * vec3(1.04, 1.0, 0.96), k);
        }
        """,
    )

    /** Poster art: fewer levels, more saturation and contrast. */
    private fun posterArt(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        float levels = 6.0 - 3.0 * k;
        vec3 pq = floor(clamp(color, 0.0, 1.0) * levels + 0.5) / levels;
        float l = epLuma(pq);
        pq = vec3(l) + (pq - vec3(l)) * (1.0 + 0.4 * k);
        pq = (pq - 0.5) * (1.0 + 0.2 * k) + 0.5;
        color = mix(color, pq, min(1.0, k * 2.0));
        """,
    )

    /** CMY halftone: each channel is screened by a rotated dot grid whose dots grow with its inverse. */
    private fun halftoneAdvanced(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float cell = 6.0 + 6.0 * k;
            vec3 inv = 1.0 - clamp(color, 0.0, 1.0);
            vec3 ht = vec3(1.0);
            vec2 gp = gl_FragCoord.xy / cell;
            ${halftoneChannel("r", "0.9659", "0.2588")}
            ${halftoneChannel("g", "0.2588", "0.9659")}
            ${halftoneChannel("b", "1.0", "0.0")}
            color = mix(color, ht, min(1.0, k * 2.0));
        }
        """,
    )

    /** Indentation [splice] gives every line after the first (the placeholder carries the first). */
    private const val SPLICE_INDENT = "            "

    /** [code] with every line after the first indented to sit inside the intensity guard. */
    private fun splice(code: String): String = code.trimIndent().replace("\n", "\n$SPLICE_INDENT")

    /** The 3x3 Sobel lines of the pixel (edge magnitude `e`), scaled by [gain]. */
    private fun sobel(gain: String): String = splice(
        """
        float eTl = epLuma(epSample(uv, vec2(-1.0, 1.0)));
        float eT = epLuma(epSample(uv, vec2(0.0, 1.0)));
        float eTr = epLuma(epSample(uv, vec2(1.0, 1.0)));
        float eL = epLuma(epSample(uv, vec2(-1.0, 0.0)));
        float eR = epLuma(epSample(uv, vec2(1.0, 0.0)));
        float eBl = epLuma(epSample(uv, vec2(-1.0, -1.0)));
        float eB = epLuma(epSample(uv, vec2(0.0, -1.0)));
        float eBr = epLuma(epSample(uv, vec2(1.0, -1.0)));
        float eGx = (eTr + 2.0 * eR + eBr) - (eTl + 2.0 * eL + eBl);
        float eGy = (eBl + 2.0 * eB + eBr) - (eTl + 2.0 * eT + eTr);
        float e = clamp(length(vec2(eGx, eGy)) * ($gain), 0.0, 1.0);
        """,
    )

    /**
     * Eight ring taps of one channel [ch] at [radius]: its bright pass above 0.65 is accumulated
     * into `acc.[ch]`. [start] rotates the ring so the three channels do not share their taps.
     */
    private fun channelTaps(start: String, radius: String, ch: String): String = splice(
        """
        for (int i = 0; i < 8; i++) {
            float ang = 6.2831853 * (float(i) + $start) / 8.0;
            acc.$ch += max(epSample(uv, vec2(cos(ang), sin(ang)) * ($radius)).$ch - 0.65, 0.0);
        }
        """,
    )

    /** One screened channel: `ht.[ch]` is 0 inside the dot and 1 outside it. */
    private fun halftoneChannel(ch: String, cs: String, sn: String): String = splice(
        """
        vec2 rg$ch = vec2(gp.x * $cs - gp.y * $sn, gp.x * $sn + gp.y * $cs);
        vec2 f$ch = fract(rg$ch) - 0.5;
        ht.$ch = 1.0 - step(length(f$ch) * 2.0, sqrt(inv.$ch));
        """,
    )
}
