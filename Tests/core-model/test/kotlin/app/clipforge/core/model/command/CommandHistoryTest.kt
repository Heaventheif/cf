package app.clipforge.core.model.command

import app.clipforge.core.model.project.Canvas
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandHistoryTest {

    private fun renamed(p: EditorProject, name: String) =
        p.copy(metadata = p.metadata.copy(name = name))

    private class RenameCommand(
        private val from: String,
        private val to: String,
    ) : EditingCommand {
        override val description = "rename $from -> $to"
        override fun execute(project: EditorProject) = renamed(project, to)
        override fun undo(project: EditorProject) = renamed(project, from)
        private fun renamed(p: EditorProject, n: String) = p.copy(metadata = p.metadata.copy(name = n))
    }

    @Test
    fun undoRedo_worksAcrossThreeCommandTypes() {
        val session = EditingSession(TestProjects.sampleProject("v0"))

        // Type 1: rename
        session.apply(RenameCommand("v0", "A"))
        assertEquals("A", session.project.metadata.name)

        // Type 2: canvas change
        session.apply(object : EditingCommand {
            override val description = "canvas 1:1"
            override fun execute(project: EditorProject) =
                project.copy(canvas = Canvas.from(Canvas.AspectRatio.R1_1))
            override fun undo(project: EditorProject) =
                project.copy(canvas = Canvas.from(Canvas.AspectRatio.R16_9))
        })
        assertEquals(Canvas.AspectRatio.R1_1, session.project.canvas.aspectRatio)

        // Type 3: trim clip
        val beforeTrim = session.project
        session.apply(object : EditingCommand {
            override val description = "trim"
            override fun execute(project: EditorProject) =
                project.copy(timeline = project.timeline.copy(
                    videoTracks = project.timeline.videoTracks.map { t ->
                        t.copy(clips = t.clips.map { c -> c.copy(sourceOutUs = c.sourceOutUs / 2) })
                    }
                ))
            override fun undo(project: EditorProject) = beforeTrim
        })

        // Undo all three in reverse order: first undo removes the trim
        // (canvas is still 1:1 at that point).
        session.undo(); assertEquals(Canvas.AspectRatio.R1_1, session.project.canvas.aspectRatio)
        session.undo(); assertEquals(Canvas.AspectRatio.R16_9, session.project.canvas.aspectRatio)
        session.undo(); assertEquals("v0", session.project.metadata.name)
        assertFalse(session.canUndo)

        // Redo all three.
        session.redo(); assertEquals("A", session.project.metadata.name)
        session.redo(); assertEquals(Canvas.AspectRatio.R1_1, session.project.canvas.aspectRatio)
        session.redo(); assertEquals("A", session.project.metadata.name) // trim redo keeps name
        assertEquals(
            beforeTrim.timeline.videoTracks[0].clips[0].sourceOutUs / 2,
            session.project.timeline.videoTracks[0].clips[0].sourceOutUs,
        )
        assertFalse(session.canRedo)
    }

    @Test
    fun coalescing_consecutiveDragCommands_keepsSingleEntry() {
        val history = CommandHistory(maxEntries = 10)
        var project = TestProjects.sampleProject()
        repeat(20) { i ->
            val before = project
            val after = renamed(project, "step $i")
            val cmd = SnapshotCommand(
                description = "drag $i",
                coalesceKey = "drag-clip-1",
                before = before,
                after = after,
            )
            project = cmd.execute(project)
            history.push(cmd)
        }
        assertEquals(1, history.size)
        assertTrue(history.canUndo)
    }

    @Test
    fun nonCoalescedCommands_allKept() {
        val history = CommandHistory(maxEntries = 10)
        var project = TestProjects.sampleProject()
        repeat(5) { i ->
            val before = project
            val after = renamed(project, "e$i")
            val cmd = SnapshotCommand("edit $i", before = before, after = after)
            project = cmd.execute(project)
            history.push(cmd)
        }
        assertEquals(5, history.size)
    }

    @Test
    fun maxEntries_dropsOldest() {
        val history = CommandHistory(maxEntries = 3)
        var project = TestProjects.sampleProject()
        repeat(6) { i ->
            val before = project
            val after = renamed(project, "n$i")
            val cmd = SnapshotCommand("e$i", before = before, after = after)
            project = cmd.execute(project)
            history.push(cmd)
        }
        assertEquals(3, history.size)
    }
}
