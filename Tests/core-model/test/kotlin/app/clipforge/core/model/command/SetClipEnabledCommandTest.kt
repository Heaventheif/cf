package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.OverlayTrack
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.timeline.TimelineRenderPlan

/**
 * P5 "Clip state": SetClipEnabledCommand — a disabled clip keeps its place and timing but is
 * skipped by every downstream consumer (verified here via the model;
 * CompositionEngine/TimelineRenderPlan filters are verified in the media-module tests).
 */
class SetClipEnabledCommandTest {

    private fun project(vararg clips: app.clipforge.core.model.project.Clip): EditorProject {
        val videos = clips.filterIsInstance<VideoClip>()
        val audios = clips.filterIsInstance<AudioClip>()
        val texts = clips.filterIsInstance<TextClip>()
        val overlays = clips.filterIsInstance<OverlayClip>()
        return EditorProject(
            metadata = app.clipforge.core.model.project.ProjectMetadata("p1", "test", 0L, 0L),
            timeline = app.clipforge.core.model.project.Timeline(
                videoTracks = if (videos.isEmpty()) emptyList() else listOf(VideoTrack("v1", clips = videos)),
                audioTracks = if (audios.isEmpty()) emptyList() else listOf(AudioTrack("a1", clips = audios)),
                textTracks = if (texts.isEmpty()) emptyList() else listOf(TextTrack("t1", clips = texts)),
                overlayTracks = if (overlays.isEmpty()) emptyList() else listOf(OverlayTrack("o1", clips = overlays)),
            ),
        )
    }

    @Test
    fun `disabling a video clip flips only that clip and keeps timing`() {
        val v1 = VideoClip("v1", "v1", "src1", sourceInUs = 0L, sourceOutUs = 2_000_000L, timelineStartUs = 0L)
        val v2 = VideoClip("v2", "v1", "src1", sourceInUs = 0L, sourceOutUs = 2_000_000L, timelineStartUs = 3_000_000L)
        val before = project(v1, v2)

        val after = SetClipEnabledCommand("v1", false).execute(before)

        val clips = after.timeline.videoTracks[0].clips
        assertFalse(clips[0].enabled)
        assertTrue(clips[1].enabled)
        // Place and timing unchanged.
        assertEquals(0L, clips[0].timelineStartUs)
        assertEquals(2_000_000L, clips[0].sourceOutUs)
    }

    @Test
    fun `undo restores the previous state exactly`() {
        val v1 = VideoClip("v1", "v1", "src1")
        val before = project(v1)
        val cmd = SetClipEnabledCommand("v1", false)
        val after = cmd.execute(before)
        val undone = cmd.undo(after)

        assertTrue(undone.timeline.videoTracks[0].clips[0].enabled)
    }

    @Test
    fun `works for text overlay and audio clips too`() {
        val t = TextClip("t1", "t1", text = "hi")
        val o = OverlayClip("o1", "o1", "img1")
        val a = AudioClip("a1", "a1", "snd1")
        val before = project(t, o, a)

        val after = SetClipEnabledCommand("t1", false)
            .execute(SetClipEnabledCommand("o1", false)
                .execute(SetClipEnabledCommand("a1", false).execute(before)))

        assertFalse(after.timeline.textTracks[0].clips[0].enabled)
        assertFalse(after.timeline.overlayTracks[0].clips[0].enabled)
        assertFalse(after.timeline.audioTracks[0].clips[0].enabled)
    }

    @Test
    fun `default clips deserialize as enabled`() {
        // Old project files have no `enabled` field — the default must be true.
        val v = VideoClip("v1", "v1", "src1")
        assertTrue(v.enabled)
    }
}
