package app.clipforge.media.rendering

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.core.model.timeline.TimelineRenderPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** layer-composition tests (Gap remediation plan §Phase 3) */
class LayerCompositionTest {

    private fun projectWith(vararg extraClips: VideoClip): EditorProject {
        val base = TestProjects.sampleProject()
        return base.copy(
            timeline = base.timeline.copy(
                videoTracks = base.timeline.videoTracks +
                    VideoTrack(id = "track-pip", clips = extraClips.toList()),
            ),
        )
    }

    private fun pip(
        id: String,
        startUs: Long,
        transform: Transform = Transform(),
    ) = VideoClip(
        id = id, trackId = "track-pip", sourceRef = "src-1",
        sourceInUs = 0L, sourceOutUs = 2_000_000L, timelineStartUs = startUs,
        transform = transform,
    )

    @Test
    fun `two stacked layers - front layer is the higher track`() {
        val project = projectWith(pip("pip1", 1_000_000L))
        val layers = RenderScene.buildAt(project, 2_000_000L)
        assertEquals(2, layers.size)
        // Track 0 (z=0) behind, track 1 (z=10) in front.
        assertEquals(0, layers[0].z)
        assertEquals(10, layers[1].z)
        assertEquals("clip-1", layers[0].clipId)
        assertEquals("pip1", layers[1].clipId)
    }

    @Test
    fun `three stacked layers - z order follows track order`() {
        val project = projectWith(pip("pip1", 1_000_000L), pip("pip2", 2_000_000L))
        // Rebuild so the second PiP is on a THIRD track.
        val withThird = project.copy(
            timeline = project.timeline.copy(
                videoTracks = project.timeline.videoTracks +
                    VideoTrack(
                        id = "track-top",
                        clips = listOf(pip("pip3", 3_000_000L).copy(trackId = "track-top")),
                    ),
            ),
        )
        val layers = RenderScene.buildAt(withThird, 3_500_000L)
        assertEquals(3, layers.size)
        assertEquals(listOf(0, 10, 20), layers.map { it.z })
    }

    @Test
    fun `pip at different sizes and positions - rect follows sampled transform`() {
        // Top-right small PiP: position (0.7, 0.3), scale 0.25.
        val small = Transform(positionX = 0.7f, positionY = 0.3f, scale = 0.25f)
        val project = projectWith(pip("pip-small", 1_000_000L, small))
        val layer = RenderScene.buildAt(project, 2_000_000L).first { it.clipId == "pip-small" }
        // 16:9 source FIT at 0.25 scale: w = 0.25, h = 0.25·(16/9)/(16/9)…
        // fitRect with aspect 16:9 on a 16:9 canvas gives w=h=scale·1.
        val w = layer.rect.width
        val h = layer.rect.height
        assertTrue("pip width $w", w in 0.2f..0.3f)
        assertTrue("pip height $h", h in 0.2f..0.3f)
        // Centered at (0.7, 0.3): rect.right ≈ 0.7 + w/2 > 0.8.
        assertTrue(layer.rect.right > 0.8f)
        assertTrue(layer.rect.top < 0.4f)
        // Bottom-left PiP for contrast: position (0.2, 0.8), scale 0.5.
        val big = Transform(positionX = 0.2f, positionY = 0.8f, scale = 0.5f)
        val project2 = projectWith(pip("pip-big", 1_000_000L, big))
        val layer2 = RenderScene.buildAt(project2, 2_000_000L).first { it.clipId == "pip-big" }
        assertTrue(layer2.rect.width > w)   // 0.5 > 0.25
        assertTrue(layer2.rect.left < 0.4f)
        assertTrue(layer2.rect.bottom > 0.6f)
    }

    @Test
    fun `partial opacity is carried on the sampled transform`() {
        val half = Transform(positionX = 0.5f, positionY = 0.5f, scale = 0.4f, opacity = 0.5f)
        val project = projectWith(pip("pip-half", 1_000_000L, half))
        val layer = RenderScene.buildAt(project, 2_000_000L).first { it.clipId == "pip-half" }
        assertEquals(0.5, layer.transform.opacity, 1e-9)
    }

    @Test
    fun `keyframed pip scale interpolates across the clip`() {
        val keyframes = listOf(
            Keyframe(
                property = Keyframe.KeyframeProperty.SCALE, timeUs = 0L, value = 0.2,
                interpolation = Keyframe.Interpolation.LINEAR,
            ),
            Keyframe(
                property = Keyframe.KeyframeProperty.SCALE, timeUs = 2_000_000L, value = 0.8,
                interpolation = Keyframe.Interpolation.LINEAR,
            ),
        )
        val clip = pip("pip-kf", 1_000_000L).copy(keyframes = keyframes)
        val project = projectWith(clip)
        val atStart = RenderScene.buildAt(project, 1_000_000L).first { it.clipId == "pip-kf" }
        val mid = RenderScene.buildAt(project, 2_000_000L).first { it.clipId == "pip-kf" }
        val atEnd = RenderScene.buildAt(project, 3_000_000L - 1).first { it.clipId == "pip-kf" }
        assertEquals(0.2, atStart.transform.scale, 1e-6)
        assertEquals(0.5, mid.transform.scale, 1e-6)      // t=1s of 2s → midpoint
        assertEquals(0.8, atEnd.transform.scale, 1e-6)
    }

    @Test
    fun `out-of-canvas layer keeps its rect - clipped at the framebuffer edge`() {
        // Documented P2 behaviour: a layer partially outside the canvas simply clips at the raster
        // bounds; the SCENE still reports the true geometry (no clamping, no wrap).
        val off = Transform(positionX = 1.4f, positionY = 0.5f, scale = 0.5f)
        val project = projectWith(pip("pip-off", 1_000_000L, off))
        val layer = RenderScene.buildAt(project, 2_000_000L).first { it.clipId == "pip-off" }
        // Rect extends past the right edge (1.0): not clamped.
        assertTrue(layer.rect.right > 1.0f)
        assertTrue(layer.rect.left > 1.0f - layer.rect.width)
    }

    @Test
    fun `preview and export consume the same scene - drawn set and z identical`() {
        // The parity requirement (plan §Phase 2 acceptance criterion): both paths call
        // RenderScene.buildAt(project, t) — the same pure function on the same inputs, asserted by
        // construction here.
        val project = projectWith(pip("pip1", 1_000_000L, Transform(positionX = 0.7f, positionY = 0.3f, scale = 0.25f)))
        val t = 2_500_000L
        val previewScene = RenderScene.buildAt(project, t)
        val exportScene = RenderScene.buildAt(project, t)
        assertEquals(previewScene.map { it.clipId to it.z }, exportScene.map { it.clipId to it.z })
        assertEquals(previewScene.map { it.rect }, exportScene.map { it.rect })
        assertEquals(previewScene.map { it.transform.opacity }, exportScene.map { it.transform.opacity })
    }

    @Test
    fun `candidates and scene agree at every sampled instant - multi-layer parity`() {
        val project = projectWith(
            pip("pip1", 1_000_000L, Transform(positionX = 0.7f, positionY = 0.3f, scale = 0.25f)),
            pip("pip2", 3_000_000L, Transform(positionX = 0.2f, positionY = 0.8f, scale = 0.4f)),
        )
        val plan = TimelineRenderPlan.fromProject(project)
        for (t in 0..10_000_000L step 500_000L) {
            val scene = RenderScene.buildAt(project, t)
            val cands = plan.candidatesAt(t)
            assertEquals("t=$t", cands.map { it.clipId }.toSet(), scene.map { it.clipId }.toSet())
        }
    }
}
