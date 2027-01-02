package app.clipforge.core.model.command

import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.animation.KeyframeEvaluator

/**
 * Shared keyframe-boundary math (Phase 0 fix): the ONE place that interpolates a property's
 * keyframe curve at a cut point and synthesizes the boundary [Keyframe] holding that value.
 *
 * Used by TrimClipCommand (start-trim boundary at t=0) and SplitClipCommand (split boundary
 * at the cut on BOTH halves) so cutting/trimming between two keyframes never flattens or
 * jumps the animation curve.
 */
internal object KeyframeBoundary {

    /**
     * Value of one property's time-SORTED keyframes at [timeUs]: the evaluator's answer for
     * that instant (clamped outside the range, eased by the NEXT keyframe). The math lives in
     * [KeyframeEvaluator] alone — this module owns both, so nothing is duplicated here.
     */
    fun interpolate(sorted: List<Keyframe>, timeUs: Long): Double {
        val property = sorted.first().property
        return KeyframeEvaluator.evaluate(sorted, property, timeUs, Double.NaN)
    }

    /**
     * ONE boundary keyframe at [timeUs] holding the curve's interpolated value there. Its own
     * interpolation is never read when it ends a segment (the evaluator eases a segment by its
     * NEXT keyframe), so LINEAR is a placeholder.
     */
    fun keyframeAt(property: Keyframe.KeyframeProperty, timeUs: Long, sorted: List<Keyframe>): Keyframe =
        Keyframe(
            property = property,
            timeUs = timeUs,
            value = interpolate(sorted, timeUs),
            interpolation = Keyframe.Interpolation.LINEAR,
        )

    /**
     * A boundary keyframe PLACED at [placeAtUs] holding the curve's value sampled at
     * [sampleAtUs] (two DIFFERENT times: a trim/split cut re-bases the time axis — the value
     * comes from the cut's position on the OLD axis, but the synthesized keyframe must sit at
     * the NEW axis's origin). The old single-argument call sampled at 0 on the old axis and
     * started the trimmed/spliced half at the curve's START value instead of the cut value.
     */
    fun keyframeAt(
        property: Keyframe.KeyframeProperty,
        placeAtUs: Long,
        sampleAtUs: Long,
        sorted: List<Keyframe>,
    ): Keyframe = keyframeAt(property, placeAtUs, sorted).copy(value = interpolate(sorted, sampleAtUs))
}
