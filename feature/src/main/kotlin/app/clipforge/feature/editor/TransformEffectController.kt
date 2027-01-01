package app.clipforge.feature.editor

import app.clipforge.core.model.audio.AutoDuck
import app.clipforge.core.model.command.AddEffectCommand
import app.clipforge.core.model.command.AddKeyframeCommand
import app.clipforge.core.model.command.CompositeCommand
import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.command.RemoveEffectCommand
import app.clipforge.core.model.command.SetTransformCommand
import app.clipforge.core.model.command.SetVolumeKeyframesCommand
import app.clipforge.core.model.effects.EffectMath
import app.clipforge.core.model.feature.EffectParameterSchema
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.timeline.TimelineRenderPlan

/**
 * Phase 1.3 extraction: the transform / filter-preset / auto-duck orchestration that used to
 * live in EditorViewModel. Pure command assembly over the session's live state — every mutator
 * lands through [edits] (the ONE track-lock-gated path) exactly as before; the
 * ViewModel's public API delegates 1:1 so the UI call sites are unchanged.
 */
internal class TransformEffectController(
    private val session: EditorSessionAccess,
    private val edits: EditorEditCommands,
    private val selection: EditorSelectionAccess,
    private val playback: EditorPlaybackAccess,
    private val inspector: TimelineSelectionInspector,
    private val cancelTransient: () -> Unit,
) {

    /**
     * Releasing a STATIC transform slider while the clip's property is already keyframed had NO
     * visible effect — the keyframe curve at the playhead immediately overrides the committed
     * static value. This lands the static transform AND a keyframe at the playhead for every
     * animated transform property, as ONE undoable composite.
     */
    fun commitTransformWithKeyframes(transform: Transform) {
        val sel = selection.selectedClip() ?: return
        val animated = inspector.keyframesOf(selection.selectedClip())
            .map { it.property }
            .toSet()
            .intersect(
                setOf(
                    Keyframe.KeyframeProperty.POSITION_X,
                    Keyframe.KeyframeProperty.POSITION_Y,
                    Keyframe.KeyframeProperty.SCALE,
                    Keyframe.KeyframeProperty.ROTATION,
                    Keyframe.KeyframeProperty.OPACITY,
                )
            )
        val commands = mutableListOf<EditingCommand>(SetTransformCommand(sel.id, transform))
        // Video / still clips and PiP images carry transform keyframes (ClipKeyframes).
        if (app.clipforge.core.model.animation.ClipKeyframes.supports(sel)) {
            val localUs = (playback.currentPositionUs() - sel.timelineStartUs)
                .coerceIn(0L, sel.durationOnTimelineUs)
            for (prop in animated) {
                val value = when (prop) {
                    Keyframe.KeyframeProperty.POSITION_X -> transform.positionX.toDouble()
                    Keyframe.KeyframeProperty.POSITION_Y -> transform.positionY.toDouble()
                    Keyframe.KeyframeProperty.SCALE -> transform.scale.toDouble()
                    Keyframe.KeyframeProperty.ROTATION -> transform.rotationDegrees.toDouble()
                    Keyframe.KeyframeProperty.OPACITY -> transform.opacity.toDouble()
                    else -> continue
                }
                commands += AddKeyframeCommand(sel.id, Keyframe(prop, localUs, value))
            }
        }
        // End the gesture (clears the live preview override) and land the
        // whole release as ONE undo entry.
        cancelTransient()
        edits.edit(CompositeCommand("set transform (+ keyframes at playhead)", commands))
    }

    /**
     * Cinematic filter presets (EffectMath.filterPresets): one tap REPLACES the clip's five
     * color controls (brightness/contrast/saturation/temperature/tint) with the preset's
     * bundle as ONE undoable composite command.
     */
    fun applyFilterPreset(preset: EffectMath.FilterPreset) {
        val sel = selection.selectedClip() ?: return
        val project = session.currentProject() ?: return
        // Presets drive every effect with a single "intensity" parameter (the five color
        // controls and the looks); applying one REPLACES those on the clip.
        val presetTypes = EffectMath.presetCapableTypeIds
        val existing = project.effects.filter { fx ->
            fx.typeId in presetTypes && fx.id in sel.effectIds
        }
        val commands = mutableListOf<EditingCommand>()
        existing.forEach { fx -> commands += RemoveEffectCommand(fx.id, sel.id) }
        preset.parameters.forEach { (key, value) ->
            val typeId = "effect.$key"
            val defaults = inspector.defaultParamsFor(typeId)
            commands += AddEffectCommand(
                effect = EffectInstance(
                    id = "fx-${java.util.UUID.randomUUID()}-${key}",
                    typeId = typeId,
                    parameters = defaults + ("intensity" to value),
                ),
                clipId = sel.id,
            )
        }
        if (commands.isEmpty()) return
        edits.edit(
            if (commands.size == 1) commands.first()
            else CompositeCommand("filter preset ${preset.displayName}", commands),
        )
    }

    /** Which filter preset (if any) currently matches the clip's color effects. */
    fun activeFilterPresetId(): String? {
        val sel = selection.selectedClip() ?: return null
        val project = session.currentProject() ?: return null
        // M24: only preset-capable types take part in matching; the intensity is read
        // through the shared schema helper ("intensity", legacy "amount" — not "value",
        // which made every colorgraded clip look "Neutral"); duplicate types bail out instead of
        // silently keeping the last one.
        val grouped = project.effects
            .filter { it.enabled && it.id in sel.effectIds && it.typeId in EffectMath.presetCapableTypeIds }
            .groupBy { it.typeId }
        if (grouped.values.any { it.size > 1 }) return null
        val byType = grouped.mapValues { (_, fx) -> EffectParameterSchema.intensityOf(fx.single()) }
        EffectMath.filterPresets.forEach { preset ->
            val entries = preset.parameters.entries.toList()
            if (entries.isEmpty()) {
                if (byType.values.all { kotlin.math.abs(it) < 0.005 }) return preset.id
                return@forEach
            }
            val allMatch = entries.all { (key, value) ->
                val v = byType["effect.$key"]
                v != null && kotlin.math.abs(v - value) < 0.005
            }
            // The preset must also be COMPLETE: none of the other color
            // controls carry a non-neutral value it does not define.
            val extrasOk = byType.all { (typeId, v) ->
                val key = typeId.removePrefix("effect.")
                preset.parameters.containsKey(key) || kotlin.math.abs(v) < 0.005
            }
            if (allMatch && extrasOk) return preset.id
        }
        return null
    }

    /**
     * Auto-duck: generates the duck envelope for the SELECTED music clip under every other
     * audible clip (voices, video-with-audio — [AutoDuck.voiceSpans]) and REPLACES the clip's
     * VOLUME keyframes with it, as ONE undoable command.
     */
    fun autoDuckSelectedMusic() {
        val sel = selection.selectedClip() as? app.clipforge.core.model.project.AudioClip ?: return
        val project = session.currentProject() ?: return
        val plan = TimelineRenderPlan.fromProject(project)
        val keyframes = AutoDuck.volumeKeyframes(
            musicStartUs = sel.timelineStartUs,
            musicDurationUs = sel.durationOnTimelineUs,
            voiceSpansUs = AutoDuck.voiceSpans(project, plan, sel.id),
        )
        edits.edit(SetVolumeKeyframesCommand(sel.id, keyframes))
    }
}
