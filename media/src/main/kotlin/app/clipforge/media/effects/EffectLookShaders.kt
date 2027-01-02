package app.clipforge.media.effects

import app.clipforge.core.model.effects.EffectLooks
import java.util.Locale

/** GLSL of the cinematic looks: the shared recipe data baked into literals (one definition). */
object EffectLookShaders {

    /** Looks: the recipe data baked into GLSL — the CPU twin evaluates the SAME numbers. */
    fun look(typeId: String, u: String): String {
        val r = EffectLooks.lookFor(typeId) ?: error("$typeId is not a look")
        fun v(x: Double) = String.format(Locale.ROOT, "%.6f", x)
        fun vec3(x: Double, y: Double, z: Double) = "vec3(${v(x)}, ${v(y)}, ${v(z)})"
        val lift = EffectLooks.LIFT_COLOR
        return glslBlock(
        """
            float i = clamp($u, 0.0, 1.0);
            float l = epLuma(color);
            vec3 tint = mix(${vec3(r.shadow.x, r.shadow.y, r.shadow.z)},
            ${vec3(r.highlight.x, r.highlight.y, r.highlight.z)},
            smoothstep(0.15, 0.85, l));
            vec3 c = color + tint * i;
            c *= mix(vec3(1.0), ${vec3(r.multiply.x, r.multiply.y, r.multiply.z)}, i);
            float sat = 1.0 + ${v(r.saturation)} * i;
            float l2 = epLuma(c);
            c = vec3(l2) + (c - vec3(l2)) * sat;
            float lift = ${v(r.lift)} * i;
            c = c * (1.0 - lift) + ${vec3(lift.x, lift.y, lift.z)} * lift;
            c = (c - 0.5) * (1.0 + ${v(r.contrast)} * i) + 0.5;
            color = clamp(c, 0.0, 1.0) * exp2(${v(r.exposure)} * i);
        """,
    )
    }

}
