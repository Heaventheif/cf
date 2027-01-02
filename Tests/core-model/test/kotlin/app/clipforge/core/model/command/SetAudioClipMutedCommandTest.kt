package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P4.18: the AudioClip's OWN mute flag — SetAudioClipMutedCommand + TrackLockGate + undo/redo.
 */
class SetAudioClipMutedCommandTest {

    private fun project(locked: Boolean = false, hidden: Boolean = false): EditorProject {
        val audio = AudioClip(
            id = "au-1", trackId = "a-1", sourceRef = "src-1",
            sourceInUs = 0L, sourceOutUs = 4_000_000L, timelineStartUs = 0L,
        )
        return EditorProject(
            metadata = ProjectMetadata(projectId = "p", name = "p", createdAt = 1L, updatedAt = 1L),
            timeline = Timeline(
                audioTracks = listOf(
                    AudioTrack(id = "a-1", clips = listOf(audio), locked = locked, hidden = hidden),
                ),
            ),
        )
    }

    private fun clipOf(p: EditorProject): AudioClip =
        p.timeline.audioTracks[0].clips.single()

    @Test
    fun `mute sets the clip flag and undo restores it`() {
        val session = EditingSession(project())
        assertFalse(clipOf(session.project).muted)

        session.apply(SetAudioClipMutedCommand("au-1", muted = true))
        assertTrue(clipOf(session.project).muted)

        session.undo()
        assertFalse(clipOf(session.project).muted)

        session.redo()
        assertTrue(clipOf(session.project).muted)
    }

    @Test
    fun `unmutting a muted clip works and round-trips`() {
        val base = project().let { p ->
            p.copy(timeline = p.timeline.copy(
                audioTracks = p.timeline.audioTracks.map { t ->
                    t.copy(clips = t.clips.map { c -> c.copy(muted = true) })
                },
            ))
        }
        val session = EditingSession(base)

        session.apply(SetAudioClipMutedCommand("au-1", muted = false))
        assertFalse(clipOf(session.project).muted)
        session.undo()
        assertTrue(clipOf(session.project).muted)
    }

    @Test
    fun `the track lane's mute stays untouched - the flags are independent`() {
        val session = EditingSession(project())
        val laneMutedBefore = session.project.timeline.audioTracks[0].muted

        session.apply(SetAudioClipMutedCommand("au-1", muted = true))

        assertEquals(laneMutedBefore, session.project.timeline.audioTracks[0].muted)
        assertTrue(clipOf(session.project).muted)
    }

    @Test
    fun `TrackLockGate blocks the command on locked and hidden tracks`() {
        assertTrue(TrackLockGate.isBlocked(SetAudioClipMutedCommand("au-1", true), project(locked = true)))
        assertTrue(TrackLockGate.isBlocked(SetAudioClipMutedCommand("au-1", true), project(hidden = true)))
        assertFalse(TrackLockGate.isBlocked(SetAudioClipMutedCommand("au-1", true), project()))
    }

    @Test
    fun `undoing on a vanished clip is a no-op not a crash`() {
        val session = EditingSession(project())
        val cmd = SetAudioClipMutedCommand("au-1", true)
        session.apply(cmd)
        // The clip is gone (deleted): undo must not throw nor mutate anything.
        val afterDelete = session.project.copy(timeline = session.project.timeline.copy(audioTracks = emptyList()))
        val undone = cmd.undo(afterDelete)
        assertEquals(afterDelete, undone)
    }
}
