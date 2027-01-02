package app.clipforge.media.export

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.timeline.TimelineRenderPlan

/**
 * tests: [AudioMixdown.contributionsFor] is the ONE builder both export backends (and the
 * expected-audio validation) share. video clips' own audio: volume 0 skips, `required` follows
 * the probed hasAudio flag;
 */
class AudioMixdownContributionsTest {

    private fun projectWith(
        videoHasAudio: Boolean,
        videoVolume: Double? = 1.0,
        audioTrackMuted: Boolean = false,
        audioClipMuted: Boolean = false,
        audioClipVolume: Double = 1.0,
        audioClipFadeIn: Long = 0L,
    ): EditorProject {
        val base = TestProjects.sampleProject()
        val videoSrc = base.mediaSources.videos[0].copy(hasAudio = videoHasAudio)
        val audioSrc = AudioSource(
            id = "asrc-1", uri = "content://media/external/audio/1",
            displayName = "music.mp3", durationUs = 8_000_000L,
        )
        val clip = base.timeline.videoTracks[0].clips[0].copy(volume = videoVolume)
        val audioClip = AudioClip(
            id = "aclip-1", trackId = "atrack-1", sourceRef = "asrc-1",
            sourceInUs = 0L, sourceOutUs = 8_000_000L, timelineStartUs = 1_000_000L,
            volume = audioClipVolume, fadeInUs = audioClipFadeIn,
            muted = audioClipMuted,
        )
        return base.copy(
            mediaSources = base.mediaSources.copy(
                videos = listOf(videoSrc),
                audio = listOf(audioSrc),
            ),
            timeline = base.timeline.copy(
                videoTracks = listOf(
                    app.clipforge.core.model.project.VideoTrack(id = "track-1", clips = listOf(clip)),
                ),
                audioTracks = listOf(
                    AudioTrack(id = "atrack-1", clips = listOf(audioClip), muted = audioTrackMuted),
                ),
            ),
        )
    }

    private fun planOf(p: EditorProject) =
        app.clipforge.core.model.timeline.TimelineRenderPlan.fromProject(p)

    @Test
    fun `video audio is required when the probe says the source has audio`() {
        val project = projectWith(videoHasAudio = true)
        val c = AudioMixdown.contributionsFor(project, planOf(project))
        val video = c.first { it.uri.contains("video") }
        assertTrue(video.required)
        assertEquals(1.0, video.volume, 1e-9)
    }

    @Test
    fun `video audio is not required when the source has no audio`() {
        val project = projectWith(videoHasAudio = false)
        val c = AudioMixdown.contributionsFor(project, planOf(project))
        val video = c.first { it.uri.contains("video") }
        assertFalse(video.required)
    }

    @Test
    fun `explicit audio clips are always required and carry fades`() {
        val project = projectWith(videoHasAudio = false, audioClipFadeIn = 500_000L)
        val c = AudioMixdown.contributionsFor(project, planOf(project))
        val audio = c.first { it.uri.contains("audio") }
        assertTrue(audio.required)
        assertEquals(500_000L, audio.fadeInUs)
        assertEquals(1_000_000L, audio.startUs)
    }

    @Test
    fun `track mute skips the clip-level contribution`() {
        val project = projectWith(videoHasAudio = true, audioTrackMuted = true)
        val c = AudioMixdown.contributionsFor(project, planOf(project))
        assertFalse(c.any { it.uri.contains("audio") })
    }

    @Test
    fun `clip mute now skips too - parity with the preview engine`() {
        val project = projectWith(videoHasAudio = true, audioClipMuted = true)
        val c = AudioMixdown.contributionsFor(project, planOf(project))
        assertFalse(c.any { it.uri.contains("audio") })
    }

    @Test
    fun `zero video volume skips the embedded audio`() {
        val project = projectWith(videoHasAudio = true, videoVolume = 0.0)
        val c = AudioMixdown.contributionsFor(project, planOf(project))
        assertFalse(c.any { it.uri.contains("video") })
    }

    @Test
    fun `expectsAudio counts only required contributions`() {
        // Video without audio + no audio clips → no expected audio track.
        val silent = projectWith(videoHasAudio = false).let {
            it.copy(timeline = it.timeline.copy(audioTracks = emptyList()))
        }
        assertFalse(AudioMixdown.expectsAudio(silent, planOf(silent)))
        // Probed-audio video → expected.
        val loud = projectWith(videoHasAudio = true).let {
            it.copy(timeline = it.timeline.copy(audioTracks = emptyList()))
        }
        assertTrue(AudioMixdown.expectsAudio(loud, planOf(loud)))
        // Muted everything → nothing expected.
        val muted = projectWith(videoHasAudio = true, videoVolume = 0.0, audioTrackMuted = true)
        assertFalse(AudioMixdown.expectsAudio(muted, planOf(muted)))
    }

    @Test
    fun `labels name the source for error messages`() {
        val project = projectWith(videoHasAudio = true)
        val c = AudioMixdown.contributionsFor(project, planOf(project))
        assertTrue(c.any { it.label == "sample.mp4" })
        assertTrue(c.any { it.label == "music.mp3" })
    }

    // VOLUME keyframes flow into contributions

    @Test
    fun `audio clips carry their VOLUME keyframes into the contribution`() {
        val keyframes = listOf(
            app.clipforge.core.model.project.Keyframe(
                app.clipforge.core.model.project.Keyframe.KeyframeProperty.VOLUME,
                1_000_000L, 0.5,
            ),
        )
        val project = projectWith(videoHasAudio = false).let { p ->
            p.copy(timeline = p.timeline.copy(
                audioTracks = p.timeline.audioTracks.map { t ->
                    t.copy(clips = t.clips.map { c -> c.copy(volumeKeyframes = keyframes) })
                },
            ))
        }
        val c = AudioMixdown.contributionsFor(project, planOf(project))
        val audio = c.first { it.uri.contains("audio") }
        assertEquals(keyframes, audio.volumeKeyframes)
    }

    @Test
    fun `video contributions stay keyframe-free - VOLUME keyframes are an AudioClip feature`() {
        val project = projectWith(videoHasAudio = true)
        val c = AudioMixdown.contributionsFor(project, planOf(project))
        val video = c.first { it.uri.contains("video") }
        assertEquals(null, video.volumeKeyframes)
    }
}
