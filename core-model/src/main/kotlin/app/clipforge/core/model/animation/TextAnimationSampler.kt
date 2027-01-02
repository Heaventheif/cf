package app.clipforge.core.model.animation

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Samples a [TextAnimation.Settings] at one clip-local instant: the entrance eases in over its
 * duration, the exit runs backwards over the last part, the loop adds on top. RenderScene calls
 * this for preview and export alike; nothing here reads the text itself.
 */
object TextAnimationSampler {

    /** The animation at [relUs] into a clip of [durationUs]. */
    fun sampleAt(settings: TextAnimation.Settings?, relUs: Long, durationUs: Long): TextAnimation.Sample {
        val s = settings ?: return TextAnimation.Sample()
        if (!TextAnimation.isActive(s)) return TextAnimation.Sample()
        val t = relUs.coerceIn(0L, durationUs.coerceAtLeast(1L))
        var sample = entranceSample(s.entrance, t, s.inDurationUs)
        sample = sample.merge(exitSample(s.exit, durationUs - t, s.outDurationUs))
        sample = sample.merge(loopSample(s.loop, t, s.loopSpeed))
        return sample
    }
    private fun entranceSample(kind: TextAnimation.Entrance, elapsedUs: Long, durationUs: Long): TextAnimation.Sample {
        if (kind == TextAnimation.Entrance.NONE || durationUs <= 0L) return TextAnimation.Sample()
        val p = (elapsedUs.toDouble() / durationUs).coerceIn(0.0, 1.0)
        return when (kind) {
            TextAnimation.Entrance.FADE -> TextAnimation.Sample(opacity = p)
            TextAnimation.Entrance.SLIDE -> TextAnimation.Sample(opacity = p, offsetY = -(1.0 - easeOut(p)) * 0.15)
            TextAnimation.Entrance.ZOOM -> TextAnimation.Sample(opacity = p, scale = 0.6 + 0.4 * easeOut(p))
            TextAnimation.Entrance.POP -> TextAnimation.Sample(opacity = p.coerceIn(0.0, 0.3) / 0.3, scale = popScale(p))
            TextAnimation.Entrance.BOUNCE ->
                TextAnimation.Sample(opacity = p.coerceIn(0.0, 0.2) / 0.2, offsetY = -bounceHeight(p) * 0.15)
            TextAnimation.Entrance.ROTATE -> TextAnimation.Sample(opacity = p, rotationDegrees = (1.0 - easeOut(p)) * -25.0)
            TextAnimation.Entrance.FLIP -> TextAnimation.Sample(opacity = p, scaleX = easeOut(p))
            TextAnimation.Entrance.TYPEWRITER -> TextAnimation.Sample(visibleFraction = fraction(p))
            TextAnimation.Entrance.BLUR -> TextAnimation.Sample(opacity = p, scale = 1.0 + (1.0 - easeOut(p)) * 0.08)
            TextAnimation.Entrance.TRACKING -> TextAnimation.Sample(opacity = p, scaleX = 0.6 + 0.4 * easeOut(p))
            TextAnimation.Entrance.NONE -> TextAnimation.Sample()
        }
    }

    private fun exitSample(kind: TextAnimation.Exit, remainingUs: Long, durationUs: Long): TextAnimation.Sample {
        if (kind == TextAnimation.Exit.NONE || durationUs <= 0L) return TextAnimation.Sample()
        val p = (1.0 - remainingUs.toDouble() / durationUs).coerceIn(0.0, 1.0)    // 0 → 1 as the clip ends
        return when (kind) {
            TextAnimation.Exit.FADE -> TextAnimation.Sample(opacity = 1.0 - p)
            TextAnimation.Exit.SLIDE -> TextAnimation.Sample(opacity = 1.0 - p, offsetY = -(easeIn(p)) * 0.15)
            TextAnimation.Exit.ZOOM -> TextAnimation.Sample(opacity = 1.0 - p, scale = 1.0 + easeIn(p) * 0.5)
            TextAnimation.Exit.POP -> TextAnimation.Sample(opacity = (1.0 - p).coerceIn(0.0, 0.3) / 0.3, scale = 1.0 + easeIn(p) * 0.3)
            TextAnimation.Exit.BOUNCE ->
                TextAnimation.Sample(
                    opacity = (1.0 - p).coerceIn(0.0, 0.2) / 0.2,
                    offsetY = -bounceHeight(1.0 - p) * 0.15,
                )
            TextAnimation.Exit.ROTATE -> TextAnimation.Sample(opacity = 1.0 - p, rotationDegrees = easeIn(p) * 25.0)
            TextAnimation.Exit.FLIP -> TextAnimation.Sample(opacity = 1.0 - p, scaleX = 1.0 - easeIn(p))
            TextAnimation.Exit.TYPEWRITER -> TextAnimation.Sample(visibleFraction = fraction(1.0 - p))
            TextAnimation.Exit.BLUR -> TextAnimation.Sample(opacity = 1.0 - p, scale = 1.0 + easeIn(p) * 0.08)
            TextAnimation.Exit.NONE -> TextAnimation.Sample()
        }
    }

    private fun loopSample(kind: TextAnimation.Loop, tUs: Long, speed: Double): TextAnimation.Sample {
        val w = 2.0 * PI * (tUs / 1_000_000.0) * speed.coerceIn(0.25, 4.0)
        val s = sin(w)
        val c = cos(w)
        val step60 = floor(tUs / 60_000.0)
        val step80 = floor(tUs / 80_000.0)
        val step120 = floor(tUs / 120_000.0)
        return when (kind) {
            TextAnimation.Loop.FLOAT -> TextAnimation.Sample(offsetY = s * 0.015)
            TextAnimation.Loop.WAVE -> TextAnimation.Sample(offsetY = sin(w * 2.0) * 0.01, rotationDegrees = c * 2.0)
            TextAnimation.Loop.PULSE -> TextAnimation.Sample(scale = 1.0 + 0.04 * s)
            TextAnimation.Loop.SWING -> TextAnimation.Sample(rotationDegrees = s * 4.0)
            TextAnimation.Loop.WOBBLE -> TextAnimation.Sample(rotationDegrees = sin(w * 1.7) * 3.0, offsetX = c * 0.01)
            TextAnimation.Loop.SHAKE -> TextAnimation.Sample(
                offsetX = (hash(step60, 1.0) - 0.5) * 0.02,
                offsetY = (hash(step60, 2.0) - 0.5) * 0.02,
            )
            TextAnimation.Loop.BREATHING -> TextAnimation.Sample(scale = 1.0 + 0.03 * s, opacity = 0.9 + 0.1 * (0.5 + 0.5 * s))
            TextAnimation.Loop.FLICKER -> TextAnimation.Sample(opacity = if (hash(step80, 3.0) < 0.25) 0.4 else 1.0)
            TextAnimation.Loop.GLITCH -> TextAnimation.Sample(
                offsetX = (hash(step120, 4.0) - 0.5) * 0.04,
                offsetY = (hash(step120, 5.0) - 0.5) * 0.01,
            )
            TextAnimation.Loop.BOUNCE -> TextAnimation.Sample(offsetY = -abs(s) * 0.03)
            TextAnimation.Loop.ROTATE -> TextAnimation.Sample(rotationDegrees = sin(w * 0.5) * 6.0)
            TextAnimation.Loop.NONE -> TextAnimation.Sample()
        }
    }

    /** A whole-text fraction is "no limit" (null) so the resting sample is the plain identity. */
    private fun fraction(p: Double): Double? = when {
        p >= 1.0 -> null
        else -> p.coerceAtLeast(0.0)
    }

    private fun easeOut(p: Double) = 1.0 - (1.0 - p) * (1.0 - p)
    private fun easeIn(p: Double) = p * p

    /** Overshoot: grows past 1 and settles (back-out). */
    private fun popScale(p: Double): Double {
        val c1 = 1.70158
        val q = p - 1.0
        return 0.3 + 0.7 * (1.0 + (c1 + 1.0) * q * q * q + c1 * q * q)
    }

    /** Bounce height: two diminishing hops across the entrance. */
    private fun bounceHeight(p: Double): Double {
        val h1 = sin(p * PI / 0.6).coerceAtLeast(0.0) * (1.0 - p)
        val h2 = sin((p - 0.6) * PI / 0.4).coerceAtLeast(0.0) * 0.4 * (1.0 - p)
        return h1 + h2
    }

    private fun hash(step: Double, seed: Double): Double {
        val v = sin(step * 12.9898 + seed * 78.233) * 43758.5453
        return v - floor(v)
    }
}
