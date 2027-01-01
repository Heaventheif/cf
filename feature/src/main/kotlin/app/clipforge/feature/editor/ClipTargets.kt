package app.clipforge.feature.editor

import app.clipforge.core.model.project.Clip
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.VideoClip

/**
 * The clip on the FIRST video track that the playhead is inside (start inclusive, end
 * exclusive), or null. Used as the fallback target when nothing is selected.
 */
internal fun clipUnderPlayhead(project: EditorProject, posUs: Long): VideoClip? =
    project.timeline.videoTracks.firstOrNull()?.clips?.firstOrNull {
        posUs >= it.timelineStartUs && posUs < it.timelineStartUs + it.durationOnTimelineUs
    }

/**
 * True when a cut at [posUs] leaves at least [marginUs] on BOTH sides of [clip] (a cut closer
 * to an edge would create a sliver clip).
 */
internal fun isCutInsideClip(clip: Clip, posUs: Long, marginUs: Long): Boolean {
    val start = clip.timelineStartUs
    val end = start + clip.durationOnTimelineUs
    return posUs > start + marginUs && posUs < end - marginUs
}
