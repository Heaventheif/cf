package app.clipforge.media.export

import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.MediaSources
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.timeline.TimelineRenderPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Plan §2.2 wiring tests: the export path is driven by the SAME TimelineRenderPlan the preview
 * uses.
 */
class ExportPlanWiringTest {

    private fun project(videoTracks: List<VideoTrack>) = EditorProject(
        metadata = ProjectMetadata("p1", "T", 0L, 0L),
        mediaSources = MediaSources(
            videos = listOf(
                VideoSource("v1", "content://v/1", "v1", 10_000_000L, 1920, 1080, 30.0),
                VideoSource("v2", "content://v/2", "v2", 10_000_000L, 1920, 1080, 30.0),
            ),
            audio = listOf(AudioSource("a1", "content://a/1", "a1", 10_000_000L)),
        ),
        timeline = Timeline(videoTracks = videoTracks),
    )

    private fun clip(id: String, startUs: Long, src: String = "v1", durUs: Long = 1_000_000L) =
        VideoClip(id = id, trackId = "t", sourceRef = src, sourceInUs = 0L, sourceOutUs = durUs, timelineStartUs = startUs)

    /**
     * The compaction the exporter performs on top of the plan: clips go back to back, gaps
     * disappear, but EVERY plan segment survives with its duration — nothing is silently dropped.
     */
    private fun compacted(plan: TimelineRenderPlan): List<Long> {
        val segs = plan.segments.sortedWith(compareBy({ it.startUs }, { it.trackIndex }, { it.clipId }))
        var t = 0L
        return segs.map { s -> t.also { _ -> t += s.endUs - s.startUs } }
    }

    @Test
    fun `gap between clips - compaction keeps both clips and their durations`() {
        val plan = TimelineRenderPlan.fromProject(
            project(listOf(VideoTrack("t", clips = listOf(clip("c1", 0), clip("c2", 3_000_000L, "v2")))))
        )
        val starts = compacted(plan)
        assertEquals(listOf(0L, 1_000_000L), starts)   // gap removed, order kept
        assertEquals(2, plan.segments.size)
    }

    @Test
    fun `missing source - plan surfaces the ref for the export refusal`() {
        val plan = TimelineRenderPlan.fromProject(
            project(listOf(VideoTrack("t", clips = listOf(clip("c1", 0, "gone")))))
        )
        assertTrue(plan.segments.isEmpty())
        assertEquals(listOf("gone"), plan.missingSourceRefs)
    }

    @Test
    fun `two tracks overlapping - plan exposes both candidates so export refuses`() {
        val plan = TimelineRenderPlan.fromProject(
            project(
                listOf(
                    VideoTrack("t1", clips = listOf(clip("c1", 0))),
                    VideoTrack("t2", clips = listOf(clip("c2", 500_000L, "v2"))),
                )
            )
        )
        // Both active at 0.75s — this is the situation exportProject refuses.
        assertEquals(2, plan.candidatesAt(750_000L).size)
        assertTrue(plan.segments.map { it.trackIndex }.distinct().size > 1)
    }

    @Test
    fun `two tracks NOT overlapping - single-track export proceeds with all clips`() {
        val plan = TimelineRenderPlan.fromProject(
            project(
                listOf(
                    VideoTrack("t1", clips = listOf(clip("c1", 0))),
                    VideoTrack("t2", clips = listOf(clip("c2", 1_000_000L, "v2"))),
                )
            )
        )
        // No instant has two candidates — exportable without compositing.
        assertTrue((0L..2_000_000L step 100_000L).none { plan.candidatesAt(it).size > 1 })
        val starts = compacted(plan)
        assertEquals(listOf(0L, 1_000_000L), starts)
    }

    @Test
    fun `speed clip - compacted duration respects speed`() {
        val fast = VideoClip(
            id = "c1", trackId = "t", sourceRef = "v1",
            sourceInUs = 0L, sourceOutUs = 2_000_000L, timelineStartUs = 0L, speed = 2.0,
        )
        val plan = TimelineRenderPlan.fromProject(project(listOf(VideoTrack("t", clips = listOf(fast)))))
        assertEquals(listOf(0L), compacted(plan))
        assertEquals(1_000_000L, plan.segments[0].endUs - plan.segments[0].startUs)
    }
}
