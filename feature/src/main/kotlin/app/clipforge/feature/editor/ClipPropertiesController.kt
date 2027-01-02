package app.clipforge.feature.editor

import app.clipforge.core.model.command.DetachAudioCommand
import app.clipforge.core.model.command.SetAudioClipMutedCommand
import app.clipforge.core.model.command.SetClipEnabledCommand
import app.clipforge.core.model.command.SetClipSpeedCommand
import app.clipforge.core.model.command.SetFadeCommand
import app.clipforge.core.model.command.SetTransitionCommand
import app.clipforge.core.model.command.SetTransitionDurationCommand
import app.clipforge.core.model.command.SetVolumeCommand
import app.clipforge.core.model.project.TransitionInstance
import app.clipforge.core.model.project.VideoClip

/**
 * ClipPropertiesController: non-effect clip properties — speed, volume/fades/mute,
 * audio detach, clip enabled and transitions.
 */
internal class ClipPropertiesController(
    private val session: EditorSessionAccess,
    private val inspector: TimelineSelectionInspector,
    private val edits: EditorEditCommands,
    private val selection: EditorSelectionAccess,
) {

    /** The clip the detach action falls back to: the first video clip of the project. */
    private fun firstVideoClip(): VideoClip? =
        session.currentProject()?.timeline?.videoTracks?.firstOrNull()?.clips?.firstOrNull()

    fun setSpeed(speed: Double) {
        val sel = selection.selectedClip() ?: return
        edits.edit(SetClipSpeedCommand(sel.id, speed.coerceIn(0.25, 4.0)))
    }

    fun setVolume(volume: Double) {
        val sel = selection.selectedClip() ?: return
        edits.edit(SetVolumeCommand(sel.id, volume.coerceIn(0.0, 2.0)))
    }

    /** P4.18: the AUDIO CLIP's own mute flag (distinct from the track lane's mute). */
    fun setAudioClipMuted(muted: Boolean) {
        val sel = selection.selectedClip() ?: return
        edits.edit(SetAudioClipMutedCommand(sel.id, muted))
    }

    fun setFades(fadeInUs: Long?, fadeOutUs: Long?) {
        val sel = selection.selectedClip() ?: return
        edits.edit(SetFadeCommand(sel.id, fadeInUs, fadeOutUs))
    }

    /** Fade curve of the selected audio clip (null = the default linear); undoable. */
    fun setFadeShape(shape: app.clipforge.core.model.audio.FadeShape?) {
        val sel = selection.selectedClip() ?: return
        edits.edit(app.clipforge.core.model.command.SetFadeShapeCommand(sel.id, shape))
    }

    fun detachAudio() {
        val sel = (selection.selectedClip() ?: firstVideoClip()) ?: return
        edits.edit(DetachAudioCommand(sel.id))
    }

    /** Enables/disables the selected clip (disabled clips are skipped by preview and export). */
    fun toggleSelectedClipEnabled(enabled: Boolean) {
        val sel = selection.selectedClip() ?: return
        if (sel.enabled == enabled) return
        edits.edit(SetClipEnabledCommand(sel.id, enabled))
    }

    fun setTransition(typeId: String?, isIncoming: Boolean = false) {
        val sel = selection.selectedClip() ?: return
        // Null removes the transition (reference cleared, unused record deleted).
        edits.edit(
            SetTransitionCommand(
                sel.id,
                typeId?.let { TransitionInstance(id = "tr-${System.nanoTime()}", typeId = it) },
                isIncoming = isIncoming,
            ),
        )
    }

    /** The selected clip's transition on the requested edge (for chip state). */
    fun selectedTransitionOnEdge(isIncoming: Boolean): TransitionInstance? {
        val project = session.currentProject() ?: return null
        val sel = selection.selectedClip() ?: return null
        val id = if (isIncoming) sel.transitionInId else sel.transitionOutId
        return id?.let { project.transitions.firstOrNull { t -> t.id == it } }
    }

    /** The transition currently set on the selected clip (out, else in). */
    fun selectedTransition(): TransitionInstance? =
        inspector.selectedTransition(
            session.currentProject(),
            selection.selectedClipId(),
        )

    /** Sets the selected clip's transition duration (undoable). */
    fun setTransitionDuration(durationUs: Long) {
        val tr = selectedTransition() ?: return
        edits.edit(
            SetTransitionDurationCommand(
                tr.id, durationUs.coerceIn(100_000L, 2_000_000L),
            ),
        )
    }
}
