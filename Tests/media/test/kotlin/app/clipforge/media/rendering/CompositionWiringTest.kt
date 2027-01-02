package app.clipforge.media.rendering

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.core.model.timeline.TimelineRenderPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wiring tests (Gap remediation plan §Phase 2): the GL engine is now REACHABLE from both
 * preview and export through one orchestrator.
 */
class CompositionWiringTest {

    private fun twoTrackProject(): EditorProject {
        val base = TestProjects.sampleProject()
        val pip = VideoClip(
            id = "clip-pip", trackId = "track-2", sourceRef = "src-1",
            sourceInUs = 0L, sourceOutUs = 5_000_000L, timelineStartUs = 2_000_000L,
        )
        return base.copy(
            timeline = base.timeline.copy(
                videoTracks = base.timeline.videoTracks + VideoTrack(id = "track-2", clips = listOf(pip)),
            ),
        )
    }

    @Test
    fun `scene exposes both video layers during the overlap window`() {
        val project = twoTrackProject()
        val layers = RenderScene.buildAt(project, 3_000_000L)
        // Main clip (track 0) + PiP (track 2s..7s) are BOTH active at t=3s.
        assertEquals(2, layers.size)
        // Track order decides z: track 0 behind, track 1 in front.
        assertEquals(listOf(0, 10), layers.map { it.z })
    }

    @Test
    fun `scene layer count matches plan candidates at the same instant`() {
        // PARITY check (plan: preview/export show the same thing): the scene (what the orchestrator
        // renders) and the render plan (what the preview/export timelines agree on) expose the same
        // active set.
        val project = twoTrackProject()
        val plan = TimelineRenderPlan.fromProject(project)
        for (t in listOf(0L, 1_000_000L, 2_500_000L, 6_000_000L, 9_999_999L)) {
            val scene = RenderScene.buildAt(project, t)
            val candidates = plan.candidatesAt(t)
            assertEquals("at t=$t us", candidates.size, scene.size)
            assertEquals("at t=$t us", candidates.map { it.clipId }.toSet(), scene.map { it.clipId }.toSet())
        }
    }

    @Test
    fun `outside the overlap each instant has exactly the base layer`() {
        val project = twoTrackProject()
        // t=1s: PiP not started yet → single layer.
        assertEquals(1, RenderScene.buildAt(project, 1_000_000L).size)
        // t=8s: PiP ended → single layer.
        assertEquals(1, RenderScene.buildAt(project, 8_000_000L).size)
    }

    @Test
    fun `gap instants produce an empty scene - renderer clears to black`() {
        val base = TestProjects.sampleProject()
        // Move the only clip to start at 2s: 0..2s is a gap.
        val project = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(
                    VideoTrack(
                        id = "track-1",
                        clips = listOf(
                            base.timeline.videoTracks[0].clips[0].copy(timelineStartUs = 2_000_000L),
                        ),
                    ),
                ),
            ),
        )
        assertTrue(RenderScene.buildAt(project, 1_000_000L).isEmpty())
        val plan = TimelineRenderPlan.fromProject(project)
        assertTrue(plan.inGap(1_000_000L))
        // And the plan duration INCLUDES the leading gap (P0 semantics).
        assertEquals(12_000_000L, plan.durationUs)
    }

    // Export frame-loop pure math

    @Test
    fun `frame loop maps timeline t to source t with speed and trim window`() {
        // Mirrors CompositionExportService's loop math: for a segment with sourceIn=1s,
        // timelineStart=2s, speed=2x: t=2s → source 1s; t=3s → source 3s; t=4s → source 5s.
        val seg = TimelineRenderPlan.Segment(
            clipId = "c", uri = "u", trackIndex = 0,
            startUs = 2_000_000L, endUs = 7_000_000L,
            sourceInUs = 1_000_000L, sourceOutUs = 11_000_000L,
            speed = 2.0, volume = null,
        )
        fun sourceT(t: Long): Long {
            val localUs = t - seg.startUs
            return (seg.sourceInUs + localUs * seg.speed).toLong()
                .coerceIn(seg.sourceInUs, (seg.sourceOutUs - 1).coerceAtLeast(seg.sourceInUs))
        }
        assertEquals(1_000_000L, sourceT(2_000_000L))
        assertEquals(3_000_000L, sourceT(3_000_000L))
        assertEquals(5_000_000L, sourceT(4_000_000L))
    }

    @Test
    fun `frame loop maps timeline t to source t at 1x`() {
        val seg = TimelineRenderPlan.Segment(
            clipId = "c", uri = "u", trackIndex = 0,
            startUs = 0L, endUs = 10_000_000L,
            sourceInUs = 4_000_000L, sourceOutUs = 14_000_000L,
            speed = 1.0, volume = null,
        )
        fun sourceT(t: Long): Long {
            val localUs = t - seg.startUs
            return (seg.sourceInUs + localUs * seg.speed).toLong()
                .coerceIn(seg.sourceInUs, (seg.sourceOutUs - 1).coerceAtLeast(seg.sourceInUs))
        }
        assertEquals(4_000_000L, sourceT(0L))
        assertEquals(9_000_000L, sourceT(5_000_000L))
        // Boundary: the final microsecond clamps inside the window.
        assertEquals(13_999_999L, sourceT(10_000_000L - 1))
    }

    @Test
    fun `total output frames cover the full timeline duration`() {
        val fps = 30
        val framePeriodUs = 1_000_000L / fps
        val durationUs = 12_000_000L
        // Frame count = round(duration / period): 12s at 30fps is exactly 360 frames (12e6/33333 =
        // 360.0036 rounds to 360 — a ceil would emit a spurious extra frame past the timeline end).
        val totalFrames = Math.round(durationUs.toDouble() / framePeriodUs).toInt().coerceAtLeast(1)
        assertEquals(360, totalFrames)
        // The LAST frame's t stays within the duration.
        val lastT = ((totalFrames - 1) * framePeriodUs).coerceAtMost(durationUs)
        assertTrue(lastT < durationUs)
    }
}
