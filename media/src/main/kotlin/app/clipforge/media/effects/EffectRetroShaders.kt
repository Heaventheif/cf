package app.clipforge.media.effects

/**
 * GLSL bodies of the retro effects (VHS, tape, film, analog video). Every body is scaled by its
 * intensity (0 = untouched picture); animated bodies read the clip clock uClipTime.
 */
// One function per effect by design (ARCH-22): the object is a registry, not a god object.
@Suppress("TooManyFunctions")
internal object EffectRetroShaders {

    val bodies: Map<String, (EffectShaderCatalog.EffectGlsl) -> String> = mapOf(
        "effect.vhs" to ::vhs,
        "effect.tapenoise" to ::tapenoise,
        "effect.filmdamage" to ::filmdamage,
        "effect.filmscratch" to ::filmscratch,
        "effect.filmdust" to ::filmdust,
        "effect.filmweave" to ::filmweave,
        "effect.filmjitter" to ::filmjitter,
        "effect.filmburn" to ::filmburn,
        "effect.analognoise" to ::analognoise,
        "effect.colorbleed" to ::colorbleed,
        "effect.tapetracking" to ::tapetracking,
        "effect.interference" to ::interference,
        "effect.retrocam" to ::retrocam,
    )

    /** One source texel expressed in layer-local (vUV) units; the crop may be flipped. */
    private const val TEXEL_IN_VUV = "uTexelStep / max(abs(uCrop.zw), vec2(0.000001))"

    private fun vhs(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float amt = min(1.0, k * 3.0);
            // Soft blur: the pixel and its right neighbor.
            vec3 base = (color + epSample(uv, vec2(1.0, 0.0)).rgb) * 0.5;
            // Chroma shift: red and blue drift apart, breathing with time.
            float shift = (2.0 + 0.5 + 0.5 * sin(uClipTime * 0.7)) * k;
            vec3 rS = epSample(uv, vec2(shift, 0.0));
            vec3 bS = epSample(uv, vec2(-shift, 0.0));
            vec3 c = mix(base, vec3(rS.r, base.g, bS.b), amt);
            // Tracking band rolling up the frame.
            float center = fract(uClipTime * 0.13);
            float dist = abs(fract(vUV.y - center + 0.5) - 0.5);
            float band = 1.0 - smoothstep(0.02, 0.06, dist);
            if (band > 0.001) {
                float jitter = (epHash(vec2(floor(vUV.y * 200.0), floor(uClipTime * 15.0))) - 0.5) * 0.06 * k * band;
                vec3 shifted = texture(uTexture, epCropUv(clamp(vec2(vUV.x + jitter, vUV.y), 0.0, 1.0))).rgb;
                c = mix(c, shifted, band * amt);
                c += (epHash3(vec3(floor(gl_FragCoord.xy), floor(uClipTime * 15.0))) - 0.5) * 0.5 * k * band;
            }
            // Fine line noise.
            c += (epHash(vec2(floor(vUV.y * 240.0), floor(uClipTime * 30.0))) - 0.5) * 0.08 * k;
            // Slight desaturation.
            float l = epLuma(c);
            c = mix(c, vec3(l), 0.15 * k);
            color = c;
        }
        """,
    )

    private fun tapenoise(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float n = epHash3(vec3(floor(gl_FragCoord.xy), floor(uClipTime * 60.0)));
            color += (n - 0.5) * 0.15 * k;
            // Occasional bright dropout lines, re-drawn ten times a second.
            float row = epHash(vec2(floor(vUV.y * 300.0), floor(uClipTime * 10.0)));
            if (row > 0.995) color += 0.4 * k;
        }
        """,
    )

    private fun filmdamage(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            // Exposure flicker per frame.
            color *= 1.0 + (epHash(vec2(floor(uClipTime * 24.0), 3.0)) - 0.5) * 0.15 * k;
            // Dark blotches on a coarse grid, re-rolled a few times a second.
            float blotch = step(0.985, epHash3(vec3(floor(vUV / 0.25), floor(uClipTime * 2.0))));
            color *= 1.0 - 0.5 * k * blotch;
            // A hair stuck in the gate near the bottom-left corner: distance to a fixed arc.
            float hairD = 1.0;
            for (int i = 0; i < 24; i++) {
                float s = (float(i) + 0.5) / 24.0;
                vec2 hp = vec2(0.04 + 0.16 * s, 0.02 + 0.22 * s + 0.03 * sin(s * 9.0));
                hairD = min(hairD, length(vUV - hp));
            }
            color *= 1.0 - (1.0 - smoothstep(0.001, 0.002, hairD)) * 0.85 * k;
        }
        """,
    )

    /** Bright vertical scratches whose position is re-rolled every slot; the brightness flickers. */
    private fun filmscratch(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float slot = floor(uClipTime * 3.0);
            float frame = floor(uClipTime * 24.0);
            vec2 px = $TEXEL_IN_VUV;
            float halfWidth = px.x * 0.75;
            float flick = 0.5 + 0.5 * epHash(vec2(frame, 9.0));
            float s1 = 1.0 - smoothstep(halfWidth, halfWidth * 2.0, abs(vUV.x - epHash(vec2(slot, 7.0))));
            // Every other slot carries a second scratch.
            float s2 = (1.0 - smoothstep(halfWidth, halfWidth * 2.0, abs(vUV.x - epHash(vec2(slot, 13.0)))))
                * step(0.5, epHash(vec2(slot, 11.0)));
            color += (s1 + s2) * flick * 0.6 * k;
        }
        """,
    )

    private fun filmdust(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            vec2 grid = gl_FragCoord.xy / 6.0;
            float h = epHash3(vec3(floor(grid), floor(uClipTime * 12.0)));
            float m = min(1.0, k * 3.0);
            // Round speck inside the 6 px cell.
            float disk = 1.0 - smoothstep(0.2, 0.45, length(fract(grid) - 0.5));
            if (h > 0.995) {
                color = mix(color, color * 0.15, disk * m);
            } else if (h < 0.003) {
                color = mix(color, vec3(0.95), disk * 0.8 * m);
            }
        }
        """,
    )

    private fun filmweave(g: EffectShaderCatalog.EffectGlsl): String = resample(
        g.u,
        "sv += vec2(sin(uClipTime * 1.3), cos(uClipTime * 0.9)) * 0.004 * k;",
    )

    private fun filmjitter(g: EffectShaderCatalog.EffectGlsl): String = resample(
        g.u,
        """
        float frame = floor(uClipTime * 24.0);
        vec2 jump = vec2(epHash(vec2(frame, 1.0)), epHash(vec2(frame, 2.0)));
        sv += (jump - 0.5) * 0.006 * k;
        """,
    )

    /** Over a 4 s cycle the flame front travels from the right edge across the frame. */
    private fun filmburn(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float cycle = fract(uClipTime / 4.0);
            float front = 1.15 - cycle * 1.5;
            front += (epNoise(vec2(vUV.y * 12.0, uClipTime * 3.0)) - 0.5) * 0.08;
            float dx = vUV.x - front;
            // Scorch ahead of the flame.
            color *= 1.0 - (1.0 - smoothstep(-0.15, 0.0, dx)) * 0.5 * k;
            // The flame front, tinted orange/red.
            float flame = smoothstep(-0.05, 0.0, dx) * (1.0 - smoothstep(0.0, 0.05, dx));
            color = mix(color, vec3(1.0, 0.3, 0.05), flame * k);
            // White-out inside the burn.
            color = mix(color, vec3(1.0), smoothstep(0.02, 0.12, dx) * k);
        }
        """,
    )

    private fun analognoise(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float luma = epLuma(color);
            float n = epHash3(vec3(floor(gl_FragCoord.xy * 0.5), floor(uClipTime * 30.0)));
            color += (n - 0.5) * 0.2 * k * (1.2 - luma);
            // Chroma noise: the same low-frequency noise pushes the channels apart.
            float cn = epNoise(vUV * 80.0 + vec2(uClipTime));
            color += (cn - 0.5) * 0.08 * k * vec3(1.0, -0.5, 0.6);
        }
        """,
    )

    /** Chroma blurred horizontally while the luma stays sharp. */
    private fun colorbleed(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float l = epLuma(color);
            float nearOff = mix(4.0, 10.0, k);
            float farOff = mix(8.0, 20.0, k);
            vec3 blurred = (epSample(uv, vec2(nearOff, 0.0)) + epSample(uv, vec2(-nearOff, 0.0))
                + epSample(uv, vec2(farOff, 0.0)) + epSample(uv, vec2(-farOff, 0.0))) * 0.25;
            vec3 bled = vec3(l) + (blurred - vec3(l)) * 1.2;
            color = mix(color, bled, min(1.0, k * 3.0));
        }
        """,
    )

    private fun tapetracking(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            float center = 0.5 + 0.4 * sin(uClipTime * 0.7);
            float band = 1.0 - smoothstep(0.03, 0.08, abs(vUV.y - center));
            if (band > 0.001) {
                float amt = min(1.0, k * 3.0);
                float jitter = (epNoise(vec2(vUV.y * 40.0, uClipTime * 6.0)) - 0.5) * 0.08 * k;
                vec3 shifted = texture(uTexture, epCropUv(clamp(vec2(vUV.x + jitter, vUV.y), 0.0, 1.0))).rgb;
                color = mix(color, shifted, band * amt);
                float n = epHash3(vec3(floor(gl_FragCoord.xy * 0.5), floor(uClipTime * 30.0)));
                color += (n - 0.5) * 0.35 * k * band;
            }
        }
        """,
    )

    private fun interference(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            // Fine horizontal line noise.
            float lines = epHash(vec2(floor(vUV.y * 400.0), floor(uClipTime * 25.0)));
            color += (lines - 0.5) * 0.18 * k;
            // Wide rolling bands.
            float bands = 0.5 + 0.5 * sin(vUV.y * 40.0 + uClipTime * 3.0);
            color *= 1.0 - 0.12 * k * bands;
            // Color fringe: red and blue one pixel apart.
            vec3 rS = epSample(uv, vec2(1.0, 0.0));
            vec3 bS = epSample(uv, vec2(-1.0, 0.0));
            color = mix(color, vec3(rS.r, color.g, bS.b), min(1.0, k * 3.0));
        }
        """,
    )

    /** Aged camera: vignette, flat contrast, warm tint, grain, soft focus and a pulsing light leak. */
    private fun retrocam(g: EffectShaderCatalog.EffectGlsl): String = glslBlock(
        """
        float k = clamp(${g.u}, 0.0, 1.0);
        if (k > 0.001) {
            vec2 p = (vUV - 0.5) * 2.0;
            color *= 1.0 - 0.22 * k * dot(p, p);
            color = (color - 0.5) * mix(1.0, 0.85, k) + 0.5;
            color *= mix(vec3(1.0), vec3(1.05, 1.0, 0.92), k);
            float grain = epHash3(vec3(floor(gl_FragCoord.xy), floor(uClipTime * 30.0)));
            color += (grain - 0.5) * 0.08 * k;
            vec3 soft = (color
                + epSample(uv, vec2(1.5, 0.0)) + epSample(uv, vec2(-1.5, 0.0))
                + epSample(uv, vec2(0.0, 1.5)) + epSample(uv, vec2(0.0, -1.5))) / 5.0;
            color = mix(color, soft, 0.6 * k);
            // Light leak from the top-right corner (vUV is bottom-up), pulsing every 6 s.
            float leakDist = length(vUV - vec2(1.0, 1.0));
            float pulse = 0.5 + 0.5 * sin(uClipTime * 1.0471976);
            float leak = (1.0 - smoothstep(0.0, 1.1, leakDist)) * pulse;
            color += vec3(1.0, 0.72, 0.4) * (leak * leak * 0.4 * k);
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
