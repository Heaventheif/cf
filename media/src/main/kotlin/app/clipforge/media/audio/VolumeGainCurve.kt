package app.clipforge.media.audio

import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.animation.KeyframeEvaluator
import kotlin.math.max
import kotlin.math.min

/**
 * THE one gain curve of every audio source, clip or contribution. fadeOut envelope — linear
 * 1→0 across [fadeOutUs] before the clip end;
 */
object VolumeGainCurve {

    /**
     * Gain at [relUs] microseconds INTO the clip (clip-local; negative or past-the-end callers
     * gate themselves — the value is still defined: fades clamp to 0, keyframes clamp to their
     * first/last value).
     */
    fun gainAt(
        relUs: Double,
        durationUs: Long,
        volume: Double,
        fadeInUs: Long,
        fadeOutUs: Long,
        volumeKeyframes: List<Keyframe>?,
        fadeShape: app.clipforge.core.model.audio.FadeShape = app.clipforge.core.model.audio.FadeShape.LINEAR,
    ): Double {
        val shape = fadeShape
        val fadeIn = if (fadeInUs > 0) shape.gainAt(min(1.0, relUs / fadeInUs)) else 1.0
        val fadeOut = if (fadeOutUs > 0) shape.gainAt(min(1.0, (durationUs - relUs) / fadeOutUs)) else 1.0
        val envelope = keyframeMultiplier(volumeKeyframes, relUs)
        // A non-finite volume comes from a hand-edited project file (JSON accepts NaN): treated
        // as unity, and a non-finite product (NaN reaches every summed sample otherwise) as
        // silence for this source instead of poisoning the whole mix.
        val safeVolume = if (volume.isFinite()) volume.coerceAtLeast(0.0) else 1.0
        val gain = safeVolume * max(0.0, fadeIn) * max(0.0, fadeOut) * envelope
        return if (gain.isFinite()) gain else 0.0
    }

    /**
     * The VOLUME-keyframe multiplier at clip-local [relUs]: 1.0 without keyframes, otherwise the
     * keyframe evaluation (clamped to 0..1 — the envelope attenuates; boosting happens through the
     * static volume).
     */
    fun keyframeMultiplier(volumeKeyframes: List<Keyframe>?, relUs: Double): Double {
        if (volumeKeyframes.isNullOrEmpty()) return 1.0
        val value = KeyframeEvaluator.evaluate(
            volumeKeyframes,
            Keyframe.KeyframeProperty.VOLUME,
            relUs.toLong(),
            fallback = 1.0,
        )
        return if (value.isFinite()) value.coerceIn(0.0, 1.0) else 1.0
    }
}
