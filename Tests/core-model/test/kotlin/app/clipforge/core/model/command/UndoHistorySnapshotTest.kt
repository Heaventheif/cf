package app.clipforge.core.model.command

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The session-level contract the repository relies on degenerate input restores nothing and
 * never throws.
 */
class UndoHistorySnapshotTest {

    private fun renamed(p: EditorProject, name: String) =
        p.copy(metadata = p.metadata.copy(name = name))

    @Test
    fun `undoSnapshot returns the real states oldest to newest ending at the current project`() {
        val v0 = TestProjects.sampleProject("v0")
        val session = EditingSession(v0)
        session.apply(SnapshotCommand("e1", before = v0, after = renamed(v0, "v1")))
        session.apply(SnapshotCommand("e2", before = renamed(v0, "v1"), after = renamed(v0, "v2")))

        val snapshot = session.undoSnapshot()
        assertEquals(listOf("v0", "v1", "v2"), snapshot.states.map { it.metadata.name })
        assertEquals(2L, snapshot.revision)

        // The walk consumes nothing: the session still undoes both steps.
        session.undo()
        assertEquals("v1", session.project.metadata.name)
        session.undo()
        assertEquals("v0", session.project.metadata.name)
    }

    @Test
    fun `undoSnapshot works for coalesced drag commands and custom inverse commands`() {
        val v0 = TestProjects.sampleProject("v0")
        val session = EditingSession(v0)
        // A coalesced gesture: two drags with the same key merge into ONE entry
        // whose undo restores the PRE-gesture state.
        session.apply(
            SnapshotCommand("drag 1", coalesceKey = "drag-c1", before = v0, after = renamed(v0, "d1")),
        )
        session.apply(
            SnapshotCommand("drag 2", coalesceKey = "drag-c1", before = renamed(v0, "d1"), after = renamed(v0, "d2")),
        )
        // A command with custom (non-snapshot) inverse logic.
        session.apply(object : EditingCommand {
            override val description = "rename"
            override fun execute(project: EditorProject) = renamed(project, "custom")
            override fun undo(project: EditorProject) = renamed(project, "d2")
        })

        val chain = session.undoSnapshot().states.map { it.metadata.name }
        // d1 is never a reachable state: the merged gesture keeps the FIRST undo.
        assertEquals(listOf("v0", "d2", "custom"), chain)
    }

    @Test
    fun `restoreUndoStack round-trips undo through the whole persisted chain`() {
        val v0 = TestProjects.sampleProject("v0")
        val source = EditingSession(v0)
        source.apply(SnapshotCommand("e1", before = v0, after = renamed(v0, "v1")))
        source.apply(SnapshotCommand("e2", before = renamed(v0, "v1"), after = renamed(v0, "v2")))
        val snapshot = source.undoSnapshot()

        // "Reopen": a fresh session at the persisted newest state.
        val reopened = EditingSession(snapshot.states.last())
        assertFalse(reopened.canUndo)
        reopened.restoreUndoStack(snapshot.states)

        assertTrue(reopened.canUndo)
        // WP1: restored entries restore STRUCTURE only — the metadata of the CURRENT
        // project ("v2", renamed after the simulated restart) survives every undo.
        reopened.undo()
        assertEquals("v2", reopened.project.metadata.name)
        reopened.undo()
        assertEquals("v2", reopened.project.metadata.name)
        assertFalse(reopened.canUndo)
        // Undoing past the end is a no-op, not a crash.
        assertEquals("v2", reopened.undo().metadata.name)
    }

    @Test
    fun `restoreUndoStack ignores empty and single-state input`() {
        val session = EditingSession(TestProjects.sampleProject("solo"))
        session.restoreUndoStack(emptyList())
        assertFalse(session.canUndo)
        session.restoreUndoStack(listOf(session.project))
        assertFalse(session.canUndo)
        assertEquals("solo", session.project.metadata.name)
    }

    @Test
    fun `revision bumps on every undo-relevant mutation`() {
        val v0 = TestProjects.sampleProject("v0")
        val session = EditingSession(v0)
        assertEquals(0L, session.revision)
        session.apply(SnapshotCommand("e1", before = v0, after = renamed(v0, "v1")))
        assertEquals(1L, session.revision)
        session.undo()
        assertEquals(2L, session.revision)
        session.redo()
        assertEquals(3L, session.revision)
        session.replaceProjectPreservingHistory(renamed(v0, "renamed"))
        assertEquals(4L, session.revision)
        session.reset(v0)
        assertEquals(5L, session.revision)
        session.restoreUndoStack(listOf(v0, renamed(v0, "x")))
        assertEquals(6L, session.revision)
    }
}
