package app.clipforge.media.rendering.gl.multipass

import app.clipforge.core.model.project.EffectInstance

/**
 * The effects the composition shader leaves to multi-pass pre-passes instead of its single-pass
 * body. [handles] decides per effect type; the pre-pass removes the effect from the layer it hands
 * to the composition, so the shader never applies it a second time.
 */
internal object MultiPassEffects {
    /** The original blur: a real separable Gaussian now, in preview and in the GL export alike. */
    const val BLUR = "effect.blur"

    private val HANDLED = setOf(BLUR)

    /**
     * Largest blur as a fraction of the shorter side of the layer texture (about 43 texels at
     * 1080p).
     */
    private const val MAX_RADIUS_FRACTION = 0.04

    fun handles(typeId: String): Boolean = typeId in HANDLED

    /** The first effect of [effects] a pre-pass handles, or null. */
    fun <T> firstHandled(effects: List<T>, typeId: (T) -> String): T? = effects.firstOrNull {
        handles(typeId(it))
    }

    /**
     * The effect of a layer's list a pre-pass applies, or null: the first ENABLED one it handles.
     * A disabled effect never triggers a pre-pass (the composition shader skips it as well).
     */
    fun applied(effects: List<EffectInstance>): EffectInstance? =
        effects.firstOrNull { it.enabled && handles(it.typeId) }

    /** Blur radius in texels of a [texW] x [texH] layer texture for an effect intensity in 0..1. */
    fun radiusTexels(intensity: Double, texW: Int, texH: Int): Float {
        val shorterSide = maxOf(1, minOf(texW, texH))
        // A non-finite intensity (a damaged parameter) blurs at the maximum rather than not at all.
        val level = if (intensity.isFinite()) intensity.coerceIn(0.0, 1.0) else 1.0
        return (level * MAX_RADIUS_FRACTION * shorterSide).toFloat()
    }
}
