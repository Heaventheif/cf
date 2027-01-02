package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the review-round fixes (13 review+debug iterations) SplitClipCommand
 * no-ops (never crashes) on degenerate <2µs clips.
 */
class ReviewRoundFixesTest {

    private fun twoTrackProject() = TestProjects.sampleProject().let {
        it.copy(timeline = it.timeline.copy(
            videoTracks = listOf(
                it.timeline.videoTracks[0],
                VideoTrack(id = "track-2", clips = emptyList()),
            )
        ))
    }

    // MoveClipToTrackCommand

    @Test
    fun moveClip_rewritesItsOwnTrackId() {
        val session = EditingSession(twoTrackProject())
        session.apply(MoveClipToTrackCommand("clip-1", "track-2"))
        val moved = session.project.timeline.videoTracks[1].clips.single()
        assertEquals("track-2", moved.trackId)
        assertTrue(session.project.timeline.videoTracks[0].clips.isEmpty())
        session.apply(MoveClipToTrackCommand("clip-1", "track-1"))
        val back = session.project.timeline.videoTracks[0].clips.single()
        assertEquals("track-1", back.trackId)
        assertTrue(session.project.timeline.videoTracks[1].clips.isEmpty())
    }

    // Add*ClipCommand track order + unique ids

    @Test
    fun addVideoClip_keepsTrackListOrderStable() {
        val session = EditingSession(
            TestProjects.sampleProject().copy(
                timeline = app.clipforge.core.model.project.Timeline(
                    videoTracks = listOf(
                        VideoTrack(id = "track-1"),
                        VideoTrack(id = "track-2"),
                    )
                )
            )
        )
        session.apply(
            AddVideoClipCommand(
                VideoSource("v9", "content://media/9", "v9.mp4", 5_000_000L, 1920, 1080, 30.0, hasAudio = true),
                trackId = "track-1",
            )
        )
        // The track list order must NOT change (lane order = layer order).
        assertEquals(listOf("track-1", "track-2"), session.project.timeline.videoTracks.map { it.id })
        assertEquals(1, session.project.timeline.videoTracks[0].clips.size)
    }

    @Test
    fun addVideoClip_sameSourceTwice_uniqueIdsNoDuplicateSource() {
        val session = EditingSession(
            TestProjects.sampleProject().copy(
                timeline = app.clipforge.core.model.project.Timeline()
            )
        )
        val source = VideoSource("v1", "content://media/1", "a.mp4", 8_000_000L, 1920, 1080, 30.0, hasAudio = true)
        session.apply(AddVideoClipCommand(source))
        session.apply(AddVideoClipCommand(source))
        val clips = session.project.timeline.videoTracks[0].clips
        assertEquals(2, clips.size)
        assertEquals(2, clips.map { it.id }.toSet().size)
        // Exactly ONE videos entry for v1 (the base project also carries src-1).
        assertEquals(1, session.project.mediaSources.videos.count { it.id == "v1" })
        // Undo removes ONLY the second add: the first clip of the same source and the
        // source entry itself must survive.
        session.undo()
        assertEquals(1, session.project.timeline.videoTracks[0].clips.size)
        assertEquals(1, session.project.mediaSources.videos.count { it.id == "v1" })
    }

    // SetClipSpeedCommand undo restores mute state

    @Test
    fun setSpeed_muteThenUndo_restoresUnmuted() {
        val session = EditingSession(TestProjects.sampleProject())
        session.apply(SetClipSpeedCommand("clip-1", 2.0, muteAudio = true))
        assertEquals(0.0, session.project.timeline.videoTracks[0].clips[0].volume!!, 1e-9)
        session.undo()
        val restored = session.project.timeline.videoTracks[0].clips[0]
        assertEquals(1.0, restored.speed, 1e-9)
        assertTrue("undo must restore the pre-mute volume (null = follow video)",
            restored.volume == null || restored.volume > 0.0)
    }

    // SetVolumeCommand undo restores null video volume

    @Test
    fun setVolume_onVideoClipWithNullVolume_undoRestoresNull() {
        val session = EditingSession(TestProjects.sampleProject())
        assertEquals(null, session.project.timeline.videoTracks[0].clips[0].volume)
        session.apply(SetVolumeCommand("clip-1", 0.3))
        assertEquals(0.3, session.project.timeline.videoTracks[0].clips[0].volume!!, 1e-9)
        session.undo()
        assertEquals(null, session.project.timeline.videoTracks[0].clips[0].volume)
    }

    // SplitClipCommand degenerate clip

    @Test
    fun splitClip_degenerateDuration_noopDoesNotThrow() {
        val project = TestProjects.sampleProject().let {
            it.copy(timeline = it.timeline.copy(
                videoTracks = listOf(
                    VideoTrack(id = "track-1", clips = listOf(
                        VideoClip(
                            id = "tiny", trackId = "track-1", sourceRef = "src-1",
                            sourceInUs = 0L, sourceOutUs = 1L,   // 1 µs on the timeline
                        )
                    ))
                )
            ))
        }
        val session = EditingSession(project)
        // Old code: coerceIn(start+1, start+0) threw IllegalArgumentException.
        session.apply(SplitClipCommand("tiny", 0L))
        assertEquals(1, session.project.timeline.videoTracks[0].clips.size)
    }

    // RemoveClipCommand drops orphaned sources

    @Test
    fun removeClip_lastClipOfSource_dropsOrphanedSource() {
        val session = EditingSession(TestProjects.sampleProject())
        assertTrue(session.project.mediaSources.videos.any { it.id == "src-1" })
        session.apply(RemoveClipCommand("clip-1"))
        // Old code kept the source forever (serialized, relink prompts).
        assertFalse(session.project.mediaSources.videos.any { it.id == "src-1" })
        session.undo()
        assertTrue(session.project.mediaSources.videos.any { it.id == "src-1" })
    }

    // DetachAudioCommand idempotency

    @Test
    fun detachAudio_twice_noDuplicateClip() {
        val session = EditingSession(TestProjects.sampleProject())
        session.apply(DetachAudioCommand("clip-1"))
        session.apply(DetachAudioCommand("clip-1"))
        val detached = session.project.timeline.audioTracks
            .first { it.id == DetachAudioCommand.DETACHED_TRACK_ID }
        assertEquals(1, detached.clips.size)
    }

    // DetachAudioCommand + SetVolume undo on audio clips

    @Test
    fun setVolume_onAudioClip_undoRestoresPrevious() {
        val base = TestProjects.sampleProject()
        val project = base.copy(
            timeline = base.timeline.copy(
                audioTracks = listOf(
                    app.clipforge.core.model.project.AudioTrack(
                        id = "audio-1",
                        clips = listOf(
                            AudioClip(
                                id = "aclip-1", trackId = "audio-1", sourceRef = "src-a",
                                sourceInUs = 0L, sourceOutUs = 10_000_000L,
                            )
                        )
                    )
                ),
            ),
            mediaSources = base.mediaSources.copy(
                audio = listOf(AudioSource("src-a", "content://a/1", "a.m4a", 10_000_000L))
            ),
        )
        val session = EditingSession(project)
        session.apply(SetVolumeCommand("aclip-1", 1.5))
        assertEquals(1.5, session.project.timeline.audioTracks[0].clips[0].volume, 1e-9)
        session.undo()
        assertEquals(1.0, session.project.timeline.audioTracks[0].clips[0].volume, 1e-9)
    }
}
