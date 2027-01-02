package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The LUT id of a clip becomes part of a file path (`luts/<id>.cube`), so only a plain name is
 * accepted, and the command stores and restores it undoably.
 */
class SetClipLutCommandTest {

    private fun project(): EditorProject {
        val audio =
            AudioClip(
                id = "au-1",
                trackId = "a-1",
                sourceRef = "src-1",
                sourceInUs = 0L,
                sourceOutUs = 4_000_000L,
                timelineStartUs = 0L,
            )
        return EditorProject(
            metadata = ProjectMetadata(projectId = "p", name = "p", createdAt = 1L, updatedAt = 1L),
            timeline = Timeline(audioTracks = listOf(AudioTrack(id = "a-1", clips = listOf(audio)))),
        )
    }

    @Test
    fun `a stored LUT id is a plain name`() {
        val uuid = "3f2a9c1e-7b4d-4e8a-9c2f-1d5e6a7b8c9d"
        assertTrue(SetClipLutCommand.isStoredLutId(uuid))
        assertTrue(SetClipLutCommand.isStoredLutId("warm_C-1"))
        for (bad in
            listOf(
                "",
                ".",
                "..",
                "../../databases/clipforge",
                "a/b",
                "a\\b",
                "a.b",
                "a b",
                "a\u0000b",
                "x".repeat(65),
            )) {
            assertFalse("should refuse '$bad'", SetClipLutCommand.isStoredLutId(bad))
        }
    }

    @Test
    fun `the command sets removes and restores the id`() {
        val session = EditingSession(project())
        assertNull(session.project.timeline.audioTracks[0].clips.single().extras[SetClipLutCommand.EXTRA_KEY])

        session.apply(SetClipLutCommand("au-1", "lut-1"))
        assertEquals(JsonPrimitive("lut-1"), session.project.timeline.audioTracks[0].clips.single().extras[SetClipLutCommand.EXTRA_KEY])

        session.undo()
        assertNull(session.project.timeline.audioTracks[0].clips.single().extras[SetClipLutCommand.EXTRA_KEY])

        session.redo()
        assertEquals(JsonPrimitive("lut-1"), session.project.timeline.audioTracks[0].clips.single().extras[SetClipLutCommand.EXTRA_KEY])

        session.apply(SetClipLutCommand("au-1", null))
        assertNull(session.project.timeline.audioTracks[0].clips.single().extras[SetClipLutCommand.EXTRA_KEY])
        session.undo()
        assertEquals(JsonPrimitive("lut-1"), session.project.timeline.audioTracks[0].clips.single().extras[SetClipLutCommand.EXTRA_KEY])
    }

    @Test
    fun `an id that could leave the LUT folder is refused and changes nothing`() {
        val session = EditingSession(project())
        try {
            session.apply(SetClipLutCommand("au-1", "../../databases/clipforge"))
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            // expected
        }
        assertNull(session.project.timeline.audioTracks[0].clips.single().extras[SetClipLutCommand.EXTRA_KEY])
    }
}
