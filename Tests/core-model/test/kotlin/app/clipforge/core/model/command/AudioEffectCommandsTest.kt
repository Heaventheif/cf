package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EffectInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The effect commands attach audio effects to AUDIO clips (audio tracks) and undo cleanly. */
class AudioEffectCommandsTest {

    private val reverb = EffectInstance("a1", "audio.fx.reverb", mapOf("intensity" to 1.0))
    private val echo = EffectInstance("a2", "audio.fx.echo")

    private fun project(clip: AudioClip) =
        app.clipforge.core.model.serialization.TestProjects.sampleProject().copy(
            timeline = app.clipforge.core.model.serialization.TestProjects.sampleProject().timeline.copy(
                audioTracks = listOf(AudioTrack(id = "atrack-1", clips = listOf(clip))),
            ),
            effects = emptyList(),
        )

    private val baseClip = AudioClip(
        id = "aclip-1", trackId = "atrack-1", sourceRef = "asrc-1",
        sourceInUs = 0L, sourceOutUs = 4_000_000L, timelineStartUs = 0L,
    )

    @Test
    fun `add, parameter, disable and remove work on an audio clip`() {
        val p0 = project(baseClip)
        val p1 = AddEffectCommand(reverb, "aclip-1").execute(p0)
        assertEquals(listOf("a1"), p1.timeline.audioTracks[0].clips[0].effectIds)
        assertEquals(listOf(reverb), p1.effects)

        val p2 = AddEffectCommand(echo, "aclip-1").execute(p1)
        val p3 = SetEffectParameterCommand("a2", "delayMs", 500.0).execute(p2)
        assertEquals(500.0, p3.effects.first { it.id == "a2" }.parameters["delayMs"]!!, 0.0)
        val p4 = SetEffectEnabledCommand("a1", false).execute(p3)
        assertFalse(p4.effects.first { it.id == "a1" }.enabled)

        val p5 = RemoveEffectCommand("a2", "aclip-1").execute(p4)
        assertEquals(listOf("a1"), p5.timeline.audioTracks[0].clips[0].effectIds)
        assertEquals(listOf("a1"), p5.effects.map { it.id })
    }

    @Test
    fun `an instance shared by two audio clips survives removal from one of them`() {
        val second = baseClip.copy(id = "aclip-2")
        val track = AudioTrack(id = "atrack-1", clips = listOf(baseClip, second))
        val p0 = project(second).let { it.copy(timeline = it.timeline.copy(audioTracks = listOf(track))) }
        val p1 = AddEffectCommand(reverb, "aclip-1").execute(p0)
        val p2 = AddEffectCommand(reverb, "aclip-2").execute(p1)
        val p3 = RemoveEffectCommand("a1", "aclip-1").execute(p2)
        assertEquals(emptyList<String>(), p3.timeline.audioTracks[0].clips[0].effectIds)
        assertEquals(listOf("a1"), p3.timeline.audioTracks[0].clips[1].effectIds)
        assertTrue(p3.effects.any { it.id == "a1" })
    }

    @Test
    fun `undo restores the audio clip's stack and the effect list`() {
        val p0 = project(baseClip)
        val add = AddEffectCommand(echo, "aclip-1")
        val p1 = add.execute(p0)
        assertEquals(p0, add.undo(p1))

        val p2 = AddEffectCommand(reverb, "aclip-1").execute(p1)
        assertEquals(listOf("a2", "a1"), p2.timeline.audioTracks[0].clips[0].effectIds)
        val move = ReorderEffectCommand("a1", "aclip-1", up = true)
        val reordered = move.execute(p2)
        assertEquals(listOf("a1", "a2"), reordered.timeline.audioTracks[0].clips[0].effectIds)
        assertEquals(p2, move.undo(reordered))
    }

    @Test
    fun `detaching audio moves the video clip's audio effects onto the new audio clip`() {
        val videoFx = EffectInstance("v1", "effect.blur")
        val base = app.clipforge.core.model.serialization.TestProjects.sampleProject()
        val video = base.timeline.videoTracks[0].clips[0].copy(effectIds = listOf("a1", "v1"))
        val source = base.mediaSources.videos[0].copy(hasAudio = true)
        val p0 = base.copy(
            mediaSources = base.mediaSources.copy(videos = listOf(source)),
            timeline = base.timeline.copy(
                videoTracks = listOf(
                    app.clipforge.core.model.project.VideoTrack(id = "track-1", clips = listOf(video)),
                ),
            ),
            effects = listOf(reverb, videoFx),
        )
        val detach = DetachAudioCommand(video.id)
        val detached = detach.execute(p0)
        val audioClip = detached.timeline.audioTracks.flatMap { it.clips }.single()
        assertEquals(listOf("a1"), audioClip.effectIds)
        assertEquals(listOf("v1"), detached.timeline.videoTracks[0].clips[0].effectIds)
        assertEquals(p0, detach.undo(detached))
    }

    @Test
    fun `an audio clip id never touches video or overlay tracks`() {
        val p0 = project(baseClip)
        val p1 = AddEffectCommand(reverb, "aclip-1").execute(p0)
        assertEquals(p0.timeline.videoTracks, p1.timeline.videoTracks)
        assertEquals(p0.timeline.overlayTracks, p1.timeline.overlayTracks)
    }
}
