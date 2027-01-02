package app.clipforge.media.rendering

import app.clipforge.core.model.animation.TextAnimation
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.media.export.ExportBackendRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Text animations reach the layer geometry (rect), not only the opacity. */
class TextAnimationSceneTest {

    private fun project(settings: app.clipforge.core.model.animation.TextAnimation.Settings): app.clipforge.core.model.project.EditorProject {
        val base = TestProjects.sampleProject()
        val clip = app.clipforge.core.model.project.TextClip(
            id = "t1", trackId = "tt", text = "Hello", sourceOutUs = 2_000_000L,
            extras = mapOf(
                app.clipforge.core.model.animation.TextAnimation.EXTRA_KEY to
                    app.clipforge.core.model.animation.TextAnimation.encode(settings),
            ),
        )
        val track = app.clipforge.core.model.project.TextTrack("tt", clips = listOf(clip))
        return base.copy(timeline = base.timeline.copy(textTracks = listOf(track)))
    }

    @Test
    fun `a zoom entrance scales the text rect and slides move it`() {
        val zoom = project(
            app.clipforge.core.model.animation.TextAnimation.Settings(
                entrance = app.clipforge.core.model.animation.TextAnimation.Entrance.ZOOM, inDurationUs = 1_000_000L,
            ),
        )
        val start = RenderScene.buildAt(zoom, 0L).first { it.clipId == "t1" }
        val end = RenderScene.buildAt(zoom, 1_500_000L).first { it.clipId == "t1" }
        assertTrue(start.rect.width < end.rect.width * 0.7f)
        assertEquals(0.0, start.transform.opacity, 1e-6)
        assertEquals(1.0, end.transform.opacity, 1e-6)
        assertEquals(1.0, end.transform.scale, 1e-6)

        val slide = project(
            app.clipforge.core.model.animation.TextAnimation.Settings(
                entrance = app.clipforge.core.model.animation.TextAnimation.Entrance.SLIDE, inDurationUs = 1_000_000L,
            ),
        )
        val slid = RenderScene.buildAt(slide, 0L).first { it.clipId == "t1" }
        val settled = RenderScene.buildAt(slide, 1_500_000L).first { it.clipId == "t1" }
        assertTrue("entrance slide starts lower", slid.rect.bottom < settled.rect.bottom - 0.05f)
        assertEquals(settled.rect.width, slid.rect.width, 1e-5f)
    }

    @Test
    fun `an animated text clip forces the GL export backend`() {
        val animated = project(
            app.clipforge.core.model.animation.TextAnimation.Settings(loop = app.clipforge.core.model.animation.TextAnimation.Loop.FLOAT),
        )
        assertTrue(app.clipforge.media.export.ExportBackendRouter.hasStyledText(animated))
    }

    @Test
    fun `a clip with no active animation carries no sample`() {
        val plain = project(app.clipforge.core.model.animation.TextAnimation.Settings())
        val layer = RenderScene.buildAt(plain, 500_000L).first { it.clipId == "t1" }
        assertEquals(null, layer.textVisibleFraction)
        assertEquals(1.0, layer.transform.opacity, 1e-6)
        val rest = RenderScene.buildAt(plain, 500_000L).first { it.clipId == "t1" }.rect
        assertEquals(rest.width, layer.rect.width, 1e-6f)
    }
}
