package app.clipforge.feature.editor

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Shared split/freeze-frame targeting rules (extracted from EditorViewModel). */
class ClipTargetsTest {

    // a: 0..4s on the first video track, b: 4..6s right after it (speed 1.0).
    private val a = VideoClip("a", "t1", "v1", sourceInUs = 0L, sourceOutUs = 4_000_000L, timelineStartUs = 0L)
    private val b = VideoClip("b", "t1", "v1", sourceInUs = 0L, sourceOutUs = 2_000_000L, timelineStartUs = 4_000_000L)
    private val otherTrack = VideoClip("c", "t2", "v1", sourceInUs = 0L, sourceOutUs = 9_000_000L, timelineStartUs = 0L)

    private val project = EditorProject(
        metadata = ProjectMetadata(projectId = "p", name = "n", createdAt = 1L, updatedAt = 1L),
        timeline = Timeline(
            videoTracks = listOf(
                VideoTrack(id = "t1", clips = listOf(a, b)),
                VideoTrack(id = "t2", clips = listOf(otherTrack)),
            ),
        ),
    )

    @Test
    fun underPlayhead_startInclusiveEndExclusive_firstTrackOnly() {
        assertEquals("a", clipUnderPlayhead(project, 0L)?.id)
        assertEquals("a", clipUnderPlayhead(project, 3_999_999L)?.id)
        assertEquals("b", clipUnderPlayhead(project, 4_000_000L)?.id)   // boundary belongs to the next clip
        assertNull(clipUnderPlayhead(project, 6_000_000L))              // past the end; track t2 is ignored
    }

    @Test
    fun noVideoTracks_meansNoTarget() {
        assertNull(clipUnderPlayhead(project.copy(timeline = Timeline()), 1_000_000L))
    }

    @Test
    fun cutMustLeaveTheMarginOnBothSides() {
        val m = 100_000L
        assertFalse(isCutInsideClip(a, 0L, m))
        assertFalse(isCutInsideClip(a, m, m))                 // exactly on the margin → refused
        assertTrue(isCutInsideClip(a, m + 1, m))
        assertTrue(isCutInsideClip(a, 4_000_000L - m - 1, m))
        assertFalse(isCutInsideClip(a, 4_000_000L - m, m))
        assertFalse(isCutInsideClip(a, 5_000_000L, m))        // outside the clip
    }

    @Test
    fun speedChangesTheTimelineSpanUsedByTheCutRule() {
        val fast = a.copy(speed = 2.0)                        // 4 s of source → 2 s on the timeline
        assertTrue(isCutInsideClip(fast, 1_000_000L, 100_000L))
        assertFalse(isCutInsideClip(fast, 1_950_000L, 100_000L))
    }
}
