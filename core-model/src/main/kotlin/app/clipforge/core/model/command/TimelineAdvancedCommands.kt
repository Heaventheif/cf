package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.Clip
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.OverlayTrack
import app.clipforge.core.model.project.SubtitleTrack
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack

/**
 * Advanced timeline commands: insert / overwrite placement modes, slip, slide and
 * moving a clip between compatible tracks.
 */

/**
 * INSERT placement (defect #1): inserts a clip of [newClipDurationUs] at [startUs] on
 * [trackId] as ONE undoable step:
 *  1. split the clip straddling [startUs] on the target track (if any),
 *  2. shift every clip starting at or after [startUs] right by [newClipDurationUs] — on ALL
 *     tracks (the documented cross-track ripple of [ShiftClipsRightCommand]),
 *  3. place the new clip into the freed gap.
 *
 * The add command ([add]) supplies the clip (video / audio / image); its id is generated
 * once inside the command and reused on redo (exposed via [insertedClipId] for selection).
 */
class InsertAtPlayheadCommand(
    val trackId: String,
    val startUs: Long,
    val newClipDurationUs: Long,
    val add: EditingCommand,
) : EditingCommand {

    override val description = "insert ${newClipDurationUs / 1000}ms at ${startUs / 1000}ms on $trackId"

    private var delegate: CompositeCommand? = null

    /** The id of the clip THIS instance inserted (after the first execute; for selection). */
    var insertedClipId: String? = null
        private set

    override fun execute(project: EditorProject): EditorProject {
        // Idempotent like CompositeCommand/FreezeFrameCommand: the memoized post-edit state wins.
        delegate?.let { return it.execute(project) }
        // Belt-and-braces like CloseGapCommand: the ViewModel gate refuses user edits on
        // locked/hidden lanes, the command refuses too — no split/shift/add on a protected track.
        val targetTrack = project.timeline.findTrack(trackId)
        if (targetTrack != null && TrackLockGate.trackBlocksClipEdits(targetTrack)) return project
        val commands = mutableListOf<EditingCommand>()

        // 1. Split the straddler on the TARGET track so the gap [startUs, startUs+duration) is
        // free of any overlapping clip before the shift moves the tail.
        val straddler = project.timeline.findTrack(trackId)?.clips?.firstOrNull { c ->
            c.timelineStartUs < startUs &&
                c.timelineStartUs + c.durationOnTimelineUs > startUs
        }
        if (straddler != null && straddler.durationOnTimelineUs >= 2) {
            commands += SplitClipCommand(straddler.id, startUs)
        }

        // 2. Ripple: every clip at/after the insertion point moves right, on all tracks.
        commands += ShiftClipsRightCommand(startUs, newClipDurationUs)

        // 3. The new clip lands in the freed gap.
        commands += add

        val composite = CompositeCommand(description, commands)
        delegate = composite
        val result = composite.execute(project)
        // The add has run: its generated clip id exists now (and is reused on redo).
        when (add) {
            is AddVideoClipCommand -> insertedClipId = add.addedClipId()
            is AddAudioClipCommand -> insertedClipId = add.addedClipId()
            is AddImageClipCommand -> insertedClipId = add.addedClipId()
        }
        return result
    }

    override fun undo(project: EditorProject): EditorProject = delegate?.undo(project) ?: project
}

/**
 * INSERT placement mode: shifts every clip that starts at or after [fromUs] to the right by
 * [byUs] — on ALL tracks, mirroring how RippleDeleteClipCommand closes a gap across all
 * tracks.
 *
 * LOCKED/HIDDEN TRACK POLICY (shared with RippleDeleteClipCommand and CloseGapCommand): clips
 * on a locked or hidden track are NEVER shifted — the lane is protected from ripple edits and
 * its clips keep their absolute timeline positions (the common NLE convention: locking a lane
 * pins its content in time).
 */
data class ShiftClipsRightCommand(
    val fromUs: Long,
    val byUs: Long,
) : EditingCommand {

    override val description = "shift clips right from ${fromUs / 1000}ms by ${byUs / 1000}ms"

    private var snapshot: EditorProject? = null

    override fun execute(project: EditorProject): EditorProject {
        snapshot = project
        if (byUs <= 0L) return project
        fun <T : Clip> List<T>.shifted(): List<T> = map { c ->
            if (c.timelineStartUs >= fromUs) c.withStart(c.timelineStartUs + byUs) else c
        }
        // Locked/hidden lanes do not shift (see KDoc): their clips keep their positions.
        fun <T : app.clipforge.core.model.project.Track> List<T>.shiftedTracks(ripple: (T) -> T): List<T> =
            map { t -> if (TrackLockGate.trackBlocksClipEdits(t)) t else ripple(t) }
        return project.copy(timeline = project.timeline.copy(
            videoTracks = project.timeline.videoTracks.shiftedTracks { it.copy(clips = it.clips.shifted()) },
            audioTracks = project.timeline.audioTracks.shiftedTracks { it.copy(clips = it.clips.shifted()) },
            textTracks = project.timeline.textTracks.shiftedTracks { it.copy(clips = it.clips.shifted()) },
            subtitleTracks = project.timeline.subtitleTracks.shiftedTracks { it.copy(clips = it.clips.shifted()) },
            overlayTracks = project.timeline.overlayTracks.shiftedTracks { it.copy(clips = it.clips.shifted()) },
        ))
    }

    override fun undo(project: EditorProject): EditorProject {
        return project.restoreFrom(snapshot ?: return project)
    }
}

/**
 * OVERWRITE placement mode: clears the timeline range [fromUs, toUs) on ONE track so newly
 * placed media lands on empty space.
 */
data class DeleteRangeOnTrackCommand(
    val trackId: String,
    val fromUs: Long,
    val toUs: Long,
) : EditingCommand {

    override val description = "clear ${fromUs / 1000}ms..${toUs / 1000}ms on track $trackId"

    private var snapshot: EditorProject? = null

    override fun execute(project: EditorProject): EditorProject {
        snapshot = project
        if (toUs <= fromUs) return project

        // Clips that straddle BOTH boundaries need a split at `to` first so only the part inside the
        // range is removed.
        var working = project
        val straddlers = allClipsOn(project, trackId).filter { c ->
            c.timelineStartUs < fromUs && c.timelineStartUs + c.durationOnTimelineUs > toUs
        }
        straddlers.forEach { straddler ->
            working = SplitClipCommand(straddler.id, toUs).execute(working)
        }
        // Removals and boundary trims run as real commands (SplitClipCommand.replaceClips /
        // TrimClipCommand) so clip AND effect keyframes follow the new in-point, shared effects
        // are cloned instead of shifted for other clips, and placement stays consistent (M9).
        for (c in allClipsOn(working, trackId)) {
            val start = c.timelineStartUs
            val end = start + c.durationOnTimelineUs
            val clipLen = c.sourceOutUs - c.sourceInUs
            working = when {
                // Fully inside → gone.
                start >= fromUs && end <= toUs ->
                    SplitClipCommand.replaceClips(working, c.id, emptyList())
                // Straddles the start boundary → trim the tail: the new out-point is the
                // source position the range START maps to (speed-aware).
                start < fromUs && end > fromUs -> TrimClipCommand(
                    c.id,
                    c.sourceInUs,
                    c.sourceInUs + trimSourceLen(fromUs - start, c),
                ).execute(working)
                // Straddles the end boundary → trim the head; TrimClipCommand moves the clip
                // start, the source in-point AND the keyframes together.
                start < toUs && end > toUs -> TrimClipCommand(
                    c.id,
                    c.sourceInUs + trimSourceLen(toUs - start, c),
                    c.sourceInUs + clipLen,
                ).execute(working)
                else -> working
            }
        }
        return working.withoutOrphanEffects().withoutOrphanTransitions()
    }

    /** Timeline length delta → source length delta (speed-aware for video/audio). */
    private fun trimSourceLen(timelineUs: Long, c: Clip): Long =
        (timelineUs * c.effectiveSpeed).toLong()

    override fun undo(project: EditorProject): EditorProject {
        return project.restoreFrom(snapshot ?: return project)
    }

    private fun allClipsOn(project: EditorProject, trackId: String): List<Clip> =
        project.timeline.findTrack(trackId)?.clips ?: emptyList()
}

/**
 * SLIP: keeps the clip's timeline position and length, moving the source window [sourceIn,
 * sourceOut) by [deltaUs] inside the source material — the clip shows earlier/later frames
 * without moving on the timeline.
 */
data class SlipClipCommand(
    val clipId: String,
    val deltaUs: Long,
) : EditingCommand {

    override val description = "slip clip $clipId by ${deltaUs / 1000}ms"

    private var snapshot: EditorProject? = null

    override fun execute(project: EditorProject): EditorProject {
        snapshot = project
        val clip = SplitClipCommand.findClip(project, clipId) ?: return project
        val sourceDur = sourceDurationUs(project, clip.sourceRef) ?: return project
        val len = clip.sourceOutUs - clip.sourceInUs
        if (len <= 0 || sourceDur < len) return project
        val newIn = (clip.sourceInUs + deltaUs).coerceIn(0L, sourceDur - len)
        return SplitClipCommand.replaceClips(
            project, clipId, listOf(clip.withRange(newIn, newIn + len)),
        )
    }

    override fun undo(project: EditorProject): EditorProject {
        return project.restoreFrom(snapshot ?: return project)
    }
}

/**
 * SLIDE: moves the clip in time WITHOUT disturbing its neighbours — the new start is clamped
 * between the previous clip's end and (next clip's start − this clip's length), so no overlap
 * is ever created on the track.
 */
data class SlideClipCommand(
    val clipId: String,
    val deltaUs: Long,
) : EditingCommand {

    override val description = "slide clip $clipId by ${deltaUs / 1000}ms"

    private var snapshot: EditorProject? = null

    override fun execute(project: EditorProject): EditorProject {
        snapshot = project
        val clip = SplitClipCommand.findClip(project, clipId) ?: return project
        val track = project.timeline.findTrack(clip.trackId) ?: return project
        val others = track.clips.filter { it.id != clipId }
        val len = clip.durationOnTimelineUs
        val prevEnd = others.filter { it.timelineStartUs + it.durationOnTimelineUs <= clip.timelineStartUs }
            .maxOfOrNull { it.timelineStartUs + it.durationOnTimelineUs } ?: 0L
        val nextStart = others.filter { it.timelineStartUs >= clip.timelineStartUs + len }
            .minOfOrNull { it.timelineStartUs } ?: Long.MAX_VALUE
        val newStart = (clip.timelineStartUs + deltaUs)
            .coerceIn(prevEnd, (nextStart - len).coerceAtLeast(prevEnd))
            .coerceAtLeast(0L)
        return SplitClipCommand.replaceClips(
            project, clipId, listOf(clip.withStart(newStart)),
        )
    }

    override fun undo(project: EditorProject): EditorProject {
        return project.restoreFrom(snapshot ?: return project)
    }
}

/**
 * Moves a clip to another track of the SAME kind (video→video, audio→audio, overlay→overlay,
 * text↔subtitle).
 */
data class MoveClipToTrackCommand(
    val clipId: String,
    val targetTrackId: String,
) : EditingCommand {

    override val description = "move clip $clipId to track $targetTrackId"

    private var snapshot: EditorProject? = null

    override fun execute(project: EditorProject): EditorProject {
        snapshot = project
        val clip = SplitClipCommand.findClip(project, clipId) ?: return project
        if (clip.trackId == targetTrackId) return project
        val target = project.timeline.findTrack(targetTrackId) ?: return project
        if (target.locked || target.hidden) return project
        val compatible = when (clip) {
            is VideoClip -> target is VideoTrack
            is AudioClip -> target is AudioTrack
            is OverlayClip -> target is OverlayTrack
            is TextClip -> target is TextTrack || target is SubtitleTrack
            else -> false
        }
        if (!compatible) return project
        // Remove from the source track…
        val removed = removeFromTrack(project, clip.trackId, clipId)
        // …and insert into the target (kept sorted by timeline start). The clip's own trackId MUST be
        // rewritten to the target track, otherwise the invariant clip.trackId == containingTrack.id
        // breaks (later moves/removals would look at the wrong track).
        return insertIntoTrack(removed, targetTrackId, clip.withTrackId(targetTrackId))
    }

    override fun undo(project: EditorProject): EditorProject {
        return project.restoreFrom(snapshot ?: return project)
    }

    private fun removeFromTrack(project: EditorProject, trackId: String, clipId: String): EditorProject {
        val t = project.timeline
        return project.copy(timeline = t.copy(
            videoTracks = t.videoTracks.map { tr ->
                if (tr.id == trackId) tr.copy(clips = tr.clips.filter { it.id != clipId }) else tr
            },
            audioTracks = t.audioTracks.map { tr ->
                if (tr.id == trackId) tr.copy(clips = tr.clips.filter { it.id != clipId }) else tr
            },
            textTracks = t.textTracks.map { tr ->
                if (tr.id == trackId) tr.copy(clips = tr.clips.filter { it.id != clipId }) else tr
            },
            subtitleTracks = t.subtitleTracks.map { tr ->
                if (tr.id == trackId) tr.copy(clips = tr.clips.filter { it.id != clipId }) else tr
            },
            overlayTracks = t.overlayTracks.map { tr ->
                if (tr.id == trackId) tr.copy(clips = tr.clips.filter { it.id != clipId }) else tr
            },
        ))
    }

    private fun insertIntoTrack(project: EditorProject, trackId: String, clip: Clip): EditorProject {
        val t = project.timeline
        return project.copy(timeline = t.copy(
            videoTracks = t.videoTracks.map { tr ->
                if (tr.id == trackId && clip is VideoClip)
                    tr.copy(clips = (tr.clips + clip).sortedBy { it.timelineStartUs }) else tr
            },
            audioTracks = t.audioTracks.map { tr ->
                if (tr.id == trackId && clip is AudioClip)
                    tr.copy(clips = (tr.clips + clip).sortedBy { it.timelineStartUs }) else tr
            },
            textTracks = t.textTracks.map { tr ->
                if (tr.id == trackId && clip is TextClip)
                    tr.copy(clips = (tr.clips + clip).sortedBy { it.timelineStartUs }) else tr
            },
            subtitleTracks = t.subtitleTracks.map { tr ->
                if (tr.id == trackId && clip is TextClip)
                    tr.copy(clips = (tr.clips + clip).sortedBy { it.timelineStartUs }) else tr
            },
            overlayTracks = t.overlayTracks.map { tr ->
                if (tr.id == trackId && clip is OverlayClip)
                    tr.copy(clips = (tr.clips + clip).sortedBy { it.timelineStartUs }) else tr
            },
        ))
    }
}

/**
 * One undo entry for several commands applied as ONE edit (e.g. overwrite placement = clear
 * range + add clip).
 */
class CompositeCommand(
    override val description: String,
    val commands: List<EditingCommand>,
    override val coalesceKey: String? = null,
) : EditingCommand {

    private var before: EditorProject? = null
    private var after: EditorProject? = null

    override fun execute(project: EditorProject): EditorProject {
        // REDO (memoised result): merge the CURRENT metadata and source entries into the
        // stored post-composite state, exactly as undo does. Returning `it` wholesale replayed
        // the stale project name and the stale (broken) source URIs over a rename or a relink
        // the user made after the composite — both bypass the undo stack, so nothing replayed
        // them afterwards and the next autosave persisted the regression.
        after?.let { return project.restoreFrom(it) }
        before = project
        val result = commands.fold(project) { p, c -> c.execute(p) }
        after = result
        return result
    }

    /**
     * Undo restores the pre-composite state structurally but keeps the CURRENT metadata and
     * the CURRENT entry of every source id present in both (rename/relink survival rule).
     */
    override fun undo(project: EditorProject): EditorProject {
        return project.restoreFrom(before ?: return project)
    }

    /** The pre-execute state THIS composite captured (for add-source undo semantics). */
    fun beforeState(): EditorProject? = before
}

// Shared helpers

/** Total duration of the source referenced by [sourceRef], if known. */
internal fun sourceDurationUs(project: EditorProject, sourceRef: String?): Long? {
    if (sourceRef == null) return null
    project.mediaSources.videos.firstOrNull { it.id == sourceRef }?.let { return it.durationUs }
    project.mediaSources.audio.firstOrNull { it.id == sourceRef }?.let { return it.durationUs }
    return null
}

/** Copy a clip with a new timeline start (all clip kinds). */
internal fun <T : Clip> T.withStart(timelineStartUs: Long): T {
    @Suppress("UNCHECKED_CAST")
    return when (this) {
        is VideoClip -> copy(timelineStartUs = timelineStartUs)
        is AudioClip -> copy(timelineStartUs = timelineStartUs)
        is TextClip -> copy(timelineStartUs = timelineStartUs)
        is OverlayClip -> copy(timelineStartUs = timelineStartUs)
        else -> this
    } as T
}

/** Copy a clip with a new owning track id (all clip kinds). Keeps the
 *  invariant clip.trackId == containingTrack.id when a clip moves tracks. */
internal fun <T : Clip> T.withTrackId(trackId: String): T {
    @Suppress("UNCHECKED_CAST")
    return when (this) {
        is VideoClip -> copy(trackId = trackId)
        is AudioClip -> copy(trackId = trackId)
        is TextClip -> copy(trackId = trackId)
        is OverlayClip -> copy(trackId = trackId)
        else -> this
    } as T
}

/** Copy a clip with a new source range (and optional new timeline start). */
internal fun <T : Clip> T.withRange(
    sourceInUs: Long,
    sourceOutUs: Long,
    timelineStartUs: Long = this.timelineStartUs,
): T {
    @Suppress("UNCHECKED_CAST")
    return when (this) {
        is VideoClip -> copy(sourceInUs = sourceInUs, sourceOutUs = sourceOutUs, timelineStartUs = timelineStartUs)
        is AudioClip -> copy(sourceInUs = sourceInUs, sourceOutUs = sourceOutUs, timelineStartUs = timelineStartUs)
        is TextClip -> copy(sourceInUs = sourceInUs, sourceOutUs = sourceOutUs, timelineStartUs = timelineStartUs)
        is OverlayClip -> copy(sourceInUs = sourceInUs, sourceOutUs = sourceOutUs, timelineStartUs = timelineStartUs)
        else -> this
    } as T
}
