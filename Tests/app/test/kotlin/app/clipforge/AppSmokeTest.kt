package app.clipforge

import app.clipforge.core.model.command.AddTextClipCommand
import app.clipforge.core.model.project.EditorProject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSmokeTest {

    private fun emptyProject() = EditorProject(
        metadata = app.clipforge.core.model.project.ProjectMetadata("p", "test", 0L, 0L),
    )

    /**
     * Two edits of the same kind must never produce colliding clip ids — id-keyed operations
     * (remove/move/trim/select) would hit both.
     */
    @Test
    fun repeatedCommandsGenerateUniqueClipIds() {
        val base = emptyProject()
        val a = AddTextClipCommand(text = "a", timelineStartUs = 0).execute(base)
        val b = AddTextClipCommand(text = "b", timelineStartUs = 0).execute(base)
        val idsA = a.timeline.textTracks.flatMap { it.clips }.map { it.id }
        val idsB = b.timeline.textTracks.flatMap { it.clips }.map { it.id }
        assertEquals(1, idsA.size)
        assertEquals(1, idsB.size)
        assertNotEquals("clip ids must be unique across command instances", idsA[0], idsB[0])
    }

    /** Undo must restore the pre-edit state for a simple add (an empty
     *  text track shell may remain — tracks materialize on first use). */
    @Test
    fun addThenUndoRestoresEmptyProject() {
        val base = emptyProject()
        val cmd = AddTextClipCommand(text = "hello", timelineStartUs = 1_000_000L)
        val edited = cmd.execute(base)
        assertTrue(edited.timeline.textTracks.first { it.id == "text-1" }.clips.isNotEmpty())
        val undone = cmd.undo(edited)
        assertTrue(
            "undo must remove the added clip",
            undone.timeline.textTracks.flatMap { it.clips }.isEmpty(),
        )
    }

    /**
     * A composite command (the shape behind "insert at playhead", freeze frame and every
     * multi-step editing gesture) must undo as ONE atomic step: both children's effects disappear
     * together, never half-undone — otherwise the timeline shows state NO editor operation ever
     * produced.
     */
    @Test
    fun compositeUndoIsAtomic() {
        val base = emptyProject()
        val composite = app.clipforge.core.model.command.CompositeCommand(
            "insert two texts",
            listOf(
                AddTextClipCommand(text = "one", timelineStartUs = 0),
                AddTextClipCommand(text = "two", timelineStartUs = 2_000_000L),
            ),
        )
        val edited = composite.execute(base)
        assertEquals(2, edited.timeline.textTracks.flatMap { it.clips }.size)

        val undone = composite.undo(edited)
        assertTrue(
            "undo of a composite must remove every child's edit atomically",
            undone.timeline.textTracks.flatMap { it.clips }.isEmpty(),
        )
    }
}
