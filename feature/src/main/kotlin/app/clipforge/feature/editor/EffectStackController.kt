package app.clipforge.feature.editor

import app.clipforge.core.model.command.AddEffectCommand
import app.clipforge.core.model.command.AddEffectKeyframeCommand
import app.clipforge.core.model.command.AddKeyframeCommand
import app.clipforge.core.model.command.RemoveEffectCommand
import app.clipforge.core.model.command.RemoveEffectKeyframeCommand
import app.clipforge.core.model.command.RemoveKeyframeCommand
import app.clipforge.core.model.command.ReorderEffectCommand
import app.clipforge.core.model.command.SetEffectEnabledCommand
import app.clipforge.core.model.command.SetEffectParameterCommand
import app.clipforge.core.model.command.UpdateEffectKeyframeCommand
import app.clipforge.core.model.command.UpdateKeyframeCommand
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.Keyframe

/**
 * EffectStackController: the effects / keyframes / effect-keyframes slice of
 * EditorViewModel. Owns NO state — every query reads the current project through the session
 * contract, every mutation goes through [edits] (the single gated path). The
 * ViewModel keeps its public surface unchanged by delegating here.
 */
internal class EffectStackController(
    private val session: EditorSessionAccess,
    private val edits: EditorEditCommands,
    private val selection: EditorSelectionAccess,
    private val playback: EditorPlaybackAccess,
    private val inspector: TimelineSelectionInspector,
) {

    /** Adds (or re-adds) an effect on the selected clip. */
    fun addEffect(typeId: String) {
        val sel = selection.selectedClip() ?: return
        edits.edit(
            AddEffectCommand(
                effect = EffectInstance(
                    id = "fx-${java.util.UUID.randomUUID()}",
                    typeId = typeId,
                    parameters = inspector.defaultParamsFor(typeId),
                ),
                clipId = sel.id,
            ),
        )
    }

    fun setEffectParameter(effectInstanceId: String, key: String, value: Double) {
        edits.edit(SetEffectParameterCommand(effectInstanceId, key, value))
    }

    /** The selected clip's effect stack for the Effects panel (live values + schema ranges). */
    fun selectedClipEffects(): List<EffectUi> {
        val sel = selection.selectedClip() ?: return emptyList()
        val p = session.currentProject() ?: return emptyList()
        return inspector.effectUis(p, sel)
    }

    /** The selected clip's AUDIO effect stack for the audio section (same commands, own schema). */
    fun selectedAudioEffects(): List<EffectUi> {
        val sel = selection.selectedClip() ?: return emptyList()
        val p = session.currentProject() ?: return emptyList()
        return inspector.audioEffectUis(p, sel)
    }

    /** Enables/disables an effect on the selected clip (undoable). */
    fun setEffectEnabled(effectInstanceId: String, enabled: Boolean) {
        edits.edit(SetEffectEnabledCommand(effectInstanceId, enabled))
    }

    /** Removes an effect from the selected clip (undoable). */
    fun removeEffect(effectInstanceId: String) {
        val sel = selection.selectedClip() ?: return
        edits.edit(RemoveEffectCommand(effectInstanceId, sel.id))
    }

    /** Moves an effect up/down in the selected clip's stack (undoable). */
    fun moveEffect(effectInstanceId: String, up: Boolean) {
        val sel = selection.selectedClip() ?: return
        edits.edit(ReorderEffectCommand(effectInstanceId, sel.id, up))
    }

    /** Session clipboard of copied effect settings (parameters + keyframes); never persisted. */
    private var clipboard: EffectInstance? = null

    /** Duplicates an effect on its clip (same type, parameters and keyframes; undoable). */
    fun duplicateEffect(effectInstanceId: String) {
        edits.edit(app.clipforge.core.model.command.DuplicateEffectCommand(effectInstanceId))
    }

    /** Remembers the settings of [effectInstanceId] for a later paste. */
    fun copyEffectSettings(effectInstanceId: String) {
        clipboard = session.currentProject()?.effects?.firstOrNull { it.id == effectInstanceId }
    }

    /** True when a paste has a source and [targetEffectId] exists on the selected clip. */
    fun canPasteEffectSettings(targetEffectId: String): Boolean =
        clipboard != null && selectedClipEffects().any { it.id == targetEffectId }

    /** Pastes the copied parameters and keyframes onto [targetEffectId] (undoable). */
    fun pasteEffectSettings(targetEffectId: String) {
        val source = clipboard ?: return
        edits.edit(
            app.clipforge.core.model.command.PasteEffectSettingsCommand(
                targetEffectId, source.parameters, source.keyframes,
            ),
        )
    }

    // --- Transform keyframes (add/remove/update on the selected clip) ---

    /**
     * Adds (or replaces) a keyframe on the selected clip at the playhead: the property's CURRENT
     * sampled value is baked in, so the visual state does not jump when the keyframe is added.
     */
    fun addKeyframeAtPlayhead(property: Keyframe.KeyframeProperty) {
        val clip = selection.selectedClip() ?: return
        // Video and still clips on a video track AND PiP images on an overlay track carry
        // transform keyframes (ClipKeyframes); text and audio clips do not.
        if (!app.clipforge.core.model.animation.ClipKeyframes.supports(clip)) return
        val localUs = (playback.currentPositionUs() - clip.timelineStartUs)
            .coerceIn(0L, clip.durationOnTimelineUs)
        val sampled = app.clipforge.core.model.animation.KeyframeEvaluator.sampleTransform(
            app.clipforge.core.model.animation.ClipKeyframes.of(clip), clip.transform, localUs,
        )
        val value = keyframeBakeValue(property, sampled) ?: return
        edits.edit(AddKeyframeCommand(clip.id, Keyframe(property, localUs, value)))
    }

    fun removeKeyframe(clipId: String, keyframe: Keyframe) {
        edits.edit(RemoveKeyframeCommand(clipId, keyframe))
    }

    /** Edits an existing keyframe's value and/or time in place. */
    fun updateKeyframe(clipId: String, old: Keyframe, new: Keyframe) {
        edits.edit(UpdateKeyframeCommand(clipId, old, new))
    }

    /** Keyframes of the selected clip, exposed to the panel. */
    fun selectedClipKeyframes(): List<Keyframe> = inspector.keyframesOf(selection.selectedClip())

    // --- Effect-intensity keyframes — timeUs is CLIP-LOCAL ---

    /** Adds an intensity keyframe at the playhead for one effect instance. */
    fun addEffectKeyframeAtPlayhead(effectInstanceId: String) {
        val p = session.currentProject() ?: return
        val fx = p.effects.firstOrNull { it.id == effectInstanceId } ?: return
        val clip = selection.selectedClip() ?: return
        val localUs = (playback.currentPositionUs() - clip.timelineStartUs)
            .coerceIn(0L, clip.durationOnTimelineUs)
        // Bake the effect's CURRENT static intensity so adding the keyframe does not change what
        // the preview shows right now.
        val value = app.clipforge.core.model.feature.EffectParameterSchema.paramOf(fx, "intensity")
            ?: app.clipforge.core.model.feature.EffectParameterSchema.intensityOf(fx)
        edits.edit(
            AddEffectKeyframeCommand(
                fx.id,
                Keyframe(Keyframe.KeyframeProperty.EFFECT_INTENSITY, localUs, value),
            ),
        )
    }

    fun removeEffectKeyframe(effectInstanceId: String, timeUs: Long) {
        edits.edit(RemoveEffectKeyframeCommand(effectInstanceId, timeUs))
    }

    fun updateEffectKeyframe(effectInstanceId: String, oldTimeUs: Long, new: Keyframe) {
        edits.edit(UpdateEffectKeyframeCommand(effectInstanceId, oldTimeUs, new))
    }

    /** Intensity keyframes of one effect instance on the selected clip. */
    fun effectKeyframes(effectInstanceId: String): List<Keyframe> =
        inspector.effectKeyframes(session.currentProject(), effectInstanceId)

    /**
     * The transform SAMPLED at the playhead: keyframed properties evaluate at the playhead, the
     * rest fall back to the static transform. The panel sliders start from these values.
     */
    fun sampledTransform(): app.clipforge.core.model.project.Transform? =
        inspector.sampledTransform(selection.selectedClip(), playback.currentPositionUs())
}
