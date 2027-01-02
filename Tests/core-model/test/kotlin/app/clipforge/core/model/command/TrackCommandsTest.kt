package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.OverlayTrack
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Track-management commands: lock/hide flags (all five track kinds), add track, and
 * remove-track's empty-only safety rule.
 */
class TrackCommandsTest {

    private val clipA = VideoClip(
        id = "a", trackId = "track-1", sourceRef = "src-1",
        sourceInUs = 0, sourceOutUs = 10_000_000L, timelineStartUs = 0,
    )

    private fun sessionWithAudio(vararg audio: AudioTrack): EditingSession {
        val project = TestProjects.sampleProject().copy(
            timeline = Timeline(
                videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(clipA))),
                audioTracks = audio.toList(),
            ),
        )
        return EditingSession(project)
    }

    // SetTrackFlagsCommand — lock

    @Test
    fun lockTrack_setsFlagAndUndoRestores() {
        val session = sessionWithAudio()
        session.apply(SetTrackFlagsCommand("track-1", locked = true))
        assertTrue(session.project.timeline.videoTracks[0].locked)
        assertFalse(session.project.timeline.videoTracks[0].hidden)

        session.undo()
        assertFalse(session.project.timeline.videoTracks[0].locked)
    }

    @Test
    fun lockTrack_worksOnAllTrackKinds() {
        val project = TestProjects.sampleProject().copy(
            timeline = Timeline(
                videoTracks = listOf(VideoTrack(id = "v")),
                overlayTracks = listOf(OverlayTrack(id = "o")),
                audioTracks = listOf(AudioTrack(id = "a")),
                textTracks = listOf(TextTrack(id = "t")),
                subtitleTracks = listOf(
                    app.clipforge.core.model.project.SubtitleTrack(id = "s", clips = listOf(
                        TextClip(id = "c1", trackId = "s", text = "hi",
                            sourceInUs = 0, sourceOutUs = 2_000_000L, timelineStartUs = 0),
                    )),
                ),
            ),
        )
        val session = EditingSession(project)
        listOf("v", "o", "a", "t", "s").forEach { id ->
            session.apply(SetTrackFlagsCommand(id, locked = true))
            assertTrue(
                "track $id should be locked",
                session.project.timeline.findTrack(id)!!.locked,
            )
        }
        // The clip on the subtitle track is untouched — only the flag changed.
        assertEquals(1, session.project.timeline.subtitleTracks[0].clips.size)
    }

    // SetTrackFlagsCommand — hide

    @Test
    fun hideTrack_setsFlagAndUndoRestores() {
        val session = sessionWithAudio(AudioTrack(id = "aud-1"))
        session.apply(SetTrackFlagsCommand("aud-1", hidden = true))
        assertTrue(session.project.timeline.audioTracks[0].hidden)
        assertFalse(session.project.timeline.audioTracks[0].locked)

        session.undo()
        assertFalse(session.project.timeline.audioTracks[0].hidden)
    }

    @Test
    fun setTrackFlags_unknownTrack_isNoOp() {
        val session = sessionWithAudio()
        session.apply(SetTrackFlagsCommand("nope", locked = true))
        assertEquals(TestProjects.sampleProject().timeline.videoTracks.size,
            session.project.timeline.videoTracks.size)
        assertNull(session.project.timeline.findTrack("nope"))
    }

    // AddTrackCommand

    @Test
    fun addTrack_appendsEmptyTrackOfRequestedKind() {
        val session = sessionWithAudio()
        session.apply(AddTrackCommand("overlay", "Logo 2"))
        assertEquals(1, session.project.timeline.overlayTracks.size)
        val added = session.project.timeline.overlayTracks[0]
        assertEquals("Logo 2", added.name)
        assertTrue(added.clips.isEmpty())
        assertFalse(added.locked)
        assertFalse(added.hidden)
    }

    @Test
    fun addTrack_undoRemoves_redoReAddsSameId() {
        val session = sessionWithAudio()
        session.apply(AddTrackCommand("audio", "Music 2"))
        val id = session.project.timeline.audioTracks[0].id
        assertEquals(1, session.project.timeline.audioTracks.size)

        session.undo()
        assertTrue("undo must remove the added track",
            session.project.timeline.audioTracks.isEmpty())

        session.redo()
        assertEquals("redo re-adds the SAME track (stable id)",
            id, session.project.timeline.audioTracks[0].id)
    }

    @Test
    fun addTrack_unsupportedKind_isNoOp() {
        val session = sessionWithAudio()
        session.apply(AddTrackCommand("video", "nope"))
        // video kind is not addable — project unchanged.
        assertEquals(TestProjects.sampleProject().timeline.videoTracks.size,
            session.project.timeline.videoTracks.size)
        assertTrue(session.project.timeline.overlayTracks.isEmpty())
    }

    // RemoveTrackCommand — empty-only safety

    @Test
    fun removeTrack_removesEmptyTrack() {
        val session = sessionWithAudio(AudioTrack(id = "aud-1", name = "Music"))
        session.apply(RemoveTrackCommand("aud-1"))
        assertTrue(session.project.timeline.audioTracks.isEmpty())
        session.undo()
        assertEquals("undo restores the removed track",
            1, session.project.timeline.audioTracks.size)
        assertEquals("Music", session.project.timeline.audioTracks[0].name)
    }

    @Test
    fun removeTrack_refusesNonEmptyTrack() {
        val session = sessionWithAudio(AudioTrack(id = "aud-1"))
        // main video track still holds clipA → refuse
        session.apply(RemoveTrackCommand("track-1"))
        assertEquals(1, session.project.timeline.videoTracks.size)
        assertEquals(1, session.project.timeline.videoTracks[0].clips.size)
    }

    @Test
    fun removeTrack_emptyVideoTrack_isAllowed() {
        val session = EditingSession(
            TestProjects.sampleProject().copy(
                timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1"))),
            ),
        )
        session.apply(RemoveTrackCommand("track-1"))
        assertTrue(session.project.timeline.videoTracks.isEmpty())
    }
}
