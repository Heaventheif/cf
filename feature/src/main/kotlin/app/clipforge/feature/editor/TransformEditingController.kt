package app.clipforge.feature.editor

import app.clipforge.core.model.command.CompositeCommand
import app.clipforge.core.model.command.EditingCommand
import app.clipforge.core.model.command.RemoveKeyframeCommand
import app.clipforge.core.model.command.SetTransformCommand
import app.clipforge.core.model.command.SetVideoClipExtraCommand
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.rendering.BlendModes
import app.clipforge.core.model.rendering.ChromaKey
import app.clipforge.core.model.rendering.Masks

/**
 * TransformEditingController: static transform, blend mode, mask and chroma-key edits
 * of the selected clip.
 */
internal class TransformEditingController(
    private val inspector: TimelineSelectionInspector,
    private val edits: EditorEditCommands,
    private val selection: EditorSelectionAccess,
) {

    fun setTransform(transform: Transform) {
        val sel = selection.selectedClip() ?: return
        edits.edit(SetTransformCommand(sel.id, transform))
    }

    /**
     * M28: Reset clears the transform keyframes too. Setting only the static transform on
     * a keyframed clip had no visible effect — the curve kept overriding it at the playhead.
     */
    fun resetSelectedTransform(transform: Transform) {
        val sel = selection.selectedClip() ?: return
        val commands = mutableListOf<EditingCommand>(SetTransformCommand(sel.id, transform))
        inspector.keyframesOf(selection.selectedClip())
            .filter {
                it.property != Keyframe.KeyframeProperty.EFFECT_INTENSITY &&
                    it.property != Keyframe.KeyframeProperty.VOLUME
            }
            .forEach { commands += RemoveKeyframeCommand(sel.id, it) }
        edits.edit(
            if (commands.size == 1) commands.first()
            else CompositeCommand("reset transform", commands),
        )
    }

    fun setBlendMode(mode: BlendModes.BlendMode?) {
        val sel = selection.selectedClip() ?: return
        edits.edit(
            SetVideoClipExtraCommand(
                clipId = sel.id,
                key = "blendMode",
                value = ClipExtrasEncoder.blendMode(mode),
            ),
        )
    }

    fun selectedMask(): Masks.Mask? =
        Masks.decode(selection.selectedClip()?.extras?.get("mask"))

    fun selectedChromaKey(): ChromaKey.Settings? =
        ChromaKey.decode(selection.selectedClip()?.extras?.get("chromaKey"))

    fun updateMask(update: (Masks.Mask) -> Masks.Mask) {
        val current = selectedMask() ?: Masks.Mask(shape = Masks.Mask.Shape.RECTANGLE)
        setMask(update(current))
    }

    fun updateChromaKey(update: (ChromaKey.Settings) -> ChromaKey.Settings) {
        val current = selectedChromaKey() ?: ChromaKey.Settings()
        setChromaKey(update(current))
    }

    fun setMask(mask: Masks.Mask?) {
        val sel = selection.selectedClip() ?: return
        edits.edit(
            SetVideoClipExtraCommand(
                clipId = sel.id,
                key = "mask",
                value = ClipExtrasEncoder.mask(mask),
            ),
        )
    }

    fun setChromaKey(settings: ChromaKey.Settings?) {
        val sel = selection.selectedClip() ?: return
        edits.edit(
            SetVideoClipExtraCommand(
                clipId = sel.id,
                key = "chromaKey",
                value = ClipExtrasEncoder.chromaKey(settings),
            ),
        )
    }

    fun selectedBackgroundRemoval(): app.clipforge.core.model.rendering.BackgroundRemoval.Settings? =
        app.clipforge.core.model.rendering.BackgroundRemoval.decode(
            selection.selectedClip()?.extras?.get(app.clipforge.core.model.rendering.BackgroundRemoval.EXTRA_KEY),
        )

    /** Reads-modifies-writes the selected clip's background removal (one undo entry). */
    fun updateBackgroundRemoval(
        update: (app.clipforge.core.model.rendering.BackgroundRemoval.Settings) ->
            app.clipforge.core.model.rendering.BackgroundRemoval.Settings,
    ) {
        val current = selectedBackgroundRemoval()
            ?: app.clipforge.core.model.rendering.BackgroundRemoval.Settings()
        setBackgroundRemoval(update(current))
    }

    /** null switches the cutout off. */
    fun setBackgroundRemoval(
        settings: app.clipforge.core.model.rendering.BackgroundRemoval.Settings?,
    ) {
        val sel = selection.selectedClip() ?: return
        edits.edit(
            SetVideoClipExtraCommand(
                clipId = sel.id,
                key = app.clipforge.core.model.rendering.BackgroundRemoval.EXTRA_KEY,
                value = ClipExtrasEncoder.backgroundRemoval(settings),
            ),
        )
    }

    fun selectedBlendMode(): BlendModes.BlendMode? =
        inspector.blendModeOf(selection.selectedClip())
}
