package app.clipforge.core.model.project

import java.io.File

/** The frame a project cover is generated from: the FIRST visual clip on the timeline. */
data class ProjectCover(
    /** URI of the video/image source the frame comes from. */
    val sourceUri: String,
    /** In-point inside that source that the clip actually plays (0 for images). */
    val sourceInUs: Long,
    /** Which kind of media the frame is extracted from. */
    val kind: ProjectCoverKind,
)

enum class ProjectCoverKind { VIDEO, IMAGE }

/**
 * Render seam for project covers: :data calls it (fire-and-forget, off the save path), :media
 * implements it via [ThumbnailProvider] (the interface lives here because :data must not
 * depend on :media and :media must not depend on :data).
 */
fun interface ProjectCoverRenderer {
    /**
     * Renders a [widthPx]-wide JPEG cover of [cover] into [target]. Returns false (or throws) on
     * failure — both are handled silently by the caller; the placeholder stays.
     */
    suspend fun render(target: File, cover: ProjectCover, widthPx: Int): Boolean
}

/**
 * Selection of the cover frame: the FIRST visual clip of [project]. "First" = the
 * earliest-starting enabled clip on a non-hidden VIDEO track (video tracks carry both video
 * and image clips — the main content); overlay (watermark) tracks never define the cover.
 */
fun firstVisualClip(project: EditorProject): ProjectCover? {
    val videosById = project.mediaSources.videos.associateBy { it.id }
    val imagesById = project.mediaSources.images.associateBy { it.id }

    data class Candidate(
        val trackIndex: Int,
        val clipIndex: Int,
        val startUs: Long,
        val cover: ProjectCover,
    )

    val candidates = project.timeline.videoTracks
        .mapIndexedNotNull { trackIndex, track ->
            if (track.hidden) null
            else track.clips.mapIndexedNotNull { clipIndex, clip ->
                if (!clip.enabled) return@mapIndexedNotNull null
                val video = videosById[clip.sourceRef]
                val cover = when {
                    video != null -> ProjectCover(video.uri, clip.sourceInUs, ProjectCoverKind.VIDEO)
                    else -> imagesById[clip.sourceRef]?.let {
                        ProjectCover(it.uri, 0L, ProjectCoverKind.IMAGE)
                    }
                } ?: return@mapIndexedNotNull null
                Candidate(trackIndex, clipIndex, clip.timelineStartUs, cover)
            }
        }
        .flatten()

    return candidates.minWithOrNull(
        compareBy({ it.startUs }, { it.trackIndex }, { it.clipIndex }),
    )?.cover
}
