package app.clipforge.media.export

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.timeline.TimelineRenderPlan

/**
 * BUG 1 regression — PiP and multi-track ORIGINAL audio semantics of
 * [AudioMixdown.contributionsFor]: a PiP clip is a visual transform, never a silent
 * layer; its embedded audio must enter the mix under the same rules as the main
 * video (hasAudio probe, volume, mute, trim, speed, position), so the GL export's
 * mixdown WAV contains every timeline audio source before the mux stage runs.
 */
class AudioMixdownPipContributionsTest {

    private fun videoSource(id: String, hasAudio: Boolean, uri: String = "content://media/external/video/$id") =
        VideoSource(
            id = id, uri = uri, displayName = "$id.mp4", durationUs = 10_000_000L,
            width = 1280, height = 720, fps = 30.0, hasAudio = hasAudio,
        )

    /**
     * A main-track clip [0,10s) plus a PiP clip on track 2 overlapping [4s,8s), each with
     * its own source. Optional external music overlaps both.
     */
    private fun pipProject(
        mainHasAudio: Boolean = true,
        pipHasAudio: Boolean = true,
        pipVolume: Double? = 1.0,
        pipSpeed: Double = 1.0,
        pipSourceIn: Long = 0L,
        pipSourceOut: Long = 4_000_000L,
        pipStart: Long = 4_000_000L,
        withMusic: Boolean = false,
        musicStart: Long = 2_000_000L,
    ): EditorProject {
        val base = TestProjects.sampleProject()
        val pipClip = VideoClip(
            id = "clip-pip", trackId = "track-2", sourceRef = "src-pip",
            sourceInUs = pipSourceIn, sourceOutUs = pipSourceOut,
            timelineStartUs = pipStart, speed = pipSpeed, volume = pipVolume,
        )
        val videos = listOf(
            base.mediaSources.videos[0].copy(hasAudio = mainHasAudio),
            videoSource("src-pip", pipHasAudio),
        )
        val audioSources = if (withMusic) {
            listOf(AudioSource(id = "asrc-1", uri = "content://media/external/audio/1", displayName = "music.mp3", durationUs = 6_000_000L))
        } else emptyList()
        val audioTracks = if (withMusic) {
            listOf(
                AudioTrack(
                    id = "atrack-1",
                    clips = listOf(
                        AudioClip(
                            id = "aclip-1", trackId = "atrack-1", sourceRef = "asrc-1",
                            sourceInUs = 0L, sourceOutUs = 6_000_000L, timelineStartUs = musicStart,
                        ),
                    ),
                ),
            )
        } else emptyList()
        return base.copy(
            mediaSources = base.mediaSources.copy(videos = videos, audio = audioSources),
            timeline = base.timeline.copy(
                videoTracks = listOf(
                    base.timeline.videoTracks[0],
                    VideoTrack(id = "track-2", clips = listOf(pipClip)),
                ),
                audioTracks = audioTracks,
            ),
        )
    }

    private fun planOf(p: EditorProject) =
        app.clipforge.core.model.timeline.TimelineRenderPlan.fromProject(p)

    @Test
    fun `main and PiP embedded audio are BOTH in the mix - PiP is never muted by default`() {
        val project = pipProject(mainHasAudio = true, pipHasAudio = true)
        val c = AudioMixdown.contributionsFor(project, planOf(project))
        val main = c.first { it.label == "sample.mp4" }
        val pip = c.first { it.label == "src-pip.mp4" }
        assertTrue("probed-audio main video must be required", main.required)
        assertTrue("probed-audio PiP video must be required", pip.required)
        assertEquals(0L, main.startUs)
        assertEquals(4_000_000L, pip.startUs)
        assertEquals(4_000_000L, pip.durationUs)
    }

    @Test
    fun `a PiP video without an audio track is skipped safely`() {
        val project = pipProject(mainHasAudio = true, pipHasAudio = false)
        val c = AudioMixdown.contributionsFor(project, planOf(project))
        val pip = c.first { it.label == "src-pip.mp4" }
        assertFalse("a video without audio is legitimate — not required", pip.required)
    }

    @Test
    fun `muted PiP (volume 0) drops out of the mix`() {
        val project = pipProject(mainHasAudio = true, pipHasAudio = true, pipVolume = 0.0)
        val c = AudioMixdown.contributionsFor(project, planOf(project))
        assertFalse(c.any { it.label == "src-pip.mp4" })
        assertTrue(c.any { it.label == "sample.mp4" })
    }

    @Test
    fun `reduced PiP volume is respected`() {
        val project = pipProject(pipVolume = 0.35)
        val pip = AudioMixdown.contributionsFor(project, planOf(project)).first { it.label == "src-pip.mp4" }
        assertEquals(0.35, pip.volume, 1e-9)
    }

    @Test
    fun `PiP source trimming is carried into the contribution`() {
        val project = pipProject(pipSourceIn = 2_000_000L, pipSourceOut = 5_000_000L)
        val pip = AudioMixdown.contributionsFor(project, planOf(project)).first { it.label == "src-pip.mp4" }
        assertEquals(2_000_000L, pip.sourceInUs)
        assertEquals(5_000_000L, pip.sourceOutUs)
    }

    @Test
    fun `PiP speed is carried into the contribution`() {
        val project = pipProject(pipSpeed = 2.0)   // default 4 s source window
        val pip = AudioMixdown.contributionsFor(project, planOf(project)).first { it.label == "src-pip.mp4" }
        assertEquals(2.0, pip.speed, 1e-9)
        // 4 s of source at 2x occupies 2 s on the timeline.
        assertEquals(2_000_000L, pip.durationUs)
    }

    @Test
    fun `two PiP videos keep separate contributions with correct placement`() {
        val base = pipProject(pipStart = 1_000_000L, pipSourceOut = 3_000_000L)
        val pip2Clip = VideoClip(
            id = "clip-pip2", trackId = "track-3", sourceRef = "src-pip2",
            sourceInUs = 0L, sourceOutUs = 3_000_000L, timelineStartUs = 5_000_000L,
        )
        val project = base.copy(
            mediaSources = base.mediaSources.copy(
                videos = base.mediaSources.videos + videoSource("src-pip2", hasAudio = true, uri = "content://media/external/video/src-pip2"),
            ),
            timeline = base.timeline.copy(
                videoTracks = base.timeline.videoTracks + VideoTrack(id = "track-3", clips = listOf(pip2Clip)),
            ),
        )
        val c = AudioMixdown.contributionsFor(project, planOf(project))
        val pip1 = c.first { it.label == "src-pip.mp4" }
        val pip2 = c.first { it.label == "src-pip2.mp4" }
        assertEquals(1_000_000L, pip1.startUs)
        assertEquals(5_000_000L, pip2.startUs)
        assertTrue(pip1.required && pip2.required)
    }

    @Test
    fun `original audio plus external music are all mixed`() {
        val project = pipProject(mainHasAudio = true, pipHasAudio = true, withMusic = true)
        val c = AudioMixdown.contributionsFor(project, planOf(project))
        assertEquals(3, c.size)
        assertTrue(c.all { it.required })
        val music = c.first { it.label == "music.mp3" }
        assertEquals(2_000_000L, music.startUs)
    }

    @Test
    fun `expectsAudio is true when any probed-audio video is on the timeline`() {
        val project = pipProject(mainHasAudio = false, pipHasAudio = true, withMusic = false)
        assertTrue(AudioMixdown.expectsAudio(project, planOf(project)))
        // Nothing audible anywhere: no expected audio track.
        val silent = pipProject(mainHasAudio = false, pipHasAudio = false, withMusic = false)
        assertFalse(AudioMixdown.expectsAudio(silent, planOf(silent)))
    }

    @Test
    fun `hidden PiP track contributes no audio`() {
        val project = pipProject().let { p ->
            p.copy(timeline = p.timeline.copy(
                videoTracks = p.timeline.videoTracks.map { t ->
                    if (t.id == "track-2") t.copy(hidden = true) else t
                },
            ))
        }
        val c = AudioMixdown.contributionsFor(project, planOf(project))
        assertFalse(c.any { it.label == "src-pip.mp4" })
        assertTrue(c.any { it.label == "sample.mp4" })
    }

    @Test
    fun `routing confirms a PiP project uses the GL backend where the mux fix applies`() {
        // The bug report's split behaviour: PiP routes to GL_COMPOSITION (whose
        // muxAudioVideo carried the IllegalArgumentException); single-track music
        // projects stay on TRANSFORMER.
        val plan = planOf(pipProject())
        val overlapped = TransformerExportService.crossTrackOverlapsStatic(plan.segments)
        assertEquals(2, overlapped.size)   // main + PiP overlap across tracks
        val routing = ExportBackendRouter.route(pipProject(), caps = null)
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
        val singleTrack = TestProjects.sampleProject()
        val noPip = ExportBackendRouter.route(singleTrack, caps = null)
        assertEquals(app.clipforge.media.api.ExportBackendKind.TRANSFORMER, noPip.backend)
    }
}
