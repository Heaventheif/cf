package app.clipforge.core.model.command

import app.clipforge.core.model.project.Clip
import app.clipforge.core.model.project.EditorProject

/**
 * CLOSE GAP: ripple-closes the empty gap that sits immediately BEFORE [referenceUs] on
 * [trackId] — the selected clip's start when a clip is selected, the gap under the playhead
 * when it is not.
 *
 * LOCKED/HIDDEN TRACK POLICY (shared with RippleDeleteClipCommand and
 * ShiftClipsRightCommand): the command is refused outright on a locked or hidden track
 * (single-track ripple — there is nothing to shift on other lanes), so protected lanes keep
 * their absolute clip positions.
 */
data class CloseGapCommand(
    val trackId: String,
    /** The selected clip's start, or the playhead position. */
    val referenceUs: Long,
) : EditingCommand {

    override val description = "close gap before ${referenceUs / 1000}ms on track $trackId"

    private var snapshot: EditorProject? = null

    override fun execute(project: EditorProject): EditorProject {
        snapshot = project
        val track = project.timeline.findTrack(trackId) ?: return project
        // Belt-and-braces like MoveClipToTrackCommand: the ViewModel gate
        // blocks user edits on locked/hidden lanes, the command refuses too.
        if (TrackLockGate.trackBlocksClipEdits(track)) return project
        val gap = gapBefore(project, trackId, referenceUs) ?: return project
        val gapLength = gap.second - gap.first
        if (gapLength <= 0L) return project

        // Every clip starting at/after the gap's right edge ripples left by the
        // gap length; keeps each track kind's typed clip list.
        fun <T : Clip> List<T>.rippled(): List<T> = map { c ->
            if (c.timelineStartUs >= gap.second) c.withStart(c.timelineStartUs - gapLength) else c
        }
        val t = project.timeline
        return project.copy(timeline = t.copy(
            videoTracks = t.videoTracks.map { tr ->
                if (tr.id == trackId) tr.copy(clips = tr.clips.rippled()) else tr
            },
            audioTracks = t.audioTracks.map { tr ->
                if (tr.id == trackId) tr.copy(clips = tr.clips.rippled()) else tr
            },
            textTracks = t.textTracks.map { tr ->
                if (tr.id == trackId) tr.copy(clips = tr.clips.rippled()) else tr
            },
            subtitleTracks = t.subtitleTracks.map { tr ->
                if (tr.id == trackId) tr.copy(clips = tr.clips.rippled()) else tr
            },
            overlayTracks = t.overlayTracks.map { tr ->
                if (tr.id == trackId) tr.copy(clips = tr.clips.rippled()) else tr
            },
        ))
    }

    override fun undo(project: EditorProject): EditorProject {
        return project.restoreFrom(snapshot ?: return project)
    }

    companion object {
        /**
         * The empty gap on [trackId] immediately before [referenceUs]: `(gapStartUs, gapEndUs)` where
         * gapEnd = the start of the FIRST clip at/after the reference (the gap closes against it) and
         * gapStart = the end of the LAST clip finishing at/before the reference (0 = timeline start).
         */
        fun gapBefore(project: EditorProject, trackId: String, referenceUs: Long): Pair<Long, Long>? {
            val track = project.timeline.findTrack(trackId) ?: return null
            if (TrackLockGate.trackBlocksClipEdits(track)) return null
            val clips = track.clips
            if (clips.isEmpty()) return null
            // Playhead strictly inside a clip → there is no gap under it.
            if (clips.any {
                    it.timelineStartUs < referenceUs &&
                        referenceUs < it.timelineStartUs + it.durationOnTimelineUs
                }) return null
            // Nothing at/after the reference → the gap extends to the end of
            // the timeline with nothing to pull left.
            val gapEnd = clips.filter { it.timelineStartUs >= referenceUs }
                .minOfOrNull { it.timelineStartUs } ?: return null
            val gapStart = clips
                .filter { it.timelineStartUs + it.durationOnTimelineUs <= referenceUs }
                .maxOfOrNull { it.timelineStartUs + it.durationOnTimelineUs } ?: 0L
            if (gapEnd <= gapStart) return null
            return gapStart to gapEnd
        }
    }
}
