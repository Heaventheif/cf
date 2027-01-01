package app.clipforge.media.effects

/**
 * GLSL bodies of the geometry effects: each resamples the source at displaced coordinates and
 * blends the result in with the intensity (0 = untouched picture). [u] is the intensity uniform.
 */
object EffectGeometryShaders {

    internal fun pixelate(u: String): String = glslBlock(
        """
        float cellSize = mix(1.0, 48.0, clamp($u, 0.0, 1.0) * clamp($u, 0.0, 1.0));
        vec2 size = uTexelStep * cellSize;
        vec2 s = (floor(uv / size) + 0.5) * size;
        color = texture(uTexture, s).rgb;
        """,
    )

    internal fun fisheye(u: String): String = radial(u, "1.0 - 0.35 * k * dot(p, p)")

    internal fun bulge(u: String): String =
        radial(u, "1.0 - k * max(1.0 - dot(p, p) * 0.5, 0.0) * 0.8")

    internal fun swirl(u: String): String = glslBlock(
        """
        float k = clamp($u, 0.0, 1.0);
        vec2 p = (vUV - 0.5) * 2.0;
        float r = min(length(p), 1.0);
        float ang = k * 3.5 * (1.0 - r) * (1.0 - r);
        float cs = cos(ang);
        float sn = sin(ang);
        vec2 q = vec2(p.x * cs - p.y * sn, p.x * sn + p.y * cs);
        vec2 sv = clamp(0.5 + q * 0.5, 0.0, 1.0);
        color = mix(color, texture(uTexture, epCropUv(sv)).rgb, min(1.0, k * 3.0));
        """,
    )

    internal fun wave(u: String): String = glslBlock(
        """
        float k = clamp($u, 0.0, 1.0);
        vec2 sv = vUV;
        sv.y += sin(vUV.x * 12.566 + vUV.y * 3.0) * 0.03 * k;
        color = mix(color, texture(uTexture, epCropUv(clamp(sv, 0.0, 1.0))).rgb, min(1.0, k * 3.0));
        """,
    )

    internal fun kaleidoscope(u: String): String = glslBlock(
        """
        float k = clamp($u, 0.0, 1.0);
        vec2 p = (vUV - 0.5) * 2.0;
        float r = length(p);
        float a = atan(p.y, p.x);
        float n = floor(mix(2.0, 9.0, k) + 0.5);
        float seg = 6.2831853 / n;
        a = abs(mod(a + seg * 0.5, seg) - seg * 0.5);
        vec2 sv = clamp(0.5 + vec2(cos(a), sin(a)) * r * 0.5, 0.0, 1.0);
        color = mix(color, texture(uTexture, epCropUv(sv)).rgb, min(1.0, k * 3.0));
        """,
    )

    internal fun mirror(u: String): String = glslBlock(
        """
        float k = clamp($u, 0.0, 1.0);
        vec2 sv = vUV;
        sv.x = min(vUV.x, 1.0 - vUV.x);
        if (k > 0.5) sv.y = min(vUV.y, 1.0 - vUV.y);
        color = mix(color, texture(uTexture, epCropUv(sv)).rgb, min(1.0, k * 3.0));
        """,
    )

    internal fun chromatic(u: String): String = glslBlock(
        """
        float k = clamp($u, 0.0, 1.0);
        vec2 dir = (vUV - 0.5) * k * 0.02;
        vec2 rUv = epCropUv(clamp(vUV + dir, 0.0, 1.0));
        vec2 bUv = epCropUv(clamp(vUV - dir, 0.0, 1.0));
        color = vec3(texture(uTexture, rUv).r, color.g, texture(uTexture, bUv).b);
        """,
    )

    /** Retro monitor: slight barrel curl, scanlines, an RGB triad mask and a vignette. */
    internal fun crt(u: String): String = glslBlock(
        """
        float k = clamp($u, 0.0, 1.0);
        vec2 p = (vUV - 0.5) * 2.0;
        vec2 sv = clamp(0.5 + p * (1.0 - 0.12 * k * dot(p, p)) * 0.5, 0.0, 1.0);
        color = mix(color, texture(uTexture, epCropUv(sv)).rgb, min(1.0, k * 3.0));
        float line = 0.5 + 0.5 * sin(gl_FragCoord.y * 3.14159265);
        color *= 1.0 - 0.25 * k * (1.0 - line);
        float mask = 0.5 + 0.5 * sin(gl_FragCoord.x * 2.0944);
        color *= 1.0 - 0.12 * k * (1.0 - mask);
        float l = epLuma(color);
        color = vec3(l) + (color - vec3(l)) * (1.0 - 0.2 * k);
        color *= clamp(1.0 - 0.25 * k * dot(p, p), 0.0, 1.0);
        """,
    )

    /** Radial remap: samples the source at `p * (<factor>)` around the layer center. */
    private fun radial(u: String, factor: String): String = glslBlock(
        """
        float k = clamp($u, -1.0, 1.0);
        vec2 p = (vUV - 0.5) * 2.0;
        vec2 sv = clamp(0.5 + p * ($factor) * 0.5, 0.0, 1.0);
        color = mix(color, texture(uTexture, epCropUv(sv)).rgb, min(1.0, abs(k) * 3.0));
        """,
    )
}
