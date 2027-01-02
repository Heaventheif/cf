package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack

/**
 * Adds a video source + first clip on the timeline (Instant Project Creation: the canvas
 * defaults from the first clip, changeable later).
 */
data class AddVideoClipCommand(
    val source: VideoSource,
    val trackId: String = "track-1",
    /** Optional explicit placement; null = append after the last clip. */
    val timelineStartUs: Long? = null,
    override val coalesceKey: String? = null,
    /** Injected for deterministic ids in tests; default = nanoTime. */
    val idGen: IdGenerator = IdGenerator.NANO_TIME,
) : EditingCommand {

    override val description = "add video clip ${source.displayName}"

    // The id of the clip THIS command instance added. Undo must remove exactly this clip —
    // filtering by sourceRef would delete EVERY clip sharing the source.
    private var addedClipId: String? = null
    private var autoSetCanvas: app.clipforge.core.model.project.Canvas? = null

    /** The id of the video clip THIS instance added (after the first execute). */
    fun addedClipId(): String? = addedClipId

    override fun execute(project: EditorProject): EditorProject {
        val track = project.timeline.videoTracks.firstOrNull { it.id == trackId }
            ?: VideoTrack(id = trackId, clips = emptyList())
        // Append after the last clip.
        val appendAt = track.clips.maxOfOrNull { it.timelineStartUs + it.durationOnTimelineUs } ?: 0L
        // Unique clip id: re-adding the same source (a second cut from one video) must never collide
        // with the first clip's id. generated ONCE per command instance and REUSED, so undo -> redo
        // re-creates the same id (selection/references stay valid).
        val clipId = addedClipId ?: "clip-${source.id}-${idGen.nextStamp()}"
        addedClipId = clipId
        val clip = VideoClip(
            id = clipId,
            trackId = trackId,
            sourceRef = source.id,
            sourceInUs = 0L,
            sourceOutUs = source.durationUs,
            timelineStartUs = timelineStartUs ?: appendAt,
        )
        val withClip = track.copy(clips = track.clips + clip)
        // In-place update: reordering the track list here would silently change
        // the lane/layer order (track list order is layering order).
        val newTimeline = project.timeline.copy(
            videoTracks = if (project.timeline.videoTracks.any { it.id == trackId }) {
                project.timeline.videoTracks.map { if (it.id == trackId) withClip else it }
            } else {
                project.timeline.videoTracks + withClip
            }
        )
        // Instant Project Creation: the FIRST clip in the WHOLE PROJECT defines the default
        // canvas. Checking only the target track let a vertical PiP clip added on a NEW track
        // overwrite the canvas an existing project already uses (PiP overwrote the canvas).
        val totalVideoClips = newTimeline.videoTracks.sumOf { it.clips.size }
        val newCanvas = if (totalVideoClips == 1 && !project.canvasChosen && project.canvas == DEFAULT_CANVAS_SENTINEL) {
            app.clipforge.core.model.project.Canvas(
                width = if (source.rotationDegrees == 90 || source.rotationDegrees == 270) source.height else source.width,
                height = if (source.rotationDegrees == 90 || source.rotationDegrees == 270) source.width else source.height,
            ).also { autoSetCanvas = it }
        } else project.canvas
        return project.copy(
            mediaSources = project.mediaSources.copy(
                // Avoid duplicating the source entry when the same source is re-added.
                videos = project.mediaSources.videos.filter { it.id != source.id } + source
            ),
            timeline = newTimeline,
            canvas = newCanvas,
        )
    }

    override fun undo(project: EditorProject): EditorProject {
        val addedId = addedClipId ?: return project
        val canvasRestore = autoSetCanvas
        val newTimeline = project.timeline.copy(
            videoTracks = project.timeline.videoTracks.map { t ->
                t.copy(clips = t.clips.filter { it.id != addedId })
            }
        )
        // Drop the source only when NO remaining clip (any track) still uses it.
        val stillUsed = sequenceOf(
            newTimeline.videoTracks.flatMap { it.clips },
            newTimeline.audioTracks.flatMap { it.clips },
            newTimeline.textTracks.flatMap { it.clips },
            newTimeline.subtitleTracks.flatMap { it.clips },
            newTimeline.overlayTracks.flatMap { it.clips },
        ).flatten().any { it.sourceRef == source.id }
        return project.copy(
            mediaSources = if (stillUsed) project.mediaSources else project.mediaSources.copy(
                videos = project.mediaSources.videos.filter { it.id != source.id }
            ),
            timeline = newTimeline,
            // Restore the sentinel only when THIS command replaced it (never
            // when the user had chosen a canvas themselves).
            canvas = if (canvasRestore != null && project.canvas == canvasRestore) DEFAULT_CANVAS_SENTINEL else project.canvas,
        )
    }

    companion object {
        // Sentinel: the untouched default canvas (1920x1080, no user change) can be
        // replaced by the first clip's dimensions.
        val DEFAULT_CANVAS_SENTINEL = app.clipforge.core.model.project.Canvas()
    }
}

/** Adds an audio source as a new audio clip on an audio track. */
data class AddAudioClipCommand(
    val source: AudioSource,
    val trackId: String = "audio-1",
    val timelineStartUs: Long = 0L,
    /** Injected for deterministic ids in tests; default = nanoTime. */
    val idGen: IdGenerator = IdGenerator.NANO_TIME,
) : EditingCommand {

    override val description = "add audio clip ${source.displayName}"

    private var addedClipId: String? = null

    /** The id of the audio clip THIS instance added (after the first execute). */
    fun addedClipId(): String? = addedClipId

    override fun execute(project: EditorProject): EditorProject {
        // Unique clip id: re-adding the same source must never collide. Plan
        // 2.1: generated once per instance, reused on redo.
        val clipId = addedClipId ?: "aclip-${source.id}-${idGen.nextStamp()}"
        addedClipId = clipId
        val clip = app.clipforge.core.model.project.AudioClip(
            id = clipId,
            trackId = trackId,
            sourceRef = source.id,
            sourceInUs = 0L,
            sourceOutUs = source.durationUs,
            timelineStartUs = timelineStartUs,
        )
        val track = project.timeline.audioTracks.firstOrNull { it.id == trackId }
            ?: app.clipforge.core.model.project.AudioTrack(id = trackId)
        val withClip = track.copy(clips = (track.clips + clip).sortedBy { it.timelineStartUs })
        // In-place update keeps the track list (lane) order stable.
        return project.copy(
            mediaSources = project.mediaSources.copy(
                audio = project.mediaSources.audio.filter { it.id != source.id } + source
            ),
            timeline = project.timeline.copy(
                audioTracks = if (project.timeline.audioTracks.any { it.id == trackId }) {
                    project.timeline.audioTracks.map { if (it.id == trackId) withClip else it }
                } else {
                    project.timeline.audioTracks + withClip
                }
            ),
        )
    }

    override fun undo(project: EditorProject): EditorProject {
        val addedId = addedClipId ?: return project
        val newTimeline = project.timeline.copy(
            audioTracks = project.timeline.audioTracks.map { t ->
                t.copy(clips = t.clips.filter { it.id != addedId })
            }
        )
        val stillUsed = newTimeline.audioTracks.flatMap { it.clips }.any { it.sourceRef == source.id }
        return project.copy(
            mediaSources = if (stillUsed) project.mediaSources else project.mediaSources.copy(
                audio = project.mediaSources.audio.filter { it.id != source.id }
            ),
            timeline = newTimeline,
        )
    }
}

/** Adds an image source as a still clip (default duration adjustable + snapping later). */
data class AddImageClipCommand(
    val source: ImageSource,
    val trackId: String = "track-1",
    val durationUs: Long = DEFAULT_IMAGE_DURATION_US,
    val timelineStartUs: Long = 0L,
    /** Injected for deterministic ids in tests; default = nanoTime. */
    val idGen: IdGenerator = IdGenerator.NANO_TIME,
) : EditingCommand {

    override val description = "add image clip ${source.displayName}"

    private var addedClipId: String? = null

    override fun execute(project: EditorProject): EditorProject {
        // Unique clip id: re-adding the same image must never collide. Plan
        // 2.1: generated once per instance, reused on redo.
        val clipId = addedClipId ?: "clip-${source.id}-${idGen.nextStamp()}"
        addedClipId = clipId
        val clip = app.clipforge.core.model.project.VideoClip(
            id = clipId,
            trackId = trackId,
            sourceRef = source.id,
            sourceInUs = 0L,
            sourceOutUs = durationUs,
            timelineStartUs = timelineStartUs,
        )
        val track = project.timeline.videoTracks.firstOrNull { it.id == trackId }
            ?: VideoTrack(id = trackId)
        val withClip = track.copy(clips = track.clips + clip)
        // In-place update keeps the track list (lane) order stable.
        return project.copy(
            mediaSources = project.mediaSources.copy(
                images = project.mediaSources.images.filter { it.id != source.id } + source
            ),
            timeline = project.timeline.copy(
                videoTracks = if (project.timeline.videoTracks.any { it.id == trackId }) {
                    project.timeline.videoTracks.map { if (it.id == trackId) withClip else it }
                } else {
                    project.timeline.videoTracks + withClip
                }
            ),
        )
    }

    /** The id of the image clip THIS instance added (null before the first execute). */
    fun addedClipId(): String? = addedClipId

    /** Undo removes ONLY the added clip; the image source survives while any
     *  other clip (video or overlay) still uses it. */
    override fun undo(project: EditorProject): EditorProject {
        val addedId = addedClipId ?: return project
        val newTimeline = project.timeline.copy(
            videoTracks = project.timeline.videoTracks.map { t ->
                t.copy(clips = t.clips.filter { it.id != addedId })
            }
        )
        val stillUsed = sequenceOf(
            newTimeline.videoTracks.flatMap { it.clips },
            newTimeline.overlayTracks.flatMap { it.clips },
        ).flatten().any { it.sourceRef == source.id }
        return project.copy(
            mediaSources = if (stillUsed) project.mediaSources else project.mediaSources.copy(
                images = project.mediaSources.images.filter { it.id != source.id }
            ),
            timeline = newTimeline,
        )
    }

    companion object {
        const val DEFAULT_IMAGE_DURATION_US = 5_000_000L
    }
}

/**
 * Adds an image as an OVERLAY layer (logo/watermark) on an overlay track (/4.4): the model and
 * the GL composition renderer always supported overlay layers, but no editor path could create
 * them.
 */
data class AddOverlayClipCommand(
    val source: ImageSource,
    val trackId: String = "overlay-1",
    val durationUs: Long = app.clipforge.core.model.project.OverlayClip.DEFAULT_OVERLAY_DURATION_US,
    val timelineStartUs: Long = 0L,
    /** Injected for deterministic ids in tests; default = nanoTime. */
    val idGen: IdGenerator = IdGenerator.NANO_TIME,
) : EditingCommand {

    override val description = "add overlay ${source.displayName}"

    private var addedClipId: String? = null

    override fun execute(project: EditorProject): EditorProject {
        // Unique clip id: re-adding the same image must never collide. Plan
        // 2.1: generated once per instance, reused on redo.
        val clipId = addedClipId ?: "ov-${source.id}-${idGen.nextStamp()}"
        addedClipId = clipId
        val clip = app.clipforge.core.model.project.OverlayClip(
            id = clipId,
            trackId = trackId,
            sourceRef = source.id,
            sourceInUs = 0L,
            sourceOutUs = durationUs,
            timelineStartUs = timelineStartUs,
        )
        val track = project.timeline.overlayTracks.firstOrNull { it.id == trackId }
            ?: app.clipforge.core.model.project.OverlayTrack(id = trackId)
        val withClip = track.copy(clips = track.clips + clip)
        // In-place update keeps the track list (lane) order stable.
        return project.copy(
            mediaSources = project.mediaSources.copy(
                images = project.mediaSources.images.filter { it.id != source.id } + source
            ),
            timeline = project.timeline.copy(
                overlayTracks = if (project.timeline.overlayTracks.any { it.id == trackId }) {
                    project.timeline.overlayTracks.map { if (it.id == trackId) withClip else it }
                } else {
                    project.timeline.overlayTracks + withClip
                },
            ),
        )
    }

    /** Undo removes ONLY the added overlay clip (not every overlay from the
     *  same image) and keeps the source while another clip still uses it. */
    override fun undo(project: EditorProject): EditorProject {
        val addedId = addedClipId ?: return project
        val newTimeline = project.timeline.copy(
            overlayTracks = project.timeline.overlayTracks.map { t ->
                t.copy(clips = t.clips.filter { it.id != addedId })
            }
        )
        val stillUsed = sequenceOf(
            newTimeline.videoTracks.flatMap { it.clips },
            newTimeline.overlayTracks.flatMap { it.clips },
        ).flatten().any { it.sourceRef == source.id }
        return project.copy(
            mediaSources = if (stillUsed) project.mediaSources else project.mediaSources.copy(
                images = project.mediaSources.images.filter { it.id != source.id }
            ),
            timeline = newTimeline,
        )
    }
}

/** Removes a clip (and its source if no other clip references it). */
data class RemoveClipCommand(
    val clipId: String,
) : EditingCommand {

    override val description = "remove clip $clipId"

    private var snapshot: EditorProject? = null

    override fun execute(project: EditorProject): EditorProject {
        snapshot = project
        val newTimeline = project.timeline.copy(
            videoTracks = project.timeline.videoTracks.map { it.copy(clips = it.clips.filter { c -> c.id != clipId }) },
            audioTracks = project.timeline.audioTracks.map { it.copy(clips = it.clips.filter { c -> c.id != clipId }) },
            textTracks = project.timeline.textTracks.map { it.copy(clips = it.clips.filter { c -> c.id != clipId }) },
            subtitleTracks = project.timeline.subtitleTracks.map { it.copy(clips = it.clips.filter { c -> c.id != clipId }) },
            overlayTracks = project.timeline.overlayTracks.map { it.copy(clips = it.clips.filter { c -> c.id != clipId }) },
        )
        // Drop the removed clip's source when NO remaining clip uses it — otherwise orphaned sources
        // accumulate, get serialized, and trigger missing-media relink prompts for media that is
        // intentionally gone.
        val removedClip = SplitClipCommand.findClip(project, clipId)
        val sourceRef = removedClip?.sourceRef
        val newSources = if (sourceRef != null) {
            val stillUsed = sequenceOf(
                newTimeline.videoTracks.flatMap { it.clips },
                newTimeline.audioTracks.flatMap { it.clips },
                newTimeline.textTracks.flatMap { it.clips },
                newTimeline.subtitleTracks.flatMap { it.clips },
                newTimeline.overlayTracks.flatMap { it.clips },
            ).flatten().any { it.sourceRef == sourceRef }
            if (stillUsed) project.mediaSources else project.mediaSources.copy(
                videos = project.mediaSources.videos.filter { it.id != sourceRef },
                audio = project.mediaSources.audio.filter { it.id != sourceRef },
                images = project.mediaSources.images.filter { it.id != sourceRef },
            )
        } else project.mediaSources
        // Drop any instance no remaining clip references.
        return project.copy(timeline = newTimeline, mediaSources = newSources)
            .withoutOrphanEffects()
            .withoutOrphanTransitions()
    }

    override fun undo(project: EditorProject): EditorProject {
        return project.restoreFrom(snapshot ?: return project)
    }
}

/** Renames a project (also used by long-press rename on the projects list). */
data class RenameProjectCommand(val newName: String) : EditingCommand {
    override val description = "rename project to $newName"
    private var previousName: String? = null

    override fun execute(project: EditorProject): EditorProject {
        previousName = project.metadata.name
        return project.copy(metadata = project.metadata.copy(name = newName))
    }

    override fun undo(project: EditorProject): EditorProject =
        previousName?.let { project.copy(metadata = project.metadata.copy(name = it)) } ?: project
}

/**
 * Sets one entry in a VIDEO clip's `extras` map (Stage E): the editing surface for the
 * composition-only per-clip features the renderer already executes — blend mode ("blendMode"),
 * mask ("mask"), chroma key ("chromaKey").
 */
data class SetVideoClipExtraCommand(
    val clipId: String,
    val key: String,
    val value: kotlinx.serialization.json.JsonElement?,
) : EditingCommand {
    override val description = "set clip extra $key"
    private var snapshot: EditorProject? = null

    override fun execute(project: EditorProject): EditorProject {
        snapshot = project
        return project.copy(
            timeline = project.timeline.copy(
                // P2.7: blend/mask/chroma extras apply to overlay (image-layer) clips too —
                // the panel writes them through this command, which used to touch videoTracks
                // only, silently no-op'ing every overlay edit.
                videoTracks = project.timeline.videoTracks.map { track ->
                    track.copy(clips = track.clips.map { clip -> if (clip.id == clipId) clip.withExtra() else clip })
                },
                overlayTracks = project.timeline.overlayTracks.map { track ->
                    track.copy(clips = track.clips.map { clip -> if (clip.id == clipId) clip.withExtra() else clip })
                },
            ),
        )
    }

    /** This clip with the command's extra applied (removed when the value is null). */
    private fun <T : app.clipforge.core.model.project.Clip> T.withExtra(): T {
        val newExtras = if (value == null) extras - key else extras + (key to value)
        return when (this) {
            is app.clipforge.core.model.project.VideoClip -> copy(extras = newExtras) as T
            is app.clipforge.core.model.project.OverlayClip -> copy(extras = newExtras) as T
            is app.clipforge.core.model.project.TextClip -> copy(extras = newExtras) as T
            is app.clipforge.core.model.project.AudioClip -> copy(extras = newExtras) as T
            else -> this
        }
    }

    override fun undo(project: EditorProject): EditorProject {
        return project.restoreFrom(snapshot ?: return project)
    }
}

// Orphaned effect/transition cleanup (shared by clip-removing commands)

/** Removes EffectInstances no clip references anymore. */
internal fun EditorProject.withoutOrphanEffects(): EditorProject {
    if (effects.isEmpty()) return this
    val referenced = sequenceOf(
        timeline.videoTracks.flatMap { it.clips },
        timeline.overlayTracks.flatMap { it.clips },
    ).flatten().flatMap { it.effectIds }.toSet()
    val kept = effects.filter { it.id in referenced }
    return if (kept.size == effects.size) this else copy(effects = kept)
}

/** Removes TransitionInstances no clip references anymore (via its
 *  transitionInId/transitionOutId). */
internal fun EditorProject.withoutOrphanTransitions(): EditorProject {
    if (transitions.isEmpty()) return this
    val referenced = sequenceOf(
        timeline.videoTracks.flatMap { it.clips },
        timeline.audioTracks.flatMap { it.clips },
        timeline.textTracks.flatMap { it.clips },
        timeline.subtitleTracks.flatMap { it.clips },
        timeline.overlayTracks.flatMap { it.clips },
    ).flatten().flatMap { listOfNotNull(it.transitionInId, it.transitionOutId) }.toSet()
    val kept = transitions.filter { it.id in referenced }
    return if (kept.size == transitions.size) this else copy(transitions = kept)
}
