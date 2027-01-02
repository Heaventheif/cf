package app.clipforge.media.timeline

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.timeline.TimelineRenderPlan

/**
 * P5 "Clip state": a DISABLED clip must be skipped by the export-side plan (segments /
 * stills / voices / overlays) exactly like a hidden track — never half-rendered (present in
 * duration but absent from layers).
 */
class DisabledClipPlanTest {

    private fun project(vararg clips: VideoClip, text: TextClip? = null): EditorProject = EditorProject(
        metadata = ProjectMetadata("p1", "t", 0L, 0L),
        timeline = Timeline(
            videoTracks = listOf(VideoTrack("v1", clips = clips.toList())),
            textTracks = if (text != null) listOf(TextTrack("t1", clips = listOf(text))) else emptyList(),
        ),
    )

    private val src = app.clipforge.core.model.project.VideoSource(
        id = "s1", uri = "content://x", displayName = "x",
        durationUs = 10_000_000L, width = 1920, height = 1080, fps = 30.0,
    )

    private fun projectWithSources(vararg clips: VideoClip): EditorProject {
        val base = project(*clips)
        return base.copy(
            mediaSources = base.mediaSources.copy(videos = listOf(src)),
        )
    }

    @Test
    fun `disabled video clip produces no segment but keeps timing`() {
        val on = VideoClip("c1", "v1", "s1", sourceInUs = 0L, sourceOutUs = 2_000_000L, timelineStartUs = 0L)
        val off = VideoClip("c2", "v1", "s1", sourceInUs = 0L, sourceOutUs = 2_000_000L, timelineStartUs = 3_000_000L, enabled = false)
        val plan = TimelineRenderPlan.fromProject(projectWithSources(on, off))

        assertEquals(1, plan.segments.size)
        assertEquals("c1", plan.segments[0].clipId)
        // The disabled clip is not a missing source either — it is a state.
        assertTrue(plan.missingSourceRefs.isEmpty())
    }

    @Test
    fun `disabled text clip produces no overlay`() {
        val text = TextClip("t1", "t1", text = "hello", sourceOutUs = 1_000_000L)
        val enabled = TimelineRenderPlan.fromProject(project(text = text)).overlays
        assertEquals(1, enabled.size)

        val disabled = TimelineRenderPlan.fromProject(project(text = text.copy(enabled = false))).overlays
        assertTrue(disabled.isEmpty())
    }

    @Test
    fun `all clips disabled yields an empty plan`() {
        val off = VideoClip("c1", "v1", "s1", sourceInUs = 0L, sourceOutUs = 2_000_000L, timelineStartUs = 0L, enabled = false)
        val plan = TimelineRenderPlan.fromProject(projectWithSources(off))
        assertTrue(plan.segments.isEmpty())
        assertEquals(0L, plan.durationUs)
        assertFalse(plan.missingSourceRefs.isNotEmpty())
    }
}
