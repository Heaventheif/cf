package app.clipforge.media.rendering

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.OverlayTrack
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ClipForge 3.2 "PiP animation": the render scene samples a PiP image's transform keyframes at the
 * clip-local time, so the image moves while the timeline plays. Preview and composition export both
 * build their layers through this path. Written during the 3.2 roadmap; execution is deferred to
 * the verification phase.
 */
class OverlayKeyframeSceneTest {

    /** A 4 s slide from 0.2 to 0.8 of the canvas width. */
    private val slide =
        listOf(
            Keyframe(Keyframe.KeyframeProperty.POSITION_X, 0L, 0.2),
            Keyframe(Keyframe.KeyframeProperty.POSITION_X, 4_000_000L, 0.8),
        )

    /** The sample project plus a 5 s PiP image that starts 2 s into the timeline. */
    private fun project(keyframes: List<Keyframe>? = null): EditorProject {
        val pip =
            OverlayClip(
                id = "pip",
                trackId = "ov",
                sourceRef = "logo",
                sourceInUs = 0L,
                sourceOutUs = 5_000_000L,
                timelineStartUs = 2_000_000L,
                keyframes = keyframes,
            )
        val base = TestProjects.sampleProject()
        return base.copy(
            timeline =
                base.timeline.copy(
                    overlayTracks = listOf(OverlayTrack(id = "ov", clips = listOf(pip)))
                )
        )
    }

    private fun pipLayer(project: EditorProject, timeUs: Long) =
        RenderScene.buildAt(project, timeUs).single { it.clipId == "pip" }

    @Test
    fun `the overlay layer carries the clip's keyframes`() {
        val layer =
            CompositionEngine.layersAt(project(slide), 2_500_000L).single {
                it.kind == CompositionEngine.Layer.Kind.OVERLAY
            }
        assertEquals(2_000_000L, layer.timelineStartUs)
        assertEquals(slide, layer.keyframes)
    }

    @Test
    fun `a PiP image without keyframes stays put`() {
        val project = project()
        val first = pipLayer(project, 2_000_000L)
        val last = pipLayer(project, 6_999_999L)
        assertEquals(first.transform.positionX, last.transform.positionX, 0.0)
        assertEquals(first.rect, last.rect)
    }

    @Test
    fun `PiP keyframes are sampled at the clip-local time`() {
        val project = project(slide)
        assertEquals(0.2, pipLayer(project, 2_000_000L).transform.positionX, 1e-6) // 0 s in
        assertEquals(0.5, pipLayer(project, 4_000_000L).transform.positionX, 1e-6) // 2 s in
        assertEquals(0.8, pipLayer(project, 6_999_999L).transform.positionX, 1e-6) // past the end
    }

    @Test
    fun `the PiP image moves across the canvas without changing size`() {
        val project = project(slide)
        val start = pipLayer(project, 2_000_000L).rect
        val end = pipLayer(project, 6_999_999L).rect
        assertTrue(end.left > start.left)
        assertEquals(start.width, end.width, 1e-4f)
        assertEquals(start.height, end.height, 1e-4f)
    }
}
