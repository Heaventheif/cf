package app.clipforge.feature.editor

import app.clipforge.core.model.project.EffectInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The video Effects panel and the audio section each list ONLY their own effects (the two
 * projections filter by their schema) and resolve the same clip-order stack.
 */
class AudioEffectProjectionTest {

    private val videoFx = EffectInstance("v1", "effect.blur", mapOf("intensity" to 0.4))
    private val echo = EffectInstance("a1", "audio.fx.echo", mapOf("intensity" to 0.5, "delayMs" to 400.0))
    private val unknown = EffectInstance("u1", "plugin.mystery")

    private fun project(clip: app.clipforge.core.model.project.Clip): app.clipforge.core.model.project.EditorProject =
        app.clipforge.core.model.serialization.TestProjects.sampleProject().copy(
            timeline = app.clipforge.core.model.serialization.TestProjects.sampleProject().timeline.copy(
                videoTracks = listOf(
                    app.clipforge.core.model.project.VideoTrack(
                        id = "track-1",
                        clips = listOf(clip as app.clipforge.core.model.project.VideoClip),
                    ),
                ),
            ),
            effects = listOf(unknown, echo, videoFx),
        )

    private fun clipWith(vararg ids: String): app.clipforge.core.model.project.VideoClip =
        app.clipforge.core.model.serialization.TestProjects.sampleProject().timeline.videoTracks[0].clips[0]
            .copy(effectIds = ids.toList())

    @Test
    fun `effectUis lists video effects only and audioEffectUis lists audio effects only`() {
        val sel = clipWith("a1", "v1", "u1")
        val inspector = TimelineSelectionInspector()
        val p = project(sel)
        assertEquals(listOf("v1"), inspector.effectUis(p, sel).map { it.id })
        assertEquals(listOf("a1"), inspector.audioEffectUis(p, sel).map { it.id })
    }

    @Test
    fun `audioEffectUis carries the schema ranges and validated live values`() {
        val loud = echo.copy(parameters = mapOf("intensity" to 7.0, "delayMs" to 333.0))
        val sel = clipWith(loud.id)
        val p = project(sel).copy(effects = listOf(loud))
        val ui = TimelineSelectionInspector().audioEffectUis(p, sel).single()
        assertEquals("Echo", ui.label)
        val intensity = ui.params.first { it.key == "intensity" }
        assertEquals(1.0, intensity.value, 0.0)          // clamped to the schema range
        val delay = ui.params.first { it.key == "delayMs" }
        assertEquals(333.0, delay.value, 0.0)
        assertEquals(10.0, delay.min, 0.0)
        assertEquals(1000.0, delay.max, 0.0)
    }

    @Test
    fun `defaultParamsFor returns the audio schema defaults for audio effects`() {
        val inspector = TimelineSelectionInspector()
        val defaults = inspector.defaultParamsFor("audio.dynamics.compressor")
        assertEquals(1.0, defaults["intensity"]!!, 0.0)
        assertEquals(-18.0, defaults["thresholdDb"]!!, 0.0)
        assertEquals(4.0, defaults["ratio"]!!, 0.0)
        // Video defaults are unchanged.
        assertEquals(0.2, inspector.defaultParamsFor("effect.brightness")["intensity"]!!, 1e-9)
        assertTrue(inspector.defaultParamsFor("plugin.mystery").isEmpty())
    }
}
