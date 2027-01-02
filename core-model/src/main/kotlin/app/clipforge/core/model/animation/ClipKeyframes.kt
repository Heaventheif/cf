package app.clipforge.core.model.animation

import app.clipforge.core.model.project.Clip
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.VideoClip

/**
 * The transform keyframes of a clip, whichever clip type carries them.
 *
 * Two clip types can be animated: [VideoClip] (video and still clips on a video track) and
 * [OverlayClip] (a PiP image on an overlay track — ClipForge 3.2 "PiP animation"). Both store the
 * same clip-local [Keyframe] list and are sampled by the same [KeyframeEvaluator], so every reader
 * asks this object instead of casting to one clip type.
 *
 * The lists are returned as stored (the editing commands keep them time-sorted) and by reference:
 * [KeyframeEvaluator] caches its per-property index by list identity, so a copy per call would
 * defeat that cache on the render path.
 */
object ClipKeyframes {

    /** The properties a transform keyframe can animate (everything except intensity and volume). */
    val TRANSFORM_PROPERTIES: Set<Keyframe.KeyframeProperty> =
        setOf(
            Keyframe.KeyframeProperty.POSITION_X,
            Keyframe.KeyframeProperty.POSITION_Y,
            Keyframe.KeyframeProperty.SCALE,
            Keyframe.KeyframeProperty.ROTATION,
            Keyframe.KeyframeProperty.OPACITY,
        )

    /** True for the clip types whose transform can be animated. */
    fun supports(clip: Clip?): Boolean = clip is VideoClip || clip is OverlayClip

    /** The stored list, or null for a clip that has never been keyframed (also for other types). */
    fun raw(clip: Clip?): List<Keyframe>? =
        when (clip) {
            is VideoClip -> clip.keyframes
            is OverlayClip -> clip.keyframes
            else -> null
        }

    /** The stored list; empty for a static clip or a clip type without transform keyframes. */
    fun of(clip: Clip?): List<Keyframe> = raw(clip).orEmpty()

    /**
     * The same clip with its transform keyframes set to [keyframes]; other types come back
     * unchanged.
     */
    fun with(clip: Clip, keyframes: List<Keyframe>?): Clip =
        when (clip) {
            is VideoClip -> clip.copy(keyframes = keyframes)
            is OverlayClip -> clip.copy(keyframes = keyframes)
            else -> clip
        }

    /** True while at least one transform property of [clip] is keyframed. */
    fun animatesTransform(clip: Clip?): Boolean =
        of(clip).any { it.property in TRANSFORM_PROPERTIES }
}
