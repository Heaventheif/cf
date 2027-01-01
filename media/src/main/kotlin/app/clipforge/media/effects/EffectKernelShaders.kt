package app.clipforge.media.effects

/**
 * GLSL bodies of the neighborhood kernels: every tap goes through the catalog's epSample
 * helper (kept inside the crop window). [u] is the effect's intensity uniform.
 */
object EffectKernelShaders {

    /** Local-contrast unsharp mask with a wide radius. */
    internal fun clarity(u: String): String = glslBlock(
        """
        float k = clamp($u, 0.0, 1.0);
        if (k > 0.001) {
            vec2 t = uTexelStep * 6.0;
            vec3 blur = (color
                + epSample(uv, vec2(t.x, 0.0)) + epSample(uv, vec2(-t.x, 0.0))
                + epSample(uv, vec2(0.0, t.y)) + epSample(uv, vec2(0.0, -t.y))
                + epSample(uv, t) + epSample(uv, -t)
                + epSample(uv, vec2(t.x, -t.y)) + epSample(uv, vec2(-t.x, t.y))) / 9.0;
            color = color + (color - blur) * (k * 1.5);
        }
        """,
    )

    /** Bloom: bright pass, wide blur, screen blend. */
    internal fun glow(u: String): String = glslBlock(
        """
        float k = clamp($u, 0.0, 1.0);
        if (k > 0.001) {
            vec2 t = uTexelStep * (6.0 + 10.0 * k);
            vec3 acc = max(epSample(uv, vec2(t.x, 0.0)), 0.6) - 0.6
                     + max(epSample(uv, vec2(-t.x, 0.0)), 0.6) - 0.6
                     + max(epSample(uv, vec2(0.0, t.y)), 0.6) - 0.6
                     + max(epSample(uv, vec2(0.0, -t.y)), 0.6) - 0.6
                     + max(epSample(uv, t), 0.6) - 0.6
                     + max(epSample(uv, -t), 0.6) - 0.6
                     + max(epSample(uv, vec2(t.x, -t.y)), 0.6) - 0.6
                     + max(epSample(uv, vec2(-t.x, t.y)), 0.6) - 0.6;
            vec3 bloom = clamp(acc / 8.0 * (0.5 + k), 0.0, 1.0);
            color = 1.0 - (1.0 - clamp(color, 0.0, 1.0)) * (1.0 - bloom);
        }
        """,
    )

    /** Rotated halftone grid: ink dots grow with the darkness of the pixel. */
    internal fun halftone(u: String): String = glslBlock(
        """
        float k = clamp($u, 0.0, 1.0);
        float cell = mix(3.0, 9.0, k);
        vec2 g = uv / (uTexelStep * cell);
        vec2 rg = vec2(g.x + g.y, g.x - g.y) * 0.7071;
        vec2 f = fract(rg) - 0.5;
        float ink = 1.0 - epLuma(color);
        float paper = smoothstep(ink - 0.1, ink + 0.1, length(f) * 2.0);
        color = mix(color, vec3(paper), min(1.0, k * 2.0));
        """,
    )

    /** Ordered (Bayer 4x4) dithering to fewer and fewer levels. */
    internal fun dither(u: String): String = glslBlock(
        """
        float levels = mix(16.0, 3.0, clamp($u, 0.0, 1.0));
        vec2 p = floor(gl_FragCoord.xy);
        vec2 a2 = mod(p, 2.0);
        vec2 b2 = mod(floor(p / 2.0), 2.0);
        float m2a = a2.x * 2.0 + a2.y * 3.0 - 4.0 * a2.x * a2.y;
        float m2b = b2.x * 2.0 + b2.y * 3.0 - 4.0 * b2.x * b2.y;
        float threshold = (4.0 * m2a + m2b + 0.5) / 16.0;
        color = floor(clamp(color, 0.0, 1.0) * levels + threshold) / levels;
        """,
    )

    /** Edge-preserving smoothing (bilateral-lite) plus a saturation lift and paper grain. */
    internal fun watercolor(u: String): String {
        val taps = StringBuilder()
        val dirs = listOf(
            "vec2(1.0, 0.0)", "vec2(-1.0, 0.0)", "vec2(0.0, 1.0)", "vec2(0.0, -1.0)",
            "vec2(0.7, 0.7)", "vec2(-0.7, 0.7)", "vec2(0.7, -0.7)", "vec2(-0.7, -0.7)",
        )
        for (d in dirs) {
            taps.append(
                """
                {
                    vec3 s = epSample(uv, $d * rad);
                    float w = 1.0 - min(abs(epLuma(s) - l) * 4.0, 1.0);
                    sum += s * w;
                    wsum += w;
                }
                """.trimIndent(),
            )
        }
        return glslBlock(
            """
            float k = clamp($u, 0.0, 1.0);
            if (k > 0.001) {
                float l = epLuma(color);
                float rad = 1.5 + 3.0 * k;
                vec3 sum = color;
                float wsum = 1.0;
                $taps
                color = mix(color, sum / wsum, min(1.0, k * 2.0));
                float l2 = epLuma(color);
                color = vec3(l2) + (color - vec3(l2)) * (1.0 + 0.2 * k);
                color += (epHash(floor(gl_FragCoord.xy * 0.5)) - 0.5) * 0.06 * k;
            }
            """,
        )
    }

    /** Relief: the pixel's difference from its top-left neighbor, around mid gray. */
    internal fun emboss(u: String): String = glslBlock(
        """
        float k = clamp($u, 0.0, 1.0);
        vec3 diff = (color - epSample(uv, vec2(-1.5, 1.5))) * (0.5 + 2.0 * k);
        float v = clamp(epLuma(diff) + 0.5, 0.0, 1.0);
        color = mix(color, vec3(v), min(1.0, k * 2.0));
        """,
    )

    internal fun edges(u: String): String = sobel(u, sketch = false)

    internal fun sketch(u: String): String = sobel(u, sketch = true)

    /** A band in focus around the vertical center; everything else blurs progressively. */
    internal fun tiltShift(u: String): String = glslBlock(
        """
        float k = clamp($u, 0.0, 1.0);
        if (k > 0.001) {
            float d = smoothstep(0.08, 0.45, abs(vUV.y - 0.5));
            vec2 r = uTexelStep * (1.0 + 12.0 * k * d);
            vec3 acc = color * 2.0
                + epSample(uv, vec2(r.x, 0.0)) + epSample(uv, vec2(-r.x, 0.0))
                + epSample(uv, vec2(0.0, r.y)) + epSample(uv, vec2(0.0, -r.y))
                + epSample(uv, r) + epSample(uv, -r)
                + epSample(uv, vec2(r.x, -r.y)) + epSample(uv, vec2(-r.x, r.y));
            color = acc / 10.0;
        }
        """,
    )

    /** Sobel edge detector; `sketch` renders pencil on paper, otherwise dark edges on white. */
    private fun sobel(u: String, sketch: Boolean): String {
        val result = if (sketch) {
            "vec3 outc = vec3((0.9 - 0.4 * epLuma(color)) * (1.0 - e));"
        } else {
            "vec3 outc = vec3(1.0 - e);"
        }
        return glslBlock(
            """
            float k = clamp($u, 0.0, 1.0);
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
            float e = clamp(length(vec2(gx, gy)) * (1.0 + 4.0 * k), 0.0, 1.0);
            $result
            color = mix(color, outc, min(1.0, k * 2.0));
            """,
        )
    }
}
