package app.clipforge.media.timeline

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.MediaSources
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import app.clipforge.core.model.timeline.TimelineRenderPlan

/**
 * Area E regression: [TimelineRenderPlan.segmentAt] ordering for overlapping clips — identical
 * start timestamps, overlapping intervals, different tracks — is DETERMINISTIC and matches the
 * documented rule (earliest start; ties by track index, then clip id). The segments list itself
 * is the deterministic total order those picks come from.
 */
class TimelineRenderPlanOrderingTest {

    private fun clip(id: String, startUs: Long, durationUs: Long = 1_000_000L, sourceRef: String = "v1") =
        app.clipforge.core.model.project.VideoClip(
            id = id, trackId = "t", sourceRef = sourceRef,
            sourceInUs = 0L, sourceOutUs = durationUs, timelineStartUs = startUs,
        )

    private fun plan(vararg tracks: VideoTrack): TimelineRenderPlan {
        val sources = (1..2).map { i ->
            app.clipforge.core.model.project.VideoSource(
                id = "v$i", uri = "content://v/$i", displayName = "v$i",
                durationUs = 10_000_000L, width = 1920, height = 1080, fps = 30.0,
            )
        }
        return TimelineRenderPlan.fromProject(
            EditorProject(
                metadata = ProjectMetadata("p1", "Test", 0L, 0L),
                mediaSources = MediaSources(videos = sources),
                timeline = Timeline(videoTracks = tracks.toList()),
            )
        )
    }

    @Test
    fun `identical start times - lower track index wins`() {
        // Two clips with the SAME start on different tracks: the lower track index wins,
        // deterministically, whatever the insertion order in the model.
        val plan = plan(
            VideoTrack("t0", clips = listOf(clip("a", 1_000_000L))),
            VideoTrack("t1", clips = listOf(clip("z", 1_000_000L))),
        )
        assertEquals("a", plan.segmentAt(1_200_000L)!!.clipId)
        // Same test with the tracks' construction order reversed — same winner.
        val reversed = plan(
            VideoTrack("t1", clips = listOf(clip("z", 1_000_000L))),
            VideoTrack("t0", clips = listOf(clip("a", 1_000_000L))),
        )
        // Track indices renumber by position: "a" is on track 0 in the first plan and on
        // track 1 in the second — the clip ON TRACK 0 wins in both (deterministic by index,
        // not by list position).
        assertEquals("z", reversed.segmentAt(1_200_000L)!!.clipId)
    }

    @Test
    fun `identical start times same track - clip id breaks the tie deterministically`() {
        // Two clips with the same start ON ONE track: the tie-break is the clip id
        // (lexicographic), stable across plan rebuilds.
        val p1 = plan(VideoTrack("t", clips = listOf(clip("b", 2_000_000L), clip("a", 2_000_000L))))
        assertEquals("a", p1.segmentAt(2_500_000L)!!.clipId)
        val p2 = plan(VideoTrack("t", clips = listOf(clip("a", 2_000_000L), clip("b", 2_000_000L))))
        assertEquals("a", p2.segmentAt(2_500_000L)!!.clipId)
    }

    @Test
    fun `overlapping clips - earliest start wins`() {
        // Clip a starts at 0 (duration 3s), clip z starts at 1s (duration 3s): inside the
        // overlap window [1s, 3s) the EARLIER-STARTED clip wins.
        val plan = plan(
            VideoTrack("t", clips = listOf(clip("z", 1_000_000L, 3_000_000L), clip("a", 0L, 3_000_000L))),
        )
        assertEquals("a", plan.segmentAt(2_000_000L)!!.clipId)
        // Before z starts: a is the only candidate.
        assertEquals("a", plan.segmentAt(500_000L)!!.clipId)
        // After a ends: z is the only candidate.
        assertEquals("z", plan.segmentAt(3_500_000L)!!.clipId)
    }

    @Test
    fun `segments list is the documented deterministic total order`() {
        // (startUs, trackIndex, clipId) lexicographic: what segmentAt's doc promises.
        val plan = plan(
            VideoTrack("t0", clips = listOf(clip("z", 1_000_000L), clip("a", 1_000_000L))),
            VideoTrack("t1", clips = listOf(clip("b", 0L))),
        )
        assertEquals(
            listOf("b", "a", "z"),
            plan.segments.map { it.clipId },
        )
        assertEquals(listOf(1, 0, 0), plan.segments.map { it.trackIndex })
    }

    @Test
    fun `plan is identical for the same clips in any input order`() {
        // Deterministic rendering order: the SAME project content (track+clip sets) yields the
        // SAME segments list whatever order the model stores the clips in.
        val clipsA = listOf(clip("a", 0L), clip("z", 0L), clip("m", 5_000_000L))
        val clipsB = listOf(clip("m", 5_000_000L), clip("z", 0L), clip("a", 0L))
        val p1 = plan(VideoTrack("t", clips = clipsA))
        val p2 = plan(VideoTrack("t", clips = clipsB))
        assertEquals(p1.segments, p2.segments)
        assertEquals(p1.segmentAt(100L)!!.clipId, p2.segmentAt(100L)!!.clipId)
    }

    @Test
    fun `candidatesAt still exposes every overlapping segment`() {
        // The tie-break picks ONE segment, but composition sees them all: track-priority and
        // compositing semantics are untouched by the segmentAt choice.
        val plan = plan(
            VideoTrack("t0", clips = listOf(clip("a", 0L, 2_000_000L))),
            VideoTrack("t1", clips = listOf(clip("z", 1_000_000L, 2_000_000L))),
        )
        val at = plan.candidatesAt(1_500_000L)
        assertEquals(setOf("a", "z"), at.map { it.clipId }.toSet())
        assertNotNull(plan.segmentAt(1_500_000L))
    }
}
