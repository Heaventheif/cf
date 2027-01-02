package app.clipforge.core.model.command

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.TextStyle

/** Adds a text clip to a text track. */
data class AddTextClipCommand(
    val text: String,
    val trackId: String = "text-1",
    val timelineStartUs: Long,
    val durationUs: Long = DEFAULT_TEXT_DURATION_US,
    val style: TextStyle = TextStyle(),
    /** Injected for deterministic ids in tests; default = nanoTime. */
    val idGen: IdGenerator = IdGenerator.NANO_TIME,
) : EditingCommand {

    override val description = "add text clip"
    private var addedId: String? = null

    /** The id of the clip THIS instance created (null before the first execute). */
    fun addedClipId(): String? = addedId

    override fun execute(project: EditorProject): EditorProject {
        // Id generated once per instance and reused, so undo -> redo keeps selection/effect references
        // pointing at the same clip.
        val id = addedId ?: "text-${idGen.nextStamp()}"
        addedId = id
        val clip = TextClip(
            id = id, trackId = trackId,
            sourceInUs = 0L, sourceOutUs = durationUs,
            timelineStartUs = timelineStartUs,
            text = text, style = style,
        )
        val track = project.timeline.textTracks.firstOrNull { it.id == trackId }
            ?: TextTrack(id = trackId)
        val withClip = track.copy(clips = (track.clips + clip).sortedBy { it.timelineStartUs })
        // P3.12: an EXISTING track is updated IN PLACE (map) — lane order is part of the
        // project's identity; a NEW track (none matches yet) is APPENDED at the end, same
        // as the old filter+plus but without re-ordering the surviving lanes.
        val exists = project.timeline.textTracks.any { it.id == trackId }
        return project.copy(timeline = project.timeline.copy(
            textTracks = if (exists) project.timeline.textTracks.map { if (it.id == trackId) withClip else it }
            else project.timeline.textTracks + withClip
        ))
    }

    override fun undo(project: EditorProject): EditorProject =
        addedId?.let { id ->
            project.copy(timeline = project.timeline.copy(
                textTracks = project.timeline.textTracks.map { t ->
                    t.copy(clips = t.clips.filter { it.id != id })
                }
            ))
        } ?: project

    companion object {
        const val DEFAULT_TEXT_DURATION_US = 3_000_000L
    }
}

/** Updates an existing text clip's content and/or style. */
data class UpdateTextClipCommand(
    val clipId: String,
    val text: String? = null,
    val style: TextStyle? = null,
    val timelineStartUs: Long? = null,
    val durationUs: Long? = null,
    /**
     * P4.17: opt-in coalescing — commands with the SAME key merge into ONE undo entry (the
     * font-size drag path). Null (default) keeps one-entry-per-command semantics.
     */
    override val coalesceKey: String? = null,
) : EditingCommand {

    override val description = "update text clip $clipId"
    private var prevText: String? = null
    private var prevStyle: TextStyle? = null
    private var prevStart: Long? = null
    private var prevIn: Long? = null
    private var prevOut: Long? = null

    // Keeps the clip's source window intact: only the parts of the window the caller actually
    // changes are rewritten.
    private fun TextClip.patched(): TextClip {
        val cmd = this@UpdateTextClipCommand
        val newLen = cmd.durationUs ?: (sourceOutUs - sourceInUs)
        return copy(
            text = cmd.text ?: text,
            style = cmd.style ?: style,
            timelineStartUs = cmd.timelineStartUs ?: timelineStartUs,
            sourceInUs = sourceInUs,
            sourceOutUs = sourceInUs + newLen,
        )
    }

    override fun execute(project: EditorProject): EditorProject = project.copy(
        timeline = project.timeline.copy(
            textTracks = project.timeline.textTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId) {
                        prevText = c.text; prevStyle = c.style
                        prevStart = c.timelineStartUs; prevIn = c.sourceInUs; prevOut = c.sourceOutUs
                        c.patched()
                    } else c
                })
            },
            subtitleTracks = project.timeline.subtitleTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId) {
                        prevText = c.text; prevStyle = c.style
                        prevStart = c.timelineStartUs; prevIn = c.sourceInUs; prevOut = c.sourceOutUs
                        c.patched()
                    } else c
                })
            },
        )
    )

    override fun undo(project: EditorProject): EditorProject {
        val oldText = prevText ?: return project
        // Direct restore of the captured window — re-executing patched() would
        // re-apply the (possibly new) duration instead of the original one.
        fun TextClip.restored(): TextClip = copy(
            text = oldText,
            style = prevStyle ?: style,
            timelineStartUs = prevStart ?: timelineStartUs,
            sourceInUs = prevIn ?: sourceInUs,
            sourceOutUs = prevOut ?: sourceOutUs,
        )
        return project.copy(timeline = project.timeline.copy(
            textTracks = project.timeline.textTracks.map { t ->
                t.copy(clips = t.clips.map { c -> if (c.id == clipId) c.restored() else c })
            },
            subtitleTracks = project.timeline.subtitleTracks.map { t ->
                t.copy(clips = t.clips.map { c -> if (c.id == clipId) c.restored() else c })
            },
        ))
    }
}

/**
 * Imports parsed subtitle cues as clips on a dedicated subtitle track (each cue → one clip).
 * Subtitle files are references; never modified.
 */
data class ImportSubtitlesCommand(
    val cues: List<app.clipforge.core.model.subtitles.SubtitleParser.Cue>,
    val trackId: String = "subtitle-1",
    val style: TextStyle = TextStyle(),
    /** Injected for deterministic ids in tests; default = nanoTime. */
    val idGen: IdGenerator = IdGenerator.NANO_TIME,
) : EditingCommand {

    override val description = "import ${cues.size} subtitle cues"
    private var snapshot: EditorProject? = null

    /** Ids of the cues THIS instance created — reused on redo. */
    private var addedIds: List<String>? = null

    override fun execute(project: EditorProject): EditorProject {
        snapshot = project
        // NanoTime suffix: the id must be unique even when the SAME file is imported twice
        // (deterministic ids collided, so Remove/Move/Trim hit both copies at once). the list is
        // generated ONCE per command instance (one stamp per import) and REUSED on redo, so undo ->
        // redo re-creates the same cue ids.
        val ids = addedIds ?: cues.indices.map { i -> "sub-${cues[i].startUs}-$i-${idGen.nextStamp()}" }
        addedIds = ids
        val clips = cues.mapIndexed { index, cue ->
            TextClip(
                id = ids[index],
                trackId = trackId,
                sourceInUs = 0L,
                sourceOutUs = cue.endUs - cue.startUs,
                timelineStartUs = cue.startUs,
                text = cue.text,
                style = style,
            )
        }.sortedBy { it.timelineStartUs }
        val existing = project.timeline.subtitleTracks.firstOrNull { it.id == trackId }
        // APPEND, not replace: re-importing onto a track that already has cues must keep
        // every existing cue (including manually added ones). In-place update keeps
        // track order.
        val updatedTracks = if (existing != null) {
            project.timeline.subtitleTracks.map { if (it.id == trackId) existing.copy(clips = (existing.clips + clips).sortedBy { c -> c.timelineStartUs }) else it }
        } else {
            project.timeline.subtitleTracks + app.clipforge.core.model.project.SubtitleTrack(id = trackId, clips = clips)
        }
        return project.copy(timeline = project.timeline.copy(
            subtitleTracks = updatedTracks
        ))
    }

    override fun undo(project: EditorProject): EditorProject {
        return project.restoreFrom(snapshot ?: return project)
    }
}

/** Adds a single subtitle cue at [timelineStartUs] on the subtitle track. */
data class AddSubtitleCueCommand(
    val text: String,
    val timelineStartUs: Long,
    val durationUs: Long = DEFAULT_CUE_DURATION_US,
    val trackId: String = "subtitle-1",
    val style: TextStyle = TextStyle(),
    /** Injected for deterministic ids in tests; default = nanoTime. */
    val idGen: IdGenerator = IdGenerator.NANO_TIME,
) : EditingCommand {

    override val description = "add subtitle cue"
    private var addedId: String? = null

    override fun execute(project: EditorProject): EditorProject {
        // Weak-test fix: a blank cue is refused by the COMMAND itself (not only the ViewModel).
        if (text.isBlank()) return project
        // Generated once per instance, reused on redo.
        val id = addedId ?: "sub-${idGen.nextStamp()}"
        addedId = id
        val cue = TextClip(
            id = id, trackId = trackId,
            sourceInUs = 0L, sourceOutUs = durationUs,
            timelineStartUs = timelineStartUs.coerceAtLeast(0L),
            text = text, style = style,
        )
        val track = project.timeline.subtitleTracks.firstOrNull { it.id == trackId }
            ?: app.clipforge.core.model.project.SubtitleTrack(id = trackId)
        val withCue = track.copy(clips = (track.clips + cue).sortedBy { it.timelineStartUs })
        // P3.12: in-place update for an EXISTING track (lane order preserved, see
        // AddTextClipCommand); a NEW subtitle track is appended.
        val exists = project.timeline.subtitleTracks.any { it.id == trackId }
        return project.copy(timeline = project.timeline.copy(
            subtitleTracks = if (exists) project.timeline.subtitleTracks.map { if (it.id == trackId) withCue else it }
            else project.timeline.subtitleTracks + withCue
        ))
    }

    override fun undo(project: EditorProject): EditorProject =
        addedId?.let { id ->
            project.copy(timeline = project.timeline.copy(
                subtitleTracks = project.timeline.subtitleTracks.map { t ->
                    t.copy(clips = t.clips.filter { it.id != id })
                }
            ))
        } ?: project

    companion object {
        const val DEFAULT_CUE_DURATION_US = 2_000_000L
    }
}

/** Applies one style to all subtitle clips (with optional per-clip override preserved). */
data class ApplyStyleToAllSubtitlesCommand(
    val style: TextStyle,
) : EditingCommand {

    override val description = "apply style to all subtitles"
    private var snapshot: EditorProject? = null

    override fun execute(project: EditorProject): EditorProject {
        snapshot = project
        return project.copy(timeline = project.timeline.copy(
            subtitleTracks = project.timeline.subtitleTracks.map { t ->
                t.copy(clips = t.clips.map { it.copy(style = style) })
            }
        ))
    }

    override fun undo(project: EditorProject): EditorProject {
        return project.restoreFrom(snapshot ?: return project)
    }
}
