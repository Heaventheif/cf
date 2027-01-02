package app.clipforge.media.audio

import app.clipforge.core.model.audio.AudioEffectSchema
import app.clipforge.core.model.project.Clip
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.EditorProject

/**
 * THE one resolver from a clip to its AUDIO effects (in the clip's order, video effects left
 * out). Both the export mix plan and the preview source list go through it, so the two engines
 * render the same chain for the same clip by construction.
 */
object AudioEffectBinding {

    /** Audio effects of [clip] in the clip's own order; disabled ones included (the chain skips them). */
    fun effectsFor(project: EditorProject, clip: Clip): List<EffectInstance> =
        project.effectsInClipOrder(clip).filter { AudioEffectSchema.isKnown(it.typeId) }
}
