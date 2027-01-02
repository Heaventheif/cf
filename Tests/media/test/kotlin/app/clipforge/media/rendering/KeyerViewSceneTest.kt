package app.clipforge.media.rendering

import app.clipforge.core.model.rendering.ChromaKey
import app.clipforge.core.model.rendering.KeyerView
import app.clipforge.core.model.rendering.TransientOverride
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The keyer version reaches the layer from the clip extras; the diagnostic view only from the live override. */
class KeyerViewSceneTest {

    private val keyed = TestProjects.sampleProject().let { p ->
        val clip = p.timeline.videoTracks[0].clips[0].copy(
            extras = mapOf("chromaKey" to buildJsonObject { put("keyerVersion", 2.0); put("strength", 2.5) }),
        )
        p.copy(timeline = p.timeline.copy(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(clip)))))
    }

    @Test
    fun `a keyed clip decodes with its keyer version and settings`() {
        val ck = RenderScene.buildAt(keyed, 0L).single().chromaKey!!
        assertEquals(ChromaKey.KEYER_V2, ck.keyerVersion)
        assertEquals(2.5, ck.strength, 1e-9)
    }

    @Test
    fun `the diagnostic view comes from the live override of that clip only`() {
        assertEquals(KeyerView.RESULT, RenderScene.buildAt(keyed, 0L).single().keyerView)
        val mask = RenderScene.buildAt(keyed, 0L, TransientOverride("clip-1", keyerView = KeyerView.MASK)).single()
        assertEquals(KeyerView.MASK, mask.keyerView)
        // The clip's key settings are untouched by a view-only override.
        assertEquals(ChromaKey.KEYER_V2, mask.chromaKey!!.keyerVersion)
        val other = RenderScene.buildAt(keyed, 0L, TransientOverride("clip-9", keyerView = KeyerView.MASK)).single()
        assertEquals(KeyerView.RESULT, other.keyerView)
        // An unknown name falls back to the result.
        val odd = RenderScene.buildAt(keyed, 0L, TransientOverride("clip-1", keyerView = "x-ray")).single()
        assertEquals(KeyerView.RESULT, odd.keyerView)
    }

    @Test
    fun `an unkeyed clip has no chroma settings and shows the result`() {
        val layer = RenderScene.buildAt(TestProjects.sampleProject(), 0L).single()
        assertNull(layer.chromaKey)
        assertEquals(KeyerView.RESULT, layer.keyerView)
    }
}
