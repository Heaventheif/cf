package app.clipforge.media.effects

/**
 * GLSL bodies of the color remaps (sepia, grayscale, invert, duotone): formula-for-formula the
 * CPU twins in app.clipforge.core.model.effects.EffectColorMath. [u] is the intensity uniform.
 */
object EffectColorShaders {

    internal fun sepia(u: String): String =
        glslBlock(
        """
            vec3 s = vec3(dot(color, vec3(0.393, 0.769, 0.189)),
            dot(color, vec3(0.349, 0.686, 0.168)),
            dot(color, vec3(0.272, 0.534, 0.131)));
            color = mix(color, clamp(s, 0.0, 1.0), clamp($u, 0.0, 1.0));
        """,
    )

    internal fun grayscale(u: String): String =
        "color = mix(color, vec3(dot(color, vec3(0.299, 0.587, 0.114))), clamp($u, 0.0, 1.0));\n"

    internal fun invert(u: String): String =
        "color = mix(color, vec3(1.0) - clamp(color, 0.0, 1.0), clamp($u, 0.0, 1.0));\n"

    internal fun duotone(u: String): String =
        glslBlock(
        """
            float t = smoothstep(0.0, 1.0, epLuma(color));
            vec3 d = vec3(0.10 + 0.90 * t, 0.02 + 0.84 * t, 0.22 - 0.67 * t);
            color = mix(color, d, clamp($u, 0.0, 1.0));
        """,
    )
}
