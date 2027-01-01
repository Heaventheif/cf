package app.clipforge.media.effects

/**
 * GLSL bodies of the position-dependent texture effects (film grain, scanlines, light leak).
 * They read only the pixel's own color plus its framebuffer / layer position. [u] is the
 * intensity uniform.
 */
object EffectOverlayShaders {

    internal fun grain(u: String): String =
        glslBlock(
        """
            float n = epHash(floor(gl_FragCoord.xy)) - 0.5;
            color += n * 0.25 * clamp($u, 0.0, 1.0) * (1.0 - 0.5 * epLuma(color));
        """,
    )

    internal fun scanlines(u: String): String =
        glslBlock(
        """
            float line = 0.5 + 0.5 * sin(gl_FragCoord.y * 3.14159265);
            color *= 1.0 - clamp($u, 0.0, 1.0) * 0.35 * (1.0 - line);
        """,
    )

    internal fun lightleak(u: String): String =
        glslBlock(
        """
            float k = clamp($u, 0.0, 1.0);
            float warm = smoothstep(0.2, 1.2, vUV.x * 0.8 + (1.0 - vUV.y) * 0.9);
            float cool = smoothstep(0.6, 1.4, (1.0 - vUV.x) * 0.9 + vUV.y * 0.7);
            color += (vec3(1.0, 0.55, 0.25) * warm * 0.45 + vec3(0.35, 0.55, 1.0) * cool * 0.18) * k;
        """,
    )
}
