package app.clipforge.media.effects

/**
 * GLSL bodies of the tone remaps (exposure, gamma, vibrance, hue, posterize, threshold, toon):
 * formula-for-formula the CPU twins in app.clipforge.core.model.effects.EffectToneMath.
 * [u] is the name of the effect's intensity uniform.
 */
object EffectToneShaders {

    internal fun exposure(u: String): String =
        "color *= exp2(clamp($u, -1.0, 1.0) * 2.5);\n"

    internal fun gamma(u: String): String =
        glslBlock(
        """
            float g = exp2(-clamp($u, -1.0, 1.0));
            color = pow(clamp(color, 0.0, 1.0), vec3(g));
        """,
    )

    internal fun vibrance(u: String): String =
        glslBlock(
        """
            float sat = max(color.r, max(color.g, color.b)) - min(color.r, min(color.g, color.b));
            float s = 1.0 + $u * (1.0 - sat);
            float l = epLuma(color);
            color = vec3(l) + (color - vec3(l)) * s;
        """,
    )

    internal fun hue(u: String): String =
        glslBlock(
        """
            float ang = $u * 3.14159265;
            float cs = cos(ang);
            float sn = sin(ang);
            vec3 a = vec3(0.57735026);
            float d = (1.0 - cs) * dot(a, color);
            color = color * cs + a * d + cross(a, color) * sn;
        """,
    )

    internal fun posterize(u: String): String =
        glslBlock(
        """
            float pk = clamp($u, 0.0, 1.0);
            float n = mix(63.0, 2.0, pk);
            // Faded in over the first eighth: intensity 0 is an exact no-op (EffectToneMath.posterize).
            color = mix(color, floor(clamp(color, 0.0, 1.0) * n + 0.5) / n, min(1.0, pk * 8.0));
        """,
    )

    internal fun threshold(u: String): String =
        glslBlock(
        """
            float tk = clamp($u, 0.0, 1.0);
            float t = 0.05 + 0.90 * tk;
            // Faded in over the first eighth: intensity 0 is an exact no-op (EffectToneMath.threshold).
            color = mix(color, vec3(epLuma(color) >= t ? 1.0 : 0.0), min(1.0, tk * 8.0));
        """,
    )

    internal fun toon(u: String): String =
        glslBlock(
        """
            float k = clamp($u, 0.0, 1.0);
            float n = mix(12.0, 3.0, k);
            float l = epLuma(color);
            float q = floor(l * n + 0.5) / n;
            vec3 tint = l > 0.05 ? color / l : color;
            color = mix(color, tint * q, min(1.0, k * 2.0));
        """,
    )
}
