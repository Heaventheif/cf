package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.OverlayTrack
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the advanced timeline commands: insert/overwrite placement, slip,
 * slide, cross-track moves and composite commands.
 */
class TimelineAdvancedCommandsTest {

    private fun videoClip(
        id: String,
        startUs: Long,
        durationUs: Long,
        trackId: String = "track-1",
        speed: Double = 1.0,
    ): VideoClip = VideoClip(
        id = id, trackId = trackId, sourceRef = "src-1",
        sourceInUs = 0, sourceOutUs = durationUs, timelineStartUs = startUs, speed = speed,
    )

    private fun project(vararg clips: VideoClip, extraTracks: Timeline.() -> Timeline = { this }): EditorProject =
        TestProjects.sampleProject().copy(
            timeline = Timeline(
                videoTracks = listOf(VideoTrack(id = "track-1", clips = clips.toList())),
            ).extraTracks(),
        )

    // ShiftClipsRightCommand (INSERT mode)

    @Test
    fun shiftRight_movesClipsAtOrAfterTheInsertionPointOnly() {
        val p = project(
            videoClip("a", 0L, 2_000_000L),
            videoClip("b", 2_000_000L, 2_000_000L),
            videoClip("c", 8_000_000L, 2_000_000L),
        )
        val out = ShiftClipsRightCommand(2_000_000L, 3_000_000L).execute(p)
        val clips = out.timeline.videoTracks[0].clips.associateBy { it.id }
        assertEquals(0L, clips.getValue("a").timelineStartUs)
        assertEquals(5_000_000L, clips.getValue("b").timelineStartUs)
        assertEquals(11_000_000L, clips.getValue("c").timelineStartUs)
    }

    @Test
    fun shiftRight_undoRestoresExactly() {
        val p = project(videoClip("a", 0L, 2_000_000L), videoClip("b", 2_000_000L, 2_000_000L))
        val cmd = ShiftClipsRightCommand(0L, 1_000_000L)
        val out = cmd.undo(cmd.execute(p))
        assertEquals(p, out)
    }

    // DeleteRangeOnTrackCommand (OVERWRITE mode)

    @Test
    fun deleteRange_removesFullyInsideClips() {
        val p = project(
            videoClip("a", 0L, 2_000_000L),
            videoClip("b", 2_000_000L, 2_000_000L),
            videoClip("c", 4_000_000L, 2_000_000L),
        )
        val out = DeleteRangeOnTrackCommand("track-1", 1_000_000L, 5_000_000L).execute(p)
        val ids = out.timeline.videoTracks[0].clips.map { it.id }
        assertEquals(listOf("a", "c"), ids)
    }

    @Test
    fun deleteRange_trimsClipStraddlingTheStart() {
        // "a" spans 0..3s; range 2..4s (starts inside the clip) → tail trimmed to 2s.
        val p = project(videoClip("a", 0L, 3_000_000L))
        val out = DeleteRangeOnTrackCommand("track-1", 2_000_000L, 4_000_000L).execute(p)
        val a = out.timeline.videoTracks[0].clips.single()
        assertEquals(2_000_000L, a.sourceOutUs)
        assertEquals(0L, a.timelineStartUs)
    }

    @Test
    fun deleteRange_trimsClipStraddlingTheEnd() {
        // "a" spans 1..3s; range 0..2s (ends inside the clip) → head trimmed:
        // the clip now starts at 2s showing frames from source 1s.
        val p = project(videoClip("a", 1_000_000L, 2_000_000L))
        val out = DeleteRangeOnTrackCommand("track-1", 0L, 2_000_000L).execute(p)
        val a = out.timeline.videoTracks[0].clips.single()
        assertEquals(2_000_000L, a.timelineStartUs)
        assertEquals(1_000_000L, a.sourceInUs)
        assertEquals(2_000_000L, a.sourceOutUs)
        assertEquals(1_000_000L, a.durationOnTimelineUs)
    }

    @Test
    fun deleteRange_splitClipSpanningTheWholeRange() {
        // "a" spans 0..10s; range 3..5 → 0..3 + 5..10 remain.
        val p = project(videoClip("a", 0L, 10_000_000L))
        val out = DeleteRangeOnTrackCommand("track-1", 3_000_000L, 5_000_000L).execute(p)
        val clips = out.timeline.videoTracks[0].clips.sortedBy { it.timelineStartUs }
        assertEquals(2, clips.size)
        assertEquals(0L, clips[0].timelineStartUs)
        assertEquals(3_000_000L, clips[0].sourceOutUs)
        assertEquals(5_000_000L, clips[1].timelineStartUs)
        assertEquals(5_000_000L, clips[1].sourceInUs)
        assertEquals(10_000_000L, clips[1].sourceOutUs)
    }

    @Test
    fun deleteRange_headTrimShiftsClipAndEffectKeyframes() {
        // M9: a head trim moves the clip's local t=0 forward; clip keyframes and effect
        // keyframes must shift with it (the old clearRange trimmed source/timeline only).
        val base = project(videoClip("a", 1_000_000L, 4_000_000L).copy(
            effectIds = listOf("fx-1"),
            keyframes = listOf(
                Keyframe(Keyframe.KeyframeProperty.OPACITY, 0L, 0.0),
                Keyframe(Keyframe.KeyframeProperty.OPACITY, 2_000_000L, 1.0),
            ),
        ))
        val p = base.copy(
            effects = listOf(
                EffectInstance(
                    id = "fx-1", typeId = "effect.brightness",
                    keyframes = listOf(
                        Keyframe(Keyframe.KeyframeProperty.EFFECT_INTENSITY, 0L, 0.2),
                        Keyframe(Keyframe.KeyframeProperty.EFFECT_INTENSITY, 2_000_000L, 0.8),
                    ),
                ),
            ),
        )
        val cmd = DeleteRangeOnTrackCommand("track-1", 0L, 2_000_000L)
        val out = cmd.execute(p)
        val a = out.timeline.videoTracks[0].clips.single()
        assertEquals(2_000_000L, a.timelineStartUs)
        assertEquals(1_000_000L, a.sourceInUs)
        assertEquals(4_000_000L, a.sourceOutUs)
        // Clip keyframes shifted by -1s: old 0s drops, boundary at t=0 holds the cut value
        // (0.0 -> 1.0 over 0..2s at 1s = 0.5), old 2s becomes 1s.
        assertEquals(
            listOf(0L, 1_000_000L),
            a.keyframes!!.filter { it.property == Keyframe.KeyframeProperty.OPACITY }.map { it.timeUs },
        )
        assertEquals(
            listOf(0.5, 1.0),
            a.keyframes!!.filter { it.property == Keyframe.KeyframeProperty.OPACITY }.map { it.value },
        )
        // Effect keyframes shifted the same way (exclusive effect, same id).
        val fx = out.effects.single { it.id == "fx-1" }
        assertEquals(listOf(0L, 1_000_000L), fx.keyframes.map { it.timeUs })
        assertEquals(listOf(0.5, 0.8), fx.keyframes.map { it.value })
        // Undo restores the exact pre-edit project.
        assertEquals(p, cmd.undo(out))
    }

    @Test
    fun deleteRange_tailTrimKeepsKeyframesInPlace() {
        // Tail trim anchors the clip start: local keyframe times must NOT move.
        val p = project(videoClip("a", 0L, 4_000_000L).copy(
            keyframes = listOf(
                Keyframe(Keyframe.KeyframeProperty.OPACITY, 0L, 0.0),
                Keyframe(Keyframe.KeyframeProperty.OPACITY, 1_000_000L, 1.0),
            ),
        ))
        val out = DeleteRangeOnTrackCommand("track-1", 2_000_000L, 4_000_000L).execute(p)
        val a = out.timeline.videoTracks[0].clips.single()
        assertEquals(0L, a.timelineStartUs)
        assertEquals(2_000_000L, a.sourceOutUs)
        assertEquals(
            listOf(0L, 1_000_000L),
            a.keyframes!!.map { it.timeUs },
        )
    }

    @Test
    fun deleteRange_undoRestoresEverything() {
        val p = project(videoClip("a", 0L, 10_000_000L), videoClip("b", 10_000_000L, 2_000_000L))
        val cmd = DeleteRangeOnTrackCommand("track-1", 3_000_000L, 5_000_000L)
        assertEquals(p, cmd.undo(cmd.execute(p)))
    }

    // SlipClipCommand

    @Test
    fun slip_movesTheSourceWindowNotTheTimelinePosition() {
        val p = project(videoClip("a", 4_000_000L, 2_000_000L))
        val out = SlipClipCommand("a", 1_000_000L).execute(p)
        val a = out.timeline.videoTracks[0].clips.single()
        assertEquals(1_000_000L, a.sourceInUs)
        assertEquals(3_000_000L, a.sourceOutUs)
        assertEquals(4_000_000L, a.timelineStartUs)
    }

    @Test
    fun slip_isClampedToTheSourceBounds() {
        // src-1 is 10s; a 2s window can slip to at most 8s.
        val p = project(videoClip("a", 0L, 2_000_000L))
        val out = SlipClipCommand("a", 100_000_000L).execute(p)
        assertEquals(8_000_000L, out.timeline.videoTracks[0].clips.single().sourceInUs)
    }

    @Test
    fun slip_noopForClipsWithoutAKnownSource() {
        val text = TextClip(id = "t", trackId = "text-1", text = "hello", sourceOutUs = 2_000_000L)
        val p = TestProjects.sampleProject().copy(
            timeline = Timeline(textTracks = listOf(TextTrack(id = "text-1", clips = listOf(text)))),
        )
        assertEquals(p, SlipClipCommand("t", 1_000_000L).execute(p))
    }

    // SlideClipCommand

    @Test
    fun slide_movesTheClipWithoutOverlappingItsNeighbours() {
        val p = project(
            videoClip("a", 0L, 4_000_000L),
            videoClip("b", 4_000_000L, 2_000_000L),
            videoClip("c", 6_000_000L, 4_000_000L),
        )
        val out = SlideClipCommand("b", 100_000_000L).execute(p)
        val b = out.timeline.videoTracks[0].clips.first { it.id == "b" }
        // clamped: end (start+2s) may not pass c's start (6s) → start = 4s
        assertEquals(4_000_000L, b.timelineStartUs)
        val out2 = SlideClipCommand("b", -100_000_000L).execute(p)
        val b2 = out2.timeline.videoTracks[0].clips.first { it.id == "b" }
        // clamped: start may not go before a's end (4s)
        assertEquals(4_000_000L, b2.timelineStartUs)
    }

    @Test
    fun slide_unclampedWhenNoNeighbours() {
        val p = project(videoClip("b", 4_000_000L, 2_000_000L))
        val out = SlideClipCommand("b", -100_000_000L).execute(p)
        assertEquals(0L, out.timeline.videoTracks[0].clips.single().timelineStartUs)
    }

    // MoveClipToTrackCommand

    @Test
    fun moveToTrack_relocatesCompatibleClipAndKeepsItsPosition() {
        val p = TestProjects.sampleProject().copy(
            timeline = Timeline(
                videoTracks = listOf(
                    VideoTrack(id = "track-1", clips = listOf(videoClip("a", 3_000_000L, 2_000_000L))),
                    VideoTrack(id = "track-2"),
                ),
            ),
        )
        val out = MoveClipToTrackCommand("a", "track-2").execute(p)
        assertNull(out.timeline.videoTracks[0].clips.firstOrNull { it.id == "a" })
        val moved = out.timeline.videoTracks[1].clips.single()
        assertEquals(3_000_000L, moved.timelineStartUs)
    }

    @Test
    fun moveToTrack_refusesIncompatibleKind() {
        val audio = AudioClip(id = "au", trackId = "audio-1", sourceRef = "src-1", sourceOutUs = 2_000_000L)
        val p = TestProjects.sampleProject().copy(
            timeline = Timeline(
                videoTracks = listOf(VideoTrack(id = "track-1")),
                audioTracks = listOf(AudioTrack(id = "audio-1", clips = listOf(audio))),
            ),
        )
        val out = MoveClipToTrackCommand("au", "track-1").execute(p)
        // audio clip stays on its audio track
        assertEquals(1, out.timeline.audioTracks[0].clips.size)
        assertEquals(0, out.timeline.videoTracks[0].clips.size)
    }

    @Test
    fun moveToTrack_refusesLockedTarget() {
        val p = TestProjects.sampleProject().copy(
            timeline = Timeline(
                videoTracks = listOf(
                    VideoTrack(id = "track-1", clips = listOf(videoClip("a", 0L, 2_000_000L))),
                    VideoTrack(id = "track-2", locked = true),
                ),
            ),
        )
        assertEquals(p, MoveClipToTrackCommand("a", "track-2").execute(p))
    }

    @Test
    fun moveToTrack_textClipCanMoveToSubtitleTrack() {
        val text = TextClip(id = "t", trackId = "text-1", text = "hi", sourceOutUs = 2_000_000L)
        val p = TestProjects.sampleProject().copy(
            timeline = Timeline(
                textTracks = listOf(TextTrack(id = "text-1", clips = listOf(text))),
                subtitleTracks = listOf(app.clipforge.core.model.project.SubtitleTrack(id = "sub-1")),
            ),
        )
        val out = MoveClipToTrackCommand("t", "sub-1").execute(p)
        assertEquals(0, out.timeline.textTracks[0].clips.size)
        assertEquals("t", out.timeline.subtitleTracks[0].clips.single().id)
    }

    @Test
    fun moveToTrack_overlayClipMovesBetweenOverlayTracks() {
        val ov = OverlayClip(id = "ov", trackId = "overlay-1", sourceRef = "img-1", sourceOutUs = 2_000_000L)
        val p = TestProjects.sampleProject().copy(
            timeline = Timeline(
                overlayTracks = listOf(
                    OverlayTrack(id = "overlay-1", clips = listOf(ov)),
                    OverlayTrack(id = "overlay-2"),
                ),
            ),
        )
        val out = MoveClipToTrackCommand("ov", "overlay-2").execute(p)
        assertEquals(0, out.timeline.overlayTracks[0].clips.size)
        assertEquals("ov", out.timeline.overlayTracks[1].clips.single().id)
    }

    // CompositeCommand

    @Test
    fun composite_undoRestoresThePreEditStateAsOneStep() {
        val session = EditingSession(
            project(videoClip("a", 0L, 2_000_000L), videoClip("b", 2_000_000L, 2_000_000L)),
        )
        val before = session.project
        session.apply(
            CompositeCommand(
                "insert at playhead",
                listOf(
                    // simulate an added clip placed at 1s…
                    MoveClipCommand("b", 1_000_000L),
                    // …pushing later clips right by 2s
                    ShiftClipsRightCommand(1_000_000L, 2_000_000L),
                ),
            ),
        )
        val after = session.project
        assertTrue(after != before)
        session.undo()
        assertEquals(before, session.project)
        session.redo()
        assertEquals(after, session.project)
    }
}
