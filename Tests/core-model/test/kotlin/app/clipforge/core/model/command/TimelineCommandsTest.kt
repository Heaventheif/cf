package app.clipforge.core.model.command

import app.clipforge.core.model.project.Canvas
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineCommandsTest {

    private fun sessionWithClips(vararg clips: VideoClip): EditingSession {
        val project = TestProjects.sampleProject().copy(
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = clips.toList())))
        )
        return EditingSession(project)
    }

    private fun clip(id: String, startUs: Long, durationUs: Long, speed: Double = 1.0): VideoClip =
        VideoClip(
            id = id, trackId = "track-1", sourceRef = "src-1",
            sourceInUs = 0, sourceOutUs = durationUs, timelineStartUs = startUs, speed = speed,
        )

    private fun clipsOf(s: EditingSession): List<VideoClip> =
        s.project.timeline.videoTracks[0].clips.sortedBy { it.timelineStartUs }

    @Test
    fun split_producesTwoAdjacentClips() {
        val session = sessionWithClips(clip("a", 0L, 10_000_000L))
        session.apply(SplitClipCommand("a", 4_000_000L))
        val clips = clipsOf(session)
        assertEquals(2, clips.size)
        assertEquals(0L, clips[0].timelineStartUs)
        assertEquals(4_000_000L, clips[0].sourceOutUs)
        assertEquals(4_000_000L, clips[1].timelineStartUs)
        assertEquals(4_000_000L, clips[1].sourceInUs)
        assertEquals(10_000_000L, clips[1].sourceOutUs)
        session.undo()
        assertEquals(1, clipsOf(session).size)
    }

    @Test
    fun split_respectsSpeed() {
        // 2x speed: 10s source = 5s on timeline; split at 2s timeline = 4s source.
        val session = sessionWithClips(clip("a", 0L, 10_000_000L, speed = 2.0))
        session.apply(SplitClipCommand("a", 2_000_000L))
        val clips = clipsOf(session)
        assertEquals(4_000_000L, clips[0].sourceOutUs)
        assertEquals(4_000_000L, clips[1].sourceInUs)
    }

    @Test
    fun rippleDelete_shiftsLaterClipsLeft() {
        val session = sessionWithClips(
            clip("a", 0L, 4_000_000L),
            clip("b", 4_000_000L, 6_000_000L),
            clip("c", 10_000_000L, 4_000_000L),
        )
        session.apply(RippleDeleteClipCommand("b"))
        val clips = clipsOf(session)
        assertEquals(2, clips.size)
        assertEquals("a", clips[0].id)
        assertEquals("c", clips[1].id)
        assertEquals(4_000_000L, clips[1].timelineStartUs)
        session.undo()
        assertEquals(3, clipsOf(session).size)
    }

    @Test
    fun rippleDelete_doesNotShiftCrossTrackClipStartingInsideRemovedRange() {
        // Video A 5-10 s on track-1; a voice-over on ANOTHER track playing 6-8 s (inside A).
        val voice = clip("voice", 6_000_000L, 2_000_000L).copy(trackId = "track-2")
        val base = sessionWithClips(clip("a", 5_000_000L, 5_000_000L), clip("c", 10_000_000L, 4_000_000L))
        val project = base.project
        val withSecond = project.copy(
            timeline = project.timeline.copy(
                videoTracks = project.timeline.videoTracks +
                    app.clipforge.core.model.project.VideoTrack(id = "track-2", clips = listOf(voice)),
            ),
        )
        val session = EditingSession(withSecond)
        session.apply(RippleDeleteClipCommand("a"))
        val v = session.project.timeline.videoTracks.first { it.id == "track-2" }.clips.single()
        assertEquals(6_000_000L, v.timelineStartUs)
        val c = session.project.timeline.videoTracks.first { it.id == "track-1" }.clips.single()
        assertEquals(5_000_000L, c.timelineStartUs)
    }

    @Test
    fun moveClip_coalescedDrag_singleUndo() {
        val session = sessionWithClips(clip("a", 0L, 4_000_000L))
        repeat(20) { i -> session.apply(MoveClipCommand("a", i * 100_000L)) }
        session.undo()
        assertEquals(0L, clipsOf(session)[0].timelineStartUs)
    }

    @Test
    fun setSpeed_clampedAndAdjustsTimelineDuration() {
        val session = sessionWithClips(clip("a", 0L, 10_000_000L))
        session.apply(SetClipSpeedCommand("a", 2.0))
        assertEquals(2.0, clipsOf(session)[0].speed, 0.001)
        assertEquals(5_000_000L, session.project.timeline.durationUs)
        session.apply(SetClipSpeedCommand("a", 99.0))
        assertEquals(SetClipSpeedCommand.MAX_SPEED, clipsOf(session)[0].speed, 0.001)
        session.undo()
        assertEquals(2.0, clipsOf(session)[0].speed, 0.001)
    }

    @Test
    fun setCanvas_changesDimensions_undoRestores() {
        val session = sessionWithClips(clip("a", 0L, 4_000_000L))
        session.apply(SetCanvasCommand(Canvas.AspectRatio.R9_16))
        assertEquals(1080, session.project.canvas.width)
        assertEquals(1920, session.project.canvas.height)
        session.undo()
        assertEquals(1920, session.project.canvas.width)
    }

    @Test
    fun trimAndSpeed_persistThroughRoundTrip() {
        val session = sessionWithClips(clip("a", 0L, 10_000_000L))
        session.apply(TrimClipCommand("a", 1_000_000L, 9_000_000L))
        session.apply(SetClipSpeedCommand("a", 0.5))
        val restored = app.clipforge.core.model.serialization.ProjectSerialization
            .deserializeFile(
                app.clipforge.core.model.serialization.ProjectSerialization.serializeFile(session.project)
            )
        val restoredClip = restored.timeline.videoTracks[0].clips[0]
        assertEquals(1_000_000L, restoredClip.sourceInUs)
        assertEquals(9_000_000L, restoredClip.sourceOutUs)
        assertEquals(0.5, restoredClip.speed, 0.001)
        assertTrue(restored.timeline.durationUs in 15_000_000L..17_000_000L)
    }

    @Test
    fun split_producesDistinctIds_soEachHalfIsAddressable() {
        val session = sessionWithClips(clip("a", 0L, 10_000_000L))
        session.apply(SplitClipCommand("a", 4_000_000L))
        val ids = clipsOf(session).map { it.id }
        assertEquals(2, ids.distinct().size)
        // Deleting one half must not delete the other.
        session.apply(RemoveClipCommand(ids[1]))
        assertEquals(1, clipsOf(session).size)
        assertEquals("a", clipsOf(session)[0].id)
    }

    @Test
    fun split_twice_keepsThreeDistinctClips() {
        val session = sessionWithClips(clip("a", 0L, 12_000_000L))
        session.apply(SplitClipCommand("a", 4_000_000L))
        val right = clipsOf(session)[1]
        session.apply(SplitClipCommand(right.id, 8_000_000L))
        val clips = clipsOf(session)
        assertEquals(3, clips.size)
        assertEquals(3, clips.map { it.id }.distinct().size)
        assertEquals(12_000_000L, clips.sumOf { it.durationOnTimelineUs })
    }
}
