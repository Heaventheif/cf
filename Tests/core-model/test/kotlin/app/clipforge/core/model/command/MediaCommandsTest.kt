package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaCommandsTest {

    private fun videoSource(id: String = "v1") = VideoSource(
        id = id, uri = "content://media/$id", displayName = "$id.mp4",
        durationUs = 8_000_000L, width = 1920, height = 1080, fps = 30.0, hasAudio = true,
    )

    @Test
    fun addVideoClip_addsSourceAndClip_canvasFromFirstClip() {
        val session = EditingSession(TestProjects.sampleProject("Empty").let {
            it.copy(timeline = app.clipforge.core.model.project.Timeline())
        })
        val result = session.apply(AddVideoClipCommand(videoSource()))
        assertTrue(result.mediaSources.videos.any { it.id == "v1" })
        assertEquals(1, result.timeline.videoTracks[0].clips.size)
        assertEquals(8_000_000L, result.timeline.durationUs)
        // Canvas default from first clip (untouched sentinel).
        assertEquals(1920, result.canvas.width)
        assertEquals(1080, result.canvas.height)

        session.undo()
        assertTrue(session.project.mediaSources.videos.none { it.id == "v1" })
        assertTrue(session.project.timeline.videoTracks.all { it.clips.isEmpty() })
    }

    @Test
    fun addAudioClip_addsSourceAndSortedClip() {
        val session = EditingSession(TestProjects.sampleProject("Empty").let {
            it.copy(timeline = app.clipforge.core.model.project.Timeline())
        })
        session.apply(AddAudioClipCommand(
            AudioSource("a1", "content://audio/1", "music.mp3", 30_000_000L),
            timelineStartUs = 5_000_000L,
        ))
        val track = session.project.timeline.audioTracks.first { it.id == "audio-1" }
        assertEquals(1, track.clips.size)
        assertEquals(5_000_000L, track.clips[0].timelineStartUs)
        session.undo()
        // The auto-created track may remain, but it is empty and the source is gone.
        assertTrue(session.project.timeline.audioTracks.all { it.clips.isEmpty() })
        assertTrue(session.project.mediaSources.audio.isEmpty())
    }

    @Test
    fun addImageClip_defaultDuration() {
        val session = EditingSession(TestProjects.sampleProject("Empty").let {
            it.copy(timeline = app.clipforge.core.model.project.Timeline())
        })
        session.apply(AddImageClipCommand(
            ImageSource("img1", "content://images/1", "logo.png", 800, 600)
        ))
        assertEquals(AddImageClipCommand.DEFAULT_IMAGE_DURATION_US, session.project.timeline.durationUs)
    }

    @Test
    fun removeClip_thenUndoRestores() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = session.project.timeline.videoTracks[0].clips[0].id
        session.apply(RemoveClipCommand(clipId))
        assertTrue(session.project.timeline.videoTracks[0].clips.isEmpty())
        session.undo()
        assertEquals(1, session.project.timeline.videoTracks[0].clips.size)
        assertEquals(clipId, session.project.timeline.videoTracks[0].clips[0].id)
    }

    @Test
    fun renameProject_undo() {
        val session = EditingSession(TestProjects.sampleProject("Old"))
        session.apply(RenameProjectCommand("New Name"))
        assertEquals("New Name", session.project.metadata.name)
        session.undo()
        assertEquals("Old", session.project.metadata.name)
    }

    @Test
    fun addVideoClip_secondClipIsAppendedAfterTheFirst() {
        val session = EditingSession(TestProjects.sampleProject("Empty").let {
            it.copy(timeline = app.clipforge.core.model.project.Timeline())
        })
        session.apply(AddVideoClipCommand(videoSource("v1")))
        session.apply(AddVideoClipCommand(videoSource("v2")))
        val clips = session.project.timeline.videoTracks[0].clips
        assertEquals(2, clips.size)
        assertEquals(0L, clips[0].timelineStartUs)
        assertEquals(8_000_000L, clips[1].timelineStartUs)
        assertEquals(16_000_000L, session.project.timeline.durationUs)
    }
}
