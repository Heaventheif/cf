package app.clipforge.core.model.audio

import app.clipforge.core.model.command.SetFadeShapeCommand
import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fade curves: endpoints, the equal-power midpoint, and the undoable shape command. */
class FadeShapeTest {

    @Test
    fun `every curve runs from silence to unity and equal power crosses at minus three dB`() {
        for (shape in FadeShape.entries) {
            assertEquals(shape.name, 0.0, shape.gainAt(0.0), 1e-9)
            assertEquals(shape.name, 1.0, shape.gainAt(1.0), 1e-9)
            var last = -1.0
            for (i in 0..20) {
                val g = shape.gainAt(i / 20.0)
                assertTrue("$shape monotonic at $i", g >= last - 1e-12)
                last = g
            }
        }
        assertEquals(0.7071, FadeShape.EQUAL_POWER.gainAt(0.5), 1e-4)
        // Two equal-power fades crossing each other sum to constant power.
        for (i in 0..10) {
            val t = i / 10.0
            val power = FadeShape.EQUAL_POWER.gainAt(t).pow(2) + FadeShape.EQUAL_POWER.gainAt(1 - t).pow(2)
            assertEquals(1.0, power, 1e-9)
        }
        assertTrue(FadeShape.EXPONENTIAL.gainAt(0.5) < FadeShape.LINEAR.gainAt(0.5))
        assertTrue(FadeShape.LOGARITHMIC.gainAt(0.5) > FadeShape.LINEAR.gainAt(0.5))
    }

    @Test
    fun `decode maps unknown and null to linear and the command round-trips`() {
        assertEquals(FadeShape.LINEAR, FadeShape.decode(null))
        assertEquals(FadeShape.LINEAR, FadeShape.decode("nope"))
        assertEquals(FadeShape.EQUAL_POWER, FadeShape.decode("EQUAL_POWER"))
        val clip = AudioClip(id = "a1", trackId = "t", sourceRef = "s")
        val project = EditorProject(
            metadata = ProjectMetadata("p", "p", 0L, 0L),
            timeline = app.clipforge.core.model.project.Timeline(audioTracks = listOf(AudioTrack("t", clips = listOf(clip)))),
        )
        val cmd = SetFadeShapeCommand("a1", FadeShape.EXPONENTIAL)
        val applied = cmd.execute(project)
        assertEquals("EXPONENTIAL", (applied.timeline.audioTracks[0].clips[0] as AudioClip).fadeShape)
        assertEquals(project, cmd.undo(applied))
        val linear = SetFadeShapeCommand("a1", null).execute(applied)
        assertNull((linear.timeline.audioTracks[0].clips[0] as AudioClip).fadeShape)
        assertEquals(project, SetFadeShapeCommand("missing", FadeShape.LOGARITHMIC).execute(project))
    }

    private fun Double.pow(n: Int): Double = Math.pow(this, n.toDouble())
}
