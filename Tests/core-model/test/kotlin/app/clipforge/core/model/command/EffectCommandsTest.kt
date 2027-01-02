package app.clipforge.core.model.command

import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EffectCommandsTest {

    private fun clipIdOf(s: EditingSession) =
        s.project.timeline.videoTracks[0].clips[0].id

    @Test
    fun addEffect_attachesToClip_persistsThroughRoundTrip() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = clipIdOf(session)
        val fx = EffectInstance(id = "fx1", typeId = "effect.brightness", parameters = mapOf("intensity" to 0.3))
        session.apply(AddEffectCommand(fx, clipId))

        assertEquals(1, session.project.effects.size)
        assertTrue(session.project.timeline.videoTracks[0].clips[0].effectIds.contains("fx1"))

        // Round trip keeps the effect attached.
        val restored = app.clipforge.core.model.serialization.ProjectSerialization.deserializeFile(
            app.clipforge.core.model.serialization.ProjectSerialization.serializeFile(session.project)
        )
        assertEquals(1, restored.effects.size)
        assertEquals("effect.brightness", restored.effects[0].typeId)
        assertTrue(restored.timeline.videoTracks[0].clips[0].effectIds.contains("fx1"))

        session.undo()
        assertTrue(session.project.effects.isEmpty())
        assertTrue(session.project.timeline.videoTracks[0].clips[0].effectIds.isEmpty())
    }

    @Test
    fun setParameter_sliderDragCoalesces() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = clipIdOf(session)
        session.apply(AddEffectCommand(
            EffectInstance(id = "fx1", typeId = "effect.contrast"), clipId
        ))
        repeat(30) { i ->
            session.apply(SetEffectParameterCommand("fx1", "intensity", i * 0.02))
        }
        assertEquals(0.58, session.project.effects[0].parameters["intensity"]!!, 0.001)
        session.undo()   // one undo reverts the whole drag
        // The parameter was ABSENT before the drag (fresh effect): undo must
        // Remove the key, not write 0.0 into it.
        assertNull(session.project.effects[0].parameters["intensity"])
    }

    @Test
    fun removeEffect_andUndo() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = clipIdOf(session)
        session.apply(AddEffectCommand(
            EffectInstance(id = "fx1", typeId = "effect.noir"), clipId
        ))
        session.apply(RemoveEffectCommand("fx1", clipId))
        assertTrue(session.project.effects.isEmpty())
        session.undo()
        assertEquals(1, session.project.effects.size)
    }
}
