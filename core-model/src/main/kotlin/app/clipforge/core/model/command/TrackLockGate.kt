package app.clipforge.core.model.command

import app.clipforge.core.model.project.Clip
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Track

/**
 * Pure track-lock gate, extracted from EditorViewModel. Decides whether
 * an editing command may run against [EditorProject] or must be refused because the clip it
 * mutates lives on a LOCKED or HIDDEN track.
 */
object TrackLockGate {

    /**
     * True when [command] mutates a clip that lives on a locked or hidden track. A null project
     * means "no session yet" and never blocks.
     */
    fun isBlocked(command: EditingCommand, project: EditorProject?): Boolean {
        val project = project ?: return false
        if (command is CompositeCommand) {
            return command.commands.any { isBlocked(it, project) }
        }
        // Insert placement targets a TRACK, not a clip: a locked or hidden target track
        // refuses the whole insert (split + shift + add) — the clip-id lookup below never
        // matched this command shape (defect #1 regression).
        if (command is InsertAtPlayheadCommand) {
            val track = project.timeline.findTrack(command.trackId) ?: return false
            return trackBlocksClipEdits(track)
        }
        // Track-level commands: each names its target TRACK directly (muting, clearing a
        // range, adding clips onto a lane, importing cues). A locked or hidden target track
        // refuses them — the gate never reached them before (no clip id to resolve).
        trackTargetOf(command)?.let { trackId ->
            val track = project.timeline.findTrack(trackId) ?: return false
            return trackBlocksClipEdits(track)
        }
        // ApplyStyleToAllSubtitles mutates EVERY subtitle cue at once: blocked when ANY
        // subtitle track is locked/hidden (an all-or-nothing edit must not touch protected
        // lanes — the same rule the gate applies to composites).
        if (command is ApplyStyleToAllSubtitlesCommand) {
            return project.timeline.subtitleTracks.any { trackBlocksClipEdits(it) }
        }
        val clipId = clipIdOf(command, project) ?: return false
        val clip = findClip(project, clipId) ?: return false
        val track = project.timeline.findTrack(clip.trackId) ?: return false
        return trackBlocksClipEdits(track)
    }

    /** True when a track's flags refuse clip edits: locked OR hidden. */
    fun trackBlocksClipEdits(track: Track): Boolean = track.locked || track.hidden

    /**
     * Commands that name their target TRACK directly (no clip id involved): blocked when that
     * track is locked/hidden. Adding a clip, muting, clearing a range or importing cues are
     * all lane edits — a protected lane refuses them.
     */
    private fun trackTargetOf(command: EditingCommand): String? = when (command) {
        is MuteTrackCommand -> command.trackId
        is DeleteRangeOnTrackCommand -> command.trackId
        is AddVideoClipCommand -> command.trackId
        is AddImageClipCommand -> command.trackId
        is AddAudioClipCommand -> command.trackId
        is AddOverlayClipCommand -> command.trackId
        is AddTextClipCommand -> command.trackId
        is ImportSubtitlesCommand -> command.trackId
        // Adding a single subtitle cue edits the target subtitle lane too.
        is AddSubtitleCueCommand -> command.trackId
        // Gap-closing ripples a whole LANE (no single clip id): the target track gates it.
        is CloseGapCommand -> command.trackId
        else -> null
    }

    /**
     * The clip a command mutates, when it targets a clip at all. Direct-target commands
     * (they name their clip) come first; effect-parameter commands name only the EFFECT, so
     * their owning clip is resolved through the project. Split into the two helpers below so
     * neither `when` outgrows review (detekt's CyclomaticComplexMethod gate).
     */
    private fun clipIdOf(command: EditingCommand, project: EditorProject): String? =
        directClipIdOf(command) ?: effectTargetClipIdOf(command, project)

    /** Commands that name their target clip directly. */
    private fun directClipIdOf(command: EditingCommand): String? = when (command) {
        is MoveClipCommand -> command.clipId
        is TrimClipCommand -> command.clipId
        is SplitClipCommand -> command.clipId
        is RemoveClipCommand -> command.clipId
        is RippleDeleteClipCommand -> command.clipId
        is SetClipSpeedCommand -> command.clipId
        is SetVolumeCommand -> command.clipId
        is SetFadeCommand -> command.clipId
        is SetAudioClipMutedCommand -> command.clipId   // P4.18: muting is a clip edit
        is SetVolumeKeyframesCommand -> command.clipId
        is SetVideoClipExtraCommand -> command.clipId
        is UpdateTextClipCommand -> command.clipId
        is SetTransformCommand -> command.clipId
        is AddKeyframeCommand -> command.clipId
        is RemoveKeyframeCommand -> command.clipId
        is UpdateKeyframeCommand -> command.clipId
        is AddEffectCommand -> command.clipId
        is RemoveEffectCommand -> command.clipId
        is ReorderEffectCommand -> command.clipId
        is SlipClipCommand -> command.clipId
        is SlideClipCommand -> command.clipId
        is MoveClipToTrackCommand -> command.clipId
        // Duplicating a clip on its (locked) track is a clip edit.
        is DuplicateClipCommand -> command.clipId
        // Enable/disable is a clip edit on the (possibly locked) lane.
        is SetClipEnabledCommand -> command.clipId
        // The freeze-frame composite mutates the SPLIT clip (and inserts a still beside it) — refusing
        // is all-or-nothing, exactly the "no partial edit" rule of the feature.
        is FreezeFrameCommand -> command.clipId
        // P2.7: transition edits are clip edits — the owning clip's track gates them (an
        // overlay clip's transition on a locked/hidden overlay track must be refused).
        is SetTransitionCommand -> command.clipId
        else -> null    // track / canvas / project commands: free
    }

    /** Commands that target their clip only INDIRECTLY (through an effect id or the source video). */
    private fun effectTargetClipIdOf(command: EditingCommand, project: EditorProject): String? = when (command) {
        // Effect-parameter commands carry only the effect id: resolve
        // the owning clip through its effectIds list.
        is SetEffectParameterCommand -> clipOwningEffect(command.effectId, project)
        is SetEffectEnabledCommand -> clipOwningEffect(command.effectId, project)
        is AddEffectKeyframeCommand -> clipOwningEffect(command.effectId, project)
        is RemoveEffectKeyframeCommand -> clipOwningEffect(command.effectId, project)
        is UpdateEffectKeyframeCommand -> clipOwningEffect(command.effectId, project)
        // DetachAudio mutates the SOURCE video clip (the clip it takes audio from).
        is DetachAudioCommand -> command.videoClipId
        // Transition-DURATION carries only the transition record id: resolve the OWNING clip
        // through the transitionInId/transitionOutId references (video + overlay — the same
        // boundary-clip families SetTransitionCommand scans).
        is SetTransitionDurationCommand -> clipOwningTransition(command.transitionId, project)
        else -> null
    }

    /** The clip that owns the effect [effectId] (effect-parameter commands target it). */
    private fun clipOwningEffect(effectId: String, project: EditorProject): String? =
        project.timeline.allTracks.flatMap { it.clips }
            .firstOrNull { it.effectIds.contains(effectId) }?.id

    /**
     * The clip whose edge carries the transition record [transitionId] (video + overlay
     * boundary clips — the families that can hold transitions).
     */
    private fun clipOwningTransition(transitionId: String, project: EditorProject): String? =
        (project.timeline.videoTracks.flatMap { it.clips } +
            project.timeline.overlayTracks.flatMap { it.clips })
            .firstOrNull { it.transitionInId == transitionId || it.transitionOutId == transitionId }
            ?.id

    private fun findClip(project: EditorProject, clipId: String): Clip? =
        sequenceOf(project.timeline.videoTracks, project.timeline.overlayTracks,
            project.timeline.audioTracks, project.timeline.textTracks,
            project.timeline.subtitleTracks)
            .flatten().flatMap { it.clips }.firstOrNull { it.id == clipId }
}
