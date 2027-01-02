package app.clipforge.media.audio

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.core.model.timeline.TimelineRenderPlan
import app.clipforge.media.export.AudioMixdown
import app.clipforge.media.preview.audioSourcesFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AudioEffectBinding is the ONE resolver: the export mix plan and the preview source list must
 * hand the SAME audio effects (clip order, video effects and unknown ids left out) to the chain.
 */
class AudioEffectBindingTest {

    private val videoFx = EffectInstance("v1", "effect.blur", mapOf("intensity" to 0.5))
    private val reverb = EffectInstance("a1", "audio.fx.reverb")
    private val unknown = EffectInstance("u1", "plugin.mystery")
    private val eq = EffectInstance("a2", "audio.eq.peaking", enabled = false)

    private fun project(): EditorProject {
        val base = TestProjects.sampleProject()
        val audioSrc = AudioSource("asrc-1", "content://media/external/audio/1", "music.mp3", 8_000_000L)
        val audioClip = AudioClip(
            id = "aclip-1", trackId = "atrack-1", sourceRef = "asrc-1",
            sourceInUs = 0L, sourceOutUs = 8_000_000L, timelineStartUs = 1_000_000L,
            // Deliberately NOT in project order: the clip's order is the chain order.
            effectIds = listOf("a2", "v1", "a1", "u1"),
        )
        val videoClip = base.timeline.videoTracks[0].clips[0].copy(effectIds = listOf("v1", "a2"))
        return base.copy(
            mediaSources = base.mediaSources.copy(audio = listOf(audioSrc)),
            timeline = base.timeline.copy(
                videoTracks = listOf(
                    app.clipforge.core.model.project.VideoTrack(id = "track-1", clips = listOf(videoClip)),
                ),
                audioTracks = listOf(AudioTrack(id = "atrack-1", clips = listOf(audioClip))),
            ),
            // Deliberately NOT in clip order either.
            effects = listOf(unknown, eq, videoFx, reverb),
        )
    }

    @Test
    fun `effectsFor resolves the audio effects in clip order and drops everything else`() {
        val p = project()
        val clip = p.timeline.audioTracks[0].clips[0]
        assertEquals(listOf("a2", "a1"), AudioEffectBinding.effectsFor(p, clip).map { it.id })
        val video = p.timeline.videoTracks[0].clips[0]
        assertEquals(listOf("a2"), AudioEffectBinding.effectsFor(p, video).map { it.id })
    }

    @Test
    fun `export contributions and preview sources carry the same dsp effects`() {
        val p = project()
        val plan = TimelineRenderPlan.fromProject(p)
        val export = AudioMixdown.contributionsFor(p, plan)
        val preview = audioSourcesFor(p, plan)
        val exportAudio = export.first { it.uri.contains("audio") }
        val previewAudio = preview.first { it.spec.startUs == 1_000_000L }
        assertEquals(listOf("a2", "a1"), exportAudio.dspEffects.map { it.id })
        assertEquals(exportAudio.dspEffects, previewAudio.spec.dspEffects)
        // The video clip's own audio carries its audio effect on both paths as well.
        val exportVideo = export.first { it.uri.contains("video") }
        val previewVideo = preview.first { it.spec.startUs == exportVideo.startUs && it.spec.startUs != 1_000_000L }
        assertEquals(listOf("a2"), exportVideo.dspEffects.map { it.id })
        assertEquals(exportVideo.dspEffects, previewVideo.spec.dspEffects)
    }

    @Test
    fun `a clip without audio effects keeps the empty (bit-identical) path`() {
        val p = project()
        val noFxClip = p.timeline.audioTracks[0].clips[0].copy(effectIds = emptyList())
        val bare = p.copy(
            timeline = p.timeline.copy(audioTracks = listOf(AudioTrack(id = "atrack-1", clips = listOf(noFxClip)))),
        )
        val plan = TimelineRenderPlan.fromProject(bare)
        val audio = AudioMixdown.contributionsFor(bare, plan).first { it.uri.contains("audio") }
        assertTrue(audio.dspEffects.isEmpty())
        val sources = audioSourcesFor(bare, plan).filter { it.spec.startUs == 1_000_000L }
        assertTrue(sources.all { it.spec.dspEffects.isEmpty() })
    }
}
