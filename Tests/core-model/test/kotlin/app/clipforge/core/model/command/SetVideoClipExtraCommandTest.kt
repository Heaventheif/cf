package app.clipforge.core.model.command

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.serialization.TestProjects
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stage E regression: SetVideoClipExtraCommand is the editing surface for blend mode / mask /
 * chroma key (clip `extras`). It must write, remove and undo cleanly, and the values must be
 * what RenderScene parses (same schema).
 */
class SetVideoClipExtraCommandTest {

    private fun project(): EditorProject = TestProjects.sampleProject()

    @Test
    fun `set blend mode writes the extras entry`() {
        val cmd = SetVideoClipExtraCommand("clip-1", "blendMode", JsonPrimitive("MULTIPLY"))
        val out = cmd.execute(project())
        val clip = out.timeline.videoTracks[0].clips[0]
        assertEquals("MULTIPLY", (clip.extras["blendMode"] as JsonPrimitive).content)
    }

    @Test
    fun `null value removes the entry`() {
        var p = project()
        p = SetVideoClipExtraCommand("clip-1", "blendMode", JsonPrimitive("SCREEN")).execute(p)
        assertTrue(p.timeline.videoTracks[0].clips[0].extras.containsKey("blendMode"))
        p = SetVideoClipExtraCommand("clip-1", "blendMode", null).execute(p)
        assertNull(p.timeline.videoTracks[0].clips[0].extras["blendMode"])
    }

    @Test
    fun `undo restores the pre-edit state`() {
        val cmd = SetVideoClipExtraCommand(
            "clip-1", "chromaKey",
            buildJsonObject {
                put("tolerance", 0.4)
                put("softness", 0.2)
                put("spillSuppression", 0.6)
            },
        )
        val original = project()
        val edited = cmd.execute(original)
        assertTrue(edited.timeline.videoTracks[0].clips[0].extras.containsKey("chromaKey"))
        val undone = cmd.undo(edited)
        assertFalse(undone.timeline.videoTracks[0].clips[0].extras.containsKey("chromaKey"))
        assertEquals(original, undone)
    }

    @Test
    fun `mask round trip uses the schema render scene parses`() {
        val maskJson = buildJsonObject {
            put("shape", "ELLIPSE")
            put("centerX", 0.5); put("centerY", 0.5)
            put("halfWidth", 0.25); put("halfHeight", 0.25)
            put("feather", 0.1)
            put("invert", 0.0)
        }
        val out = SetVideoClipExtraCommand("clip-1", "mask", maskJson).execute(project())
        val clip = out.timeline.videoTracks[0].clips[0]
        val obj = clip.extras["mask"] as kotlinx.serialization.json.JsonObject
        // RenderScene.maskFor reads exactly these fields.
        assertEquals("ELLIPSE", (obj["shape"] as JsonPrimitive).content)
        assertEquals(0.25, (obj["halfWidth"] as JsonPrimitive).content.toDouble(), 1e-9)
        assertEquals(0.1, (obj["feather"] as JsonPrimitive).content.toDouble(), 1e-9)
        // (RenderScene.maskFor reads exactly these field names — the schema parity is additionally
        // pinned by the :media module's RenderSceneTest mask parsing cases.)
    }

    @Test
    fun `unknown clip is a no-op`() {
        val cmd = SetVideoClipExtraCommand("clip-x", "blendMode", JsonPrimitive("ADD"))
        val p = project()
        assertEquals(p, cmd.execute(p))
    }
}
