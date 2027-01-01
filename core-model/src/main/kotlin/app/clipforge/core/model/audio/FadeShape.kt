package app.clipforge.core.model.audio

import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/**
 * The gain curve of an audio fade. [LINEAR] is the original behaviour (and the default when a
 * clip stores no shape); the others are the classic crossfade and fade curves. Every curve maps
 * 0 -> silence and 1 -> unity, and is evaluated by the one [app.clipforge.core.model.audio] gain
 * path that preview and export share.
 */
enum class FadeShape {
    LINEAR,
    /** sin(t * pi / 2): two clips fading across each other keep a constant summed power. */
    EQUAL_POWER,
    /** 10^(-40 dB * (1 - t)): slow start, fast arrival — a "cinematic" fade. */
    EXPONENTIAL,
    /** Fast start, slow arrival (the inverse of [EXPONENTIAL]). */
    LOGARITHMIC,
    ;

    /** Gain 0..1 at [t] in 0..1 along the fade. */
    fun gainAt(t: Double): Double {
        val x = t.coerceIn(0.0, 1.0)
        return when (this) {
            LINEAR -> x
            EQUAL_POWER -> sin(x * PI / 2.0)
            EXPONENTIAL -> (10.0.pow(-2.0 * (1.0 - x)) - 10.0.pow(-2.0)) / (1.0 - 10.0.pow(-2.0))
            LOGARITHMIC -> (1.0 - 10.0.pow(-2.0 * x)) / (1.0 - 10.0.pow(-2.0))
        }
    }

    companion object {
        /** The stored name (an unknown or null value is [LINEAR], so older files read unchanged). */
        fun decode(name: String?): FadeShape = entries.firstOrNull { it.name == name } ?: LINEAR
    }
}
