package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.OverlayTrack
import app.clipforge.core.model.project.SubtitleTrack
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoTrack

/** Track-management commands (spec §8 / Priority E): lock, hide, add and remove tracks. */

/** Sets a track's `locked` and/or `hidden` flag (absolute values). */
data class SetTrackFlagsCommand(
    val trackId: String,
    val locked: Boolean? = null,
    val hidden: Boolean? = null,
) : EditingCommand {
    override val description =
        "set track $trackId flags" +
            (locked?.let { " locked=$it" } ?: "") + (hidden?.let { " hidden=$it" } ?: "")

    private var prevLocked: Boolean? = null
    private var prevHidden: Boolean? = null

    override fun execute(project: EditorProject): EditorProject {
        val track = project.timeline.findTrack(trackId) ?: return project
        prevLocked = track.locked
        prevHidden = track.hidden
        return project.copy(
            timeline = project.timeline.withFlags(
                trackId,
                locked = locked ?: track.locked,
                hidden = hidden ?: track.hidden,
            ),
        )
    }

    override fun undo(project: EditorProject): EditorProject {
        if (prevLocked == null && prevHidden == null) return project
        return project.copy(
            timeline = project.timeline.withFlags(
                trackId,
                locked = prevLocked ?: project.timeline.findTrack(trackId)?.locked ?: false,
                hidden = prevHidden ?: project.timeline.findTrack(trackId)?.hidden ?: false,
            ),
        )
    }
}

/** Kinds a new track can have. The main video track is fixed ("track-1"). */
enum class AddableTrackKind(val id: String) {
    OVERLAY("overlay"),
    AUDIO("audio"),
    TEXT("text"),
    SUBTITLE("subtitle");

    companion object {
        fun fromId(id: String): AddableTrackKind? = entries.firstOrNull { it.id == id }
    }
}

/**
 * Adds one empty track of the given kind (overlay / audio / text / subtitle). Undo removes it
 * again; redo re-adds the SAME id (stored on first execute) so redo after undo is stable.
 */
data class AddTrackCommand(
    val kind: String,
    val name: String,
    /** Injected for deterministic ids in tests; default = monotonic nanoTime. */
    val idGen: IdGenerator = IdGenerator.NANO_TIME,
) : EditingCommand {
    override val description = "add $kind track"

    private var addedId: String? = null

    override fun execute(project: EditorProject): EditorProject {
        val kind = AddableTrackKind.fromId(kind) ?: return project
        // IdGenerator like every other Add*Command (tests inject a deterministic one);
        // NANO_TIME is strictly monotonic, so two rapid adds never collide.
        val id = addedId ?: "${kind.id}-${idGen.nextStamp()}"
        addedId = id
        val track = when (kind) {
            AddableTrackKind.OVERLAY -> OverlayTrack(id = id, name = name)
            AddableTrackKind.AUDIO -> AudioTrack(id = id, name = name)
            AddableTrackKind.TEXT -> TextTrack(id = id, name = name)
            AddableTrackKind.SUBTITLE -> SubtitleTrack(id = id, name = name)
        }
        return project.copy(timeline = project.timeline.plusTrack(track))
    }

    override fun undo(project: EditorProject): EditorProject {
        val id = addedId ?: return project
        return project.copy(timeline = project.timeline.withoutTrack(id))
    }
}

/**
 * Removes a track — but only while it is EMPTY. A track that still holds clips is refused
 * (no-op) so no media can ever be lost by removing a lane.
 */
data class RemoveTrackCommand(val trackId: String) : EditingCommand {
    override val description = "remove track $trackId"

    private var snapshot: EditorProject? = null

    override fun execute(project: EditorProject): EditorProject {
        val timeline = project.timeline
        val track = timeline.findTrack(trackId) ?: return project
        if (track.clips.isNotEmpty()) return project    // refuse non-empty
        snapshot = project
        return project.copy(timeline = timeline.withoutTrack(trackId))
    }

    override fun undo(project: EditorProject): EditorProject {
        return project.restoreFrom(snapshot ?: return project)
    }
}

// Timeline helpers (also used by the editor's lock gate)

/** Every track of the timeline, video-first, in lane order. */
val Timeline.allTracks: List<app.clipforge.core.model.project.Track>
    get() = videoTracks + overlayTracks + audioTracks + textTracks + subtitleTracks

fun Timeline.findTrack(trackId: String): app.clipforge.core.model.project.Track? =
    allTracks.firstOrNull { it.id == trackId }

/** Returns a copy with the given track's flags replaced. */
private fun Timeline.withFlags(trackId: String, locked: Boolean, hidden: Boolean): Timeline = copy(
    videoTracks = videoTracks.map { if (it.id == trackId) it.copy(locked = locked, hidden = hidden) else it },
    overlayTracks = overlayTracks.map { if (it.id == trackId) it.copy(locked = locked, hidden = hidden) else it },
    audioTracks = audioTracks.map { if (it.id == trackId) it.copy(locked = locked, hidden = hidden) else it },
    textTracks = textTracks.map { if (it.id == trackId) it.copy(locked = locked, hidden = hidden) else it },
    subtitleTracks = subtitleTracks.map { if (it.id == trackId) it.copy(locked = locked, hidden = hidden) else it },
)

/** Returns a copy with [track] appended to its kind's lane list. */
private fun Timeline.plusTrack(
    track: app.clipforge.core.model.project.Track,
): Timeline = when (track) {
    is VideoTrack -> copy(videoTracks = videoTracks + track)
    is OverlayTrack -> copy(overlayTracks = overlayTracks + track)
    is AudioTrack -> copy(audioTracks = audioTracks + track)
    is TextTrack -> copy(textTracks = textTracks + track)
    is SubtitleTrack -> copy(subtitleTracks = subtitleTracks + track)
    else -> this
}

/** Returns a copy without the track with [trackId] (any kind). */
private fun Timeline.withoutTrack(trackId: String): Timeline = copy(
    videoTracks = videoTracks.filterNot { it.id == trackId },
    overlayTracks = overlayTracks.filterNot { it.id == trackId },
    audioTracks = audioTracks.filterNot { it.id == trackId },
    textTracks = textTracks.filterNot { it.id == trackId },
    subtitleTracks = subtitleTracks.filterNot { it.id == trackId },
)
