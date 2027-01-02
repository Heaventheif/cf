package app.clipforge.core.model.command

import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioCommandsTest {

    private fun sessionWithAudio(): EditingSession {
        val project = TestProjects.sampleProject().let { p ->
            p.copy(timeline = p.timeline.copy(audioTracks = listOf(
                app.clipforge.core.model.project.AudioTrack(
                    id = "a1",
                    clips = listOf(
                        app.clipforge.core.model.project.AudioClip(
                            id = "ac", trackId = "a1", sourceRef = "src-1",
                            sourceInUs = 0L, sourceOutUs = 10_000_000L,
                        )
                    ),
                )
            )))
        }
        return EditingSession(project)
    }

    private fun audioClipOf(s: EditingSession) =
        s.project.timeline.audioTracks[0].clips.first { it.id == "ac" }

    @Test
    fun setVolume_clampedAndUndoable() {
        val session = sessionWithAudio()
        session.apply(SetVolumeCommand("ac", 5.0))
        assertEquals(2.0, audioClipOf(session).volume, 0.001)
        session.undo()
        assertEquals(1.0, audioClipOf(session).volume, 0.001)
    }

    @Test
    fun setFade_appliesAndUndoes() {
        val session = sessionWithAudio()
        session.apply(SetFadeCommand("ac", fadeInUs = 1_000_000L, fadeOutUs = 2_000_000L))
        assertEquals(1_000_000L, audioClipOf(session).fadeInUs)
        assertEquals(2_000_000L, audioClipOf(session).fadeOutUs)
        session.undo()
        assertEquals(0L, audioClipOf(session).fadeInUs)
        assertEquals(0L, audioClipOf(session).fadeOutUs)
    }

    @Test
    fun muteTrack_toggles() {
        val session = sessionWithAudio()
        session.apply(MuteTrackCommand("a1"))
        assertTrue(session.project.timeline.audioTracks[0].muted)
        session.undo()
        assertTrue(!session.project.timeline.audioTracks[0].muted)
    }

    @Test
    fun detachAudio_createsSyncedClipAndMutesOriginal() {
        val session = EditingSession(TestProjects.sampleProject())
        val videoClipId = session.project.timeline.videoTracks[0].clips[0].id
        session.apply(DetachAudioCommand(videoClipId))

        // Original video audio muted (not removed).
        val video = session.project.timeline.videoTracks[0].clips[0]
        assertEquals(0.0, video.volume!!, 0.001)

        // Detached clip exists on its own track, same timing → sync preserved.
        val detachedTrack = session.project.timeline.audioTracks
            .first { it.id == DetachAudioCommand.DETACHED_TRACK_ID }
        assertEquals(1, detachedTrack.clips.size)
        val detached = detachedTrack.clips[0]
        assertEquals(video.timelineStartUs, detached.timelineStartUs)
        assertEquals(video.sourceInUs, detached.sourceInUs)
        assertEquals(video.sourceOutUs, detached.sourceOutUs)

        // Undo restores: detached track empty, original audio back.
        session.undo()
        assertTrue(session.project.timeline.audioTracks.none { it.id == DetachAudioCommand.DETACHED_TRACK_ID && it.clips.isNotEmpty() })
        val restored = session.project.timeline.videoTracks[0].clips[0]
        assertTrue(restored.volume == null || restored.volume != 0.0)
    }

    @Test
    fun detachAudio_refusedForSilentSource() {
        // M4: the sample source has hasAudio=true; flip it to silent and detach → no-op.
        val base = TestProjects.sampleProject()
        val p = base.copy(
            mediaSources = base.mediaSources.copy(
                videos = base.mediaSources.videos.map { it.copy(hasAudio = false) },
            ),
        )
        val cmd = DetachAudioCommand("clip-1")
        val out = cmd.execute(p)
        assertEquals(p, out)
        assertTrue(out.timeline.audioTracks.none { it.id == DetachAudioCommand.DETACHED_TRACK_ID })
        // Undo after a refused execute is still the unchanged project.
        assertEquals(p, cmd.undo(out))
    }

    @Test
    fun splitDetachedAudio_keepsSync() {
        val session = EditingSession(TestProjects.sampleProject())
        val videoClipId = session.project.timeline.videoTracks[0].clips[0].id
        session.apply(DetachAudioCommand(videoClipId))
        val detached = session.project.timeline.audioTracks
            .first { it.id == DetachAudioCommand.DETACHED_TRACK_ID }.clips[0]
        session.apply(SplitClipCommand(detached.id, 5_000_000L))
        val parts = session.project.timeline.audioTracks
            .first { it.id == DetachAudioCommand.DETACHED_TRACK_ID }
            .clips.sortedBy { it.timelineStartUs }
        assertEquals(2, parts.size)
        // Adjacent, no gap.
        assertEquals(parts[0].timelineStartUs + parts[0].durationOnTimelineUs, parts[1].timelineStartUs)
    }

    // SetVolumeKeyframesCommand (VOLUME keyframes)

    private fun volumeKf(timeUs: Long, value: Double) = app.clipforge.core.model.project.Keyframe(
        app.clipforge.core.model.project.Keyframe.KeyframeProperty.VOLUME, timeUs, value,
    )

    @Test
    fun setVolumeKeyframes_replacesSortsAndUndoes() {
        val session = sessionWithAudio()
        session.apply(SetVolumeKeyframesCommand("ac", listOf(
            volumeKf(1_000_000L, 0.8), volumeKf(500_000L, 0.4),
        )))
        val after = audioClipOf(session).volumeKeyframes!!
        assertEquals(listOf(500_000L, 1_000_000L), after.map { it.timeUs })   // time-sorted
        assertEquals(listOf(0.4, 0.8), after.map { it.value })
        session.undo()
        assertEquals(null, audioClipOf(session).volumeKeyframes)
    }

    @Test
    fun setVolumeKeyframes_replacesAnExistingEnvelope() {
        val session = sessionWithAudio()
        session.apply(SetVolumeKeyframesCommand("ac", listOf(volumeKf(1_000_000L, 0.5))))
        session.apply(SetVolumeKeyframesCommand("ac", listOf(volumeKf(2_000_000L, 0.25))))
        assertEquals(listOf(2_000_000L), audioClipOf(session).volumeKeyframes!!.map { it.timeUs })
        // Two undos restore the original (null) state through the middle one.
        session.undo(); session.undo()
        assertEquals(null, audioClipOf(session).volumeKeyframes)
    }

    @Test
    fun setVolumeKeyframes_emptyList_clearsToTheCanonicalNoEnvelopeState() {
        val session = sessionWithAudio()
        session.apply(SetVolumeKeyframesCommand("ac", listOf(volumeKf(1_000_000L, 0.5))))
        session.apply(SetVolumeKeyframesCommand("ac", emptyList()))
        assertEquals(null, audioClipOf(session).volumeKeyframes)
    }

    @Test
    fun setVolumeKeyframes_filtersNonVolumeKeyframes() {
        val session = sessionWithAudio()
        session.apply(SetVolumeKeyframesCommand("ac", listOf(
            app.clipforge.core.model.project.Keyframe(
                app.clipforge.core.model.project.Keyframe.KeyframeProperty.OPACITY, 1_000_000L, 0.5,
            ),
            volumeKf(2_000_000L, 0.3),
        )))
        val after = audioClipOf(session).volumeKeyframes!!
        assertEquals(1, after.size)
        assertEquals(app.clipforge.core.model.project.Keyframe.KeyframeProperty.VOLUME, after[0].property)
    }

    @Test
    fun setVolumeKeyframes_unknownClip_isANoOpAndUndoesSafely() {
        val session = sessionWithAudio()
        val before = session.project
        session.apply(SetVolumeKeyframesCommand("nope", listOf(volumeKf(1_000_000L, 0.5))))
        assertEquals(before, session.project)
        session.undo()   // must not throw or change anything
        assertEquals(before, session.project)
    }
}
