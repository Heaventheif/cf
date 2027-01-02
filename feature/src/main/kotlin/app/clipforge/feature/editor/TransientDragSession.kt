package app.clipforge.feature.editor

import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.command.SetEffectParameterCommand
import app.clipforge.core.model.command.SetTransformCommand
import app.clipforge.core.model.command.SetVolumeCommand
import app.clipforge.core.model.rendering.TransientOverride

/**
 * TransientDragSession: the PURE coordinator of ONE live drag — "no blind sliders" as the
 * standard NLE pattern
 *
 * @param commitTransform optional keyframe-aware transform commit (P2.8): when the session's
 *   dragged clip has transform KEYFRAMES, the gesture must land through the caller's
 *   add-keyframe-at-playhead path — a plain SetTransformCommand would snap the dragged
 *   values back to the interpolated keyframe curve at the next render. Null (the default)
 *   keeps the plain command path.
 */
class TransientDragSession(
    private val push: (TransientOverride?) -> Unit,
    private val commit: (EditingCommand) -> Unit,
    private val commitTransform: ((clipId: String, transform: app.clipforge.core.model.project.Transform) -> Unit)? = null,
    /**
     * Mask/chroma commit hook: the Layers panel's live drag lands through the ViewModel's
     * extra-writing path (ClipExtrasEncoder + SetVideoClipExtraCommand, one undo entry).
     * Null keeps the plain command path.
     */
    private val commitExtra: (clipId: String, key: String, value: kotlinx.serialization.json.JsonElement?) -> Unit = { _, _, _ -> },
    /** Text-style commit hook (TextPanel): UpdateTextClipCommand with the live style. */
    private val commitTextStyle: (clipId: String, style: app.clipforge.core.model.project.TextStyle) -> Unit = { _, _ -> },
    /**
     * Transition-duration commit hook (TransitionsPanel): SetTransitionDurationCommand on the
     * transition of the dragged edge.
     */
    private val commitTransitionDuration: (isIncoming: Boolean, durationUs: Long) -> Unit = { _, _ -> },
) {

    /** The clip the current gesture targets (null = no gesture in flight). */
    var clipId: String? = null
        private set

    /** Last live values pushed (null until the first update of the gesture). */
    private var latest: TransientOverride? = null

    /**
     * Arms a gesture for [clipId]. A gesture for ANOTHER clip is cancelled first (selecting
     * another clip mid-drag must never commit the old one).
     */
    fun begin(clipId: String) {
        if (this.clipId != null && this.clipId != clipId) cancel()
        this.clipId = clipId
    }

    /**
     * Live drag values for [override.clipId]. Arms the gesture if needed (a slider has no explicit
     * begin callback); switching targets cancels the previous gesture — the old drag is dropped,
     * never silently committed.
     */
    fun update(override: TransientOverride) {
        if (clipId != null && clipId != override.clipId) cancel()
        clipId = override.clipId
        latest = override
        push(override)
    }

    /**
     * Ends the gesture: clears the override and dispatches exactly ONE command built from the last
     * live values. A gesture without live values (armed but never moved) commits nothing.
     * A TRANSFORM gesture with a keyframe-aware commit hook routes through it (P2.8: dragging a
     * keyframed clip must add/update keyframes at the playhead, not snap back).
     */
    fun commit() {
        val ov = latest
        if (ov == null) {
            clipId = null
            return
        }
        clipId = null
        latest = null
        push(null)
        val keyframeAware = commitTransform
        val draggedTransform = ov.transform
        when {
            keyframeAware != null && draggedTransform != null ->
                keyframeAware(ov.clipId, draggedTransform)
            ov.hasMask -> commitExtra(ov.clipId, "mask", ClipExtrasEncoder.mask(ov.mask))
            ov.hasChromaKey -> commitExtra(ov.clipId, "chromaKey", ClipExtrasEncoder.chromaKey(ov.chromaKey))
            ov.hasBackgroundRemoval -> commitExtra(
                ov.clipId,
                app.clipforge.core.model.rendering.BackgroundRemoval.EXTRA_KEY,
                ClipExtrasEncoder.backgroundRemoval(ov.backgroundRemoval),
            )
            ov.textStyle != null -> commitTextStyle(ov.clipId, ov.textStyle!!)
            ov.transitionDurationUs != null ->
                commitTransitionDuration(ov.transitionIsIncoming, ov.transitionDurationUs!!)
            else -> commit(buildCommand(ov))
        }
    }

    /** Drops the gesture without a command; the preview returns to the project state. */
    fun cancel() {
        if (clipId == null && latest == null) return
        clipId = null
        latest = null
        push(null)
    }

    /** The one existing command the gesture condenses into. */
    private fun buildCommand(ov: TransientOverride): EditingCommand {
        ov.transform?.let { return SetTransformCommand(ov.clipId, it) }
        ov.effectParams?.let { params ->
            val effectId = requireNotNull(ov.effectId) {
                "TransientOverride.effectParams require the effectId they belong to"
            }
            val (key, value) = params.entries.first()
            return SetEffectParameterCommand(effectId, key, value.toDouble())
        }
        ov.volume?.let { return SetVolumeCommand(ov.clipId, it.toDouble()) }
        throw IllegalArgumentException("empty TransientOverride cannot be committed")
    }
}
