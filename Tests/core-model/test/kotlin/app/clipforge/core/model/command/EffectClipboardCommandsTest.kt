package app.clipforge.core.model.command

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Duplicate-effect and paste-settings commands: execute and undo restore the exact state. */
class EffectClipboardCommandsTest {

    private val fx = EffectInstance(id = "fx-a", typeId = "effect.blur", parameters = mapOf("intensity" to 0.4))
    private val project = EditorProject(
        metadata = ProjectMetadata("p", "p", 0L, 0L),
        timeline = app.clipforge.core.model.project.Timeline(
            videoTracks = listOf(VideoTrack("tr", clips = listOf(VideoClip("c1", "tr", "src", effectIds = listOf("fx-a", "fx-b"))))),
        ),
        effects = listOf(fx, EffectInstance(id = "fx-b", typeId = "effect.glow")),
    )

    @Test
    fun `duplicate inserts a copy right after the original and undo removes it`() {
        val cmd = DuplicateEffectCommand("fx-a")
        val out = cmd.execute(project)
        val ids = (out.timeline.videoTracks[0].clips[0]).effectIds
        assertEquals(3, ids.size)
        assertEquals("fx-a", ids[0])
        assertEquals("fx-b", ids[2])   // the copy sits between the original and its next effect
        val copy = out.effects.first { it.id == ids[1] }
        assertEquals(fx.typeId, copy.typeId)
        assertEquals(fx.parameters, copy.parameters)
        assertEquals(project, cmd.undo(out))
    }

    @Test
    fun `duplicate of an unknown effect changes nothing`() {
        assertEquals(project, DuplicateEffectCommand("nope").execute(project))
    }

    @Test
    fun `paste replaces parameters and keyframes and undo restores them`() {
        val keyframes = listOf(Keyframe(Keyframe.KeyframeProperty.EFFECT_INTENSITY, 0L, 0.2))
        val cmd = PasteEffectSettingsCommand("fx-b", mapOf("intensity" to 0.9), keyframes)
        val out = cmd.execute(project)
        val pasted = out.effects.first { it.id == "fx-b" }
        assertEquals(0.9, pasted.parameters["intensity"]!!, 0.0)
        assertEquals(keyframes, pasted.keyframes)
        assertEquals(project, cmd.undo(out))
        assertEquals(project, PasteEffectSettingsCommand("nope", emptyMap(), emptyList()).execute(project))
    }
}
