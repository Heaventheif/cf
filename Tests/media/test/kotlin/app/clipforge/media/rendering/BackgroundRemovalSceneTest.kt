package app.clipforge.media.rendering

import app.clipforge.core.model.rendering.BackgroundRemoval
import app.clipforge.core.model.rendering.TransientOverride
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Background-removal settings reach the rendered layer from the clip extras / the live override. */
class BackgroundRemovalSceneTest {

    private fun projectWithThreshold(threshold: Double) = TestProjects.sampleProject().let { p ->
        val clip = p.timeline.videoTracks[0].clips[0].copy(
            extras = mapOf(
                BackgroundRemoval.EXTRA_KEY to buildJsonObject {
                    put("threshold", threshold)
                    put("replacement", BackgroundRemoval.REPLACE_COLOR)
                },
            ),
        )
        p.copy(timeline = p.timeline.copy(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(clip)))))
    }

    @Test
    fun `clip extras decode into the layer`() {
        val layer = RenderScene.buildAt(projectWithThreshold(0.6), 0L).single()
        assertEquals(0.6, layer.backgroundRemoval!!.threshold, 1e-9)
        assertEquals(BackgroundRemoval.REPLACE_COLOR, layer.backgroundRemoval!!.replacement)
        assertNull(RenderScene.buildAt(TestProjects.sampleProject(), 0L).single().backgroundRemoval)
    }

    @Test
    fun `live override replaces or switches off the cutout`() {
        val project = projectWithThreshold(0.6)
        val live = BackgroundRemoval.Settings(threshold = 0.2)
        val dragged = RenderScene.buildAt(
            project, 0L,
            TransientOverride("clip-1", backgroundRemoval = live, hasBackgroundRemoval = true),
        ).single()
        assertEquals(0.2, dragged.backgroundRemoval!!.threshold, 1e-9)
        // Dragging the switch off: the override says "no cutout" although the clip has extras.
        val off = RenderScene.buildAt(
            project, 0L,
            TransientOverride("clip-1", backgroundRemoval = null, hasBackgroundRemoval = true),
        ).single()
        assertNull(off.backgroundRemoval)
        // Another clip's drag leaves this clip alone.
        val other = RenderScene.buildAt(
            project, 0L,
            TransientOverride("clip-9", backgroundRemoval = live, hasBackgroundRemoval = true),
        ).single()
        assertEquals(0.6, other.backgroundRemoval!!.threshold, 1e-9)
    }

    @Test
    fun `matte range brackets the alpha step`() {
        val s = BackgroundRemoval.Settings(threshold = 0.5, edgeFeather = 0.2, edgeShift = 0.3)
        val (low, high) = BackgroundRemoval.matteRange(s)
        assertEquals(0.0, BackgroundRemoval.alphaFor(low, s), 1e-9)
        assertEquals(1.0, BackgroundRemoval.alphaFor(high, s), 1e-9)
        assertEquals(0.5, BackgroundRemoval.alphaFor((low + high) / 2, s), 1e-9)
        assertEquals(0.65, (low + high) / 2, 1e-9)
    }
}
