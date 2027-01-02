package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.OverlayTrack
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Review-follow-up: TrimClipCommand must trim EVERY clip kind. Before the fix it searched
 * videoTracks only, so the timeline edge-handle trim of an overlay / audio / text clip was a
 * silent no-op.
 */
class TrimClipAllKindsTest {

    @Test
    fun trim_overlayClip() {
        val ov = OverlayClip(id = "ov", trackId = "overlay-1", sourceRef = "img-1", sourceOutUs = 5_000_000L)
        val session = EditingSession(project(overlay = ov))
        session.apply(TrimClipCommand("ov", 1_000_000L, 3_000_000L))
        val trimmed = session.project.timeline.overlayTracks[0].clips.single()
        assertEquals(1_000_000L, trimmed.sourceInUs)
        assertEquals(3_000_000L, trimmed.sourceOutUs)
        session.undo()
        assertEquals(5_000_000L, session.project.timeline.overlayTracks[0].clips.single().sourceOutUs)
    }

    @Test
    fun trim_audioClip() {
        val au = AudioClip(id = "au", trackId = "audio-1", sourceRef = "src-1", sourceOutUs = 8_000_000L)
        val session = EditingSession(project(audio = au))
        session.apply(TrimClipCommand("au", 2_000_000L, 6_000_000L))
        val trimmed = session.project.timeline.audioTracks[0].clips.single()
        assertEquals(2_000_000L, trimmed.sourceInUs)
        assertEquals(6_000_000L, trimmed.sourceOutUs)
        session.undo()
        assertEquals(8_000_000L, session.project.timeline.audioTracks[0].clips.single().sourceOutUs)
    }

    @Test
    fun trim_textClip() {
        val t = TextClip(id = "t", trackId = "text-1", text = "hello", sourceOutUs = 4_000_000L)
        val session = EditingSession(project(text = t))
        session.apply(TrimClipCommand("t", 1_000_000L, 2_000_000L))
        val trimmed = session.project.timeline.textTracks[0].clips.single()
        assertEquals(1_000_000L, trimmed.sourceInUs)
        assertEquals(2_000_000L, trimmed.sourceOutUs)
    }

    private fun project(
        overlay: OverlayClip? = null,
        audio: AudioClip? = null,
        text: TextClip? = null,
    ): EditorProject = TestProjects.sampleProject().copy(
        timeline = Timeline(
            overlayTracks = overlay?.let { listOf(OverlayTrack(id = it.trackId, clips = listOf(it))) } ?: emptyList(),
            audioTracks = audio?.let { listOf(AudioTrack(id = it.trackId, clips = listOf(it))) } ?: emptyList(),
            textTracks = text?.let { listOf(TextTrack(id = it.trackId, clips = listOf(it))) } ?: emptyList(),
        ),
    )
}

/** Fade durations longer than the clip are clamped to the clip length. */
class SetFadeClampTest {

    @Test
    fun fadeInLongerThanClip_isClamped() {
        val au = AudioClip(id = "au", trackId = "audio-1", sourceRef = "src-1", sourceOutUs = 2_000_000L)
        val session = EditingSession(
            TestProjects.sampleProject().copy(
                timeline = Timeline(audioTracks = listOf(AudioTrack(id = "audio-1", clips = listOf(au)))),
            ),
        )
        session.apply(SetFadeCommand("au", fadeInUs = 10_000_000L, fadeOutUs = 10_000_000L))
        val clip = session.project.timeline.audioTracks[0].clips.single()
        assertEquals(2_000_000L, clip.fadeInUs)
        assertEquals(2_000_000L, clip.fadeOutUs)
        session.undo()
        assertEquals(0L, session.project.timeline.audioTracks[0].clips.single().fadeInUs)
    }
}

/** Effect-intensity keyframes: add / remove / update, all undoable. */
class EffectKeyframeCommandsTest {

    private fun projectWithEffect(): EditorProject {
        val base = TestProjects.sampleProject()
        val fx = app.clipforge.core.model.project.EffectInstance(
            id = "fx-1", typeId = "effect.brightness",
            parameters = mapOf("intensity" to 0.5),
        )
        return base.copy(
            effects = listOf(fx),
            timeline = base.timeline.copy(
                videoTracks = listOf(
                    app.clipforge.core.model.project.VideoTrack(
                        id = "track-1",
                        clips = listOf(base.timeline.videoTracks[0].clips[0].copy(effectIds = listOf("fx-1"))),
                    ),
                ),
            ),
        )
    }

    private fun kf(
        timeUs: Long,
        value: Double,
        interpolation: app.clipforge.core.model.project.Keyframe.Interpolation =
            app.clipforge.core.model.project.Keyframe.Interpolation.LINEAR,
    ) = app.clipforge.core.model.project.Keyframe(
        app.clipforge.core.model.project.Keyframe.KeyframeProperty.EFFECT_INTENSITY,
        timeUs, value, interpolation,
    )

    @Test
    fun addKeyframe_addsAndSorts() {
        val session = EditingSession(projectWithEffect())
        session.apply(AddEffectKeyframeCommand("fx-1", kf(4_000_000L, 0.8)))
        session.apply(AddEffectKeyframeCommand("fx-1", kf(1_000_000L, 0.2)))
        val kfs = session.project.effects.single().keyframes
        assertEquals(listOf(1_000_000L, 4_000_000L), kfs.map { it.timeUs })
        assertEquals(0.8, kfs[1].value, 1e-9)
    }

    @Test
    fun addKeyframe_atSameTime_replaces() {
        val session = EditingSession(projectWithEffect())
        session.apply(AddEffectKeyframeCommand("fx-1", kf(4_000_000L, 0.8)))
        session.apply(AddEffectKeyframeCommand("fx-1", kf(4_000_000L, -0.4)))
        val kfs = session.project.effects.single().keyframes
        assertEquals(1, kfs.size)
        assertEquals(-0.4, kfs.single().value, 1e-9)
    }

    @Test
    fun removeKeyframe_removes_andUndoRestores() {
        val session = EditingSession(projectWithEffect())
        session.apply(AddEffectKeyframeCommand("fx-1", kf(4_000_000L, 0.8)))
        session.apply(RemoveEffectKeyframeCommand("fx-1", 4_000_000L))
        assertEquals(0, session.project.effects.single().keyframes.size)
        session.undo()
        assertEquals(1, session.project.effects.single().keyframes.size)
    }

    @Test
    fun updateKeyframe_changesValueTimeAndInterpolation() {
        val session = EditingSession(projectWithEffect())
        session.apply(AddEffectKeyframeCommand("fx-1", kf(4_000_000L, 0.8)))
        session.apply(
            UpdateEffectKeyframeCommand("fx-1", 4_000_000L, kf(2_000_000L, 0.3,
                app.clipforge.core.model.project.Keyframe.Interpolation.EASE_IN_OUT)),
        )
        val kf = session.project.effects.single().keyframes.single()
        assertEquals(2_000_000L, kf.timeUs)
        assertEquals(0.3, kf.value, 1e-9)
        assertEquals(app.clipforge.core.model.project.Keyframe.Interpolation.EASE_IN_OUT, kf.interpolation)
    }
}
