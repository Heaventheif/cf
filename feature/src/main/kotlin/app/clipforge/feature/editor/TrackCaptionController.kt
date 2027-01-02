package app.clipforge.feature.editor

import app.clipforge.core.model.command.findTrack
import app.clipforge.core.model.command.AddSubtitleCueCommand
import app.clipforge.core.model.command.AddTextClipCommand
import app.clipforge.core.model.command.AddTrackCommand
import app.clipforge.core.model.command.ApplyStyleToAllSubtitlesCommand
import app.clipforge.core.model.command.MuteTrackCommand
import app.clipforge.core.model.command.RemoveClipCommand
import app.clipforge.core.model.command.RemoveTrackCommand
import app.clipforge.core.model.command.SetCanvasBackgroundCommand
import app.clipforge.core.model.command.SetCanvasCommand
import app.clipforge.core.model.command.SetTrackFlagsCommand
import app.clipforge.core.model.command.UpdateTextClipCommand
import app.clipforge.core.model.project.Canvas
import app.clipforge.core.model.project.TextStyle

/**
 * Phase 1.3 extraction: the canvas / track / text / subtitle command wrappers that used to
 * live in EditorViewModel. Each lands through [edits] (the ONE track-lock-gated path)
 * exactly as before; the ViewModel's public API delegates 1:1 so the UI call sites are
 * unchanged.
 */
internal class TrackCaptionController(
    private val session: EditorSessionAccess,
    private val edits: EditorEditCommands,
    private val playback: EditorPlaybackAccess,
) {

    // Canvas

    fun setCanvas(aspectRatio: Canvas.AspectRatio, base: Int = 1080) {
        edits.edit(SetCanvasCommand(aspectRatio, base))
    }

    /** The canvas background color (for the Canvas panel's swatch state). */
    fun canvasBackground(): String =
        session.currentProject()?.canvas?.backgroundHex ?: "#000000"

    /** Sets the canvas background color (engine-rendered, now authorable). */
    fun setCanvasBackground(hex: String) {
        edits.edit(SetCanvasBackgroundCommand(hex))
    }

    // Track management (lock / hide / add / remove lanes)

    /** Locks or unlocks a track — locked lanes reject every clip edit. */
    fun toggleTrackLocked(trackId: String) {
        val track = session.currentProject()?.timeline?.findTrack(trackId) ?: return
        edits.edit(SetTrackFlagsCommand(trackId, locked = !track.locked))
    }

    /** Hides or shows a track — hidden lanes skip preview AND export. */
    fun toggleTrackHidden(trackId: String) {
        val track = session.currentProject()?.timeline?.findTrack(trackId) ?: return
        edits.edit(SetTrackFlagsCommand(trackId, hidden = !track.hidden))
    }

    fun toggleMuteTrack(trackId: String) {
        edits.edit(MuteTrackCommand(trackId))
    }

    /**
     * Adds one empty track of the given kind ("overlay" / "audio" / "text" / "subtitle" — the
     * main video track is fixed). The UI passes the localized name; it is persisted with the
     * project.
     */
    fun addTrack(kind: String, name: String) {
        edits.edit(AddTrackCommand(kind, name))
    }

    /**
     * Removes a track. Only EMPTY tracks can be removed — the command itself refuses
     * non-empty lanes, so no media can be lost here.
     */
    fun removeTrack(trackId: String) {
        edits.edit(RemoveTrackCommand(trackId))
    }

    // Text

    /** Adds a text clip; returns its id (M26: the caller selects it so styling continues live). */
    fun addText(
        text: String,
        style: TextStyle,
        atUs: Long? = null,
        durationUs: Long = AddTextClipCommand.DEFAULT_TEXT_DURATION_US,
    ): String? {
        val start = atUs ?: playback.currentPositionUs()
        val cmd = AddTextClipCommand(
            text = text,
            timelineStartUs = start.coerceAtLeast(0L),
            durationUs = durationUs.coerceAtLeast(500_000L),
            style = style,
        )
        edits.edit(cmd)
        return cmd.addedClipId()
    }

    fun updateText(
        clipId: String,
        text: String? = null,
        style: TextStyle? = null,
        durationUs: Long? = null,
    ) {
        edits.edit(
            UpdateTextClipCommand(clipId, text = text, style = style, durationUs = durationUs),
        )
    }

    // Subtitles (command side; import/save live in MediaImportController)

    fun deleteSubtitleCue(clipId: String) {
        edits.edit(RemoveClipCommand(clipId))
    }

    /** Adds one cue at the playhead. */
    fun addSubtitleCue(text: String, durationUs: Long) {
        if (text.isBlank()) return
        edits.edit(
            AddSubtitleCueCommand(
                text = text.trim(),
                timelineStartUs = playback.currentPositionUs(),
                durationUs = durationUs.coerceAtLeast(500_000L),
            ),
        )
    }

    /** Updates one cue's text, start or duration. */
    fun updateSubtitleCue(clipId: String, text: String? = null, startUs: Long? = null, durationUs: Long? = null) {
        edits.edit(
            UpdateTextClipCommand(
                clipId, text = text, timelineStartUs = startUs?.coerceAtLeast(0L),
                durationUs = durationUs?.coerceAtLeast(500_000L),
            ),
        )
    }

    /** Applies one style to every cue. */
    fun styleAllSubtitles(style: TextStyle) {
        edits.edit(ApplyStyleToAllSubtitlesCommand(style))
    }
}
