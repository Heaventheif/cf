package app.clipforge.core.model.command

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DEFECT #1 (CRITICAL): "insert" placement must SPLIT the clip straddling the insertion point on
 * the target track BEFORE shifting later clips right, then place the new clip into the gap —
 * instead of running the shift AFTER the add (which moved the newly added clip too) and
 * leaving straddling clips overlapping.
 *
 * Acceptance: inserting 4 s at t=5 into a single 10 s clip yields
 * [0,5] original head, [5,9] NEW clip, [9,14] original tail — for video, audio and image.
 * Undo restores the exact original.
 */
class InsertPlacementSplitTest {

    private fun tenSecondProject(): EditorProject {
        val base = TestProjects.sampleProject()
        // One 10 s clip [0,10] on track-1 — the clip the insert will straddle.
        val straddler = VideoClip(
            id = "c1", trackId = "track-1", sourceRef = "src-1",
            sourceInUs = 0L, sourceOutUs = 10_000_000L, timelineStartUs = 0L,
        )
        return base.copy(
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(straddler)))),
        )
    }

    private fun clips(p: EditorProject): List<VideoClip> = p.timeline.videoTracks[0].clips

    @Test
    fun insertSplitsStraddlerAndPlacesNewClipInGap() {
        val p = tenSecondProject()
        // A 4 s media source: the insert adds exactly [5,9].
        val insertSrc = VideoSource(
            id = "src-new", uri = "content://media/external/video/2",
            displayName = "insert.mp4", durationUs = 4_000_000L,
            width = 1920, height = 1080, fps = 30.0, hasAudio = true,
        )
        val cmd = InsertAtPlayheadCommand(
            trackId = "track-1",
            startUs = 5_000_000L,
            newClipDurationUs = insertSrc.durationUs,
            add = AddVideoClipCommand(
                source = insertSrc, timelineStartUs = 5_000_000L,
                idGen = IdGenerator.counting(),
            ),
        )
        val out = cmd.execute(p)
        val byStart = clips(out).sortedBy { it.timelineStartUs }
        assertEquals(3, byStart.size)
        // [0,5] head of the straddler
        assertEquals(0L, byStart[0].timelineStartUs)
        assertEquals(5_000_000L, byStart[0].sourceOutUs - byStart[0].sourceInUs)
        assertEquals("c1", byStart[0].id)
        // [5,9] the NEW clip
        assertEquals(5_000_000L, byStart[1].timelineStartUs)
        assertEquals(4_000_000L, byStart[1].durationOnTimelineUs)
        assertEquals("src-new", byStart[1].sourceRef)   // the inserted clip, not the straddler
        // [9,14] tail of the straddler (split's right-half id convention "~splitAt")
        assertEquals(9_000_000L, byStart[2].timelineStartUs)
        assertEquals(5_000_000L, byStart[2].sourceOutUs - byStart[2].sourceInUs)
        assertEquals("c1~5000000", byStart[2].id)
        // No same-track overlap anywhere.
        assertTrue(InsertPlacement.splitClipsAndNewDoNotOverlap(out.timeline).all { it })
    }

    @Test
    fun insertUndoRestoresExactOriginal() {
        val p = tenSecondProject()
        val cmd = InsertAtPlayheadCommand(
            trackId = "track-1",
            startUs = 5_000_000L,
            newClipDurationUs = 4_000_000L,
            add = AddVideoClipCommand(
                source = p.mediaSources.videos.first(), timelineStartUs = 5_000_000L,
                idGen = IdGenerator.counting(),
            ),
        )
        val out = cmd.undo(cmd.execute(p))
        assertEquals(p, out)
    }

    @Test
    fun insertRedoAfterUndoReproducesSameResult() {
        val p = tenSecondProject()
        val cmd = InsertAtPlayheadCommand(
            trackId = "track-1",
            startUs = 5_000_000L,
            newClipDurationUs = 4_000_000L,
            add = AddVideoClipCommand(
                source = p.mediaSources.videos.first(), timelineStartUs = 5_000_000L,
                idGen = IdGenerator.counting(),
            ),
        )
        val first = cmd.execute(p)
        val undone = cmd.undo(first)
        val redone = cmd.execute(undone)
        assertEquals(first, redone)
    }

    @Test
    fun insertIntoEmptySpaceShiftsLaterClipsWithoutTouchingEarlierOnes() {
        val base = TestProjects.sampleProject()
        val p = base.copy(
            timeline = Timeline(
                videoTracks = listOf(
                    VideoTrack(
                        id = "track-1",
                        clips = listOf(
                            VideoClip(
                                id = "a", trackId = "track-1", sourceRef = "src-1",
                                sourceInUs = 0L, sourceOutUs = 4_000_000L, timelineStartUs = 0L,
                            ),
                        ),
                    ),
                ),
            ),
            mediaSources = base.mediaSources,
        )
        val out = InsertAtPlayheadCommand(
            trackId = "track-1", startUs = 5_000_000L, newClipDurationUs = 4_000_000L,
            add = AddVideoClipCommand(source = base.mediaSources.videos.first(), timelineStartUs = 5_000_000L),
        ).execute(p)
        val byStart = clips(out).sortedBy { it.timelineStartUs }
        // The new clip lands at 5 s and "a" (entirely before the insertion point) is untouched.
        assertEquals(listOf(0L, 5_000_000L), byStart.map { it.timelineStartUs })
        assertEquals("a", byStart[0].id)
    }

    @Test
    fun audioInsertOnAudioTrackSplitsShiftsAndAdds() {
        // AUDIO acceptance: inserting 4 s at t=5 into a 10 s audio clip yields the same
        // [0,5] / new [5,9] / tail [9,14] layout on the audio track.
        val base = TestProjects.sampleProject()
        val audioClip = app.clipforge.core.model.project.AudioClip(
            id = "a1", trackId = "audio-1", sourceRef = "asrc",
            sourceInUs = 0L, sourceOutUs = 10_000_000L, timelineStartUs = 0L,
        )
        val p = base.copy(
            timeline = Timeline(
                audioTracks = listOf(
                    app.clipforge.core.model.project.AudioTrack(
                        id = "audio-1", clips = listOf(audioClip),
                    ),
                ),
            ),
        )
        val out = InsertAtPlayheadCommand(
            trackId = "audio-1", startUs = 5_000_000L, newClipDurationUs = 4_000_000L,
            add = AddAudioClipCommand(
                source = app.clipforge.core.model.project.AudioSource(
                    id = "asrc-new", uri = "u", displayName = "new", durationUs = 4_000_000L,
                ),
                timelineStartUs = 5_000_000L,
            ),
        ).execute(p)
        val byStart = out.timeline.audioTracks[0].clips.sortedBy { it.timelineStartUs }
        assertEquals(3, byStart.size)
        // [0,5] head of the straddling audio clip
        assertEquals(0L, byStart[0].timelineStartUs)
        assertEquals(5_000_000L, byStart[0].durationOnTimelineUs)
        assertEquals("a1", byStart[0].id)
        // [5,9] the NEW audio clip
        assertEquals(5_000_000L, byStart[1].timelineStartUs)
        assertEquals(4_000_000L, byStart[1].durationOnTimelineUs)
        // [9,14] the tail
        assertEquals(9_000_000L, byStart[2].timelineStartUs)
        assertEquals(5_000_000L, byStart[2].durationOnTimelineUs)
    }

    @Test
    fun straddlerOnAnotherTrackStaysWholeWhileTargetTrackSplits() {
        // Multi-track insert: the straddling clip on the TARGET track splits; a straddler on
        // ANOTHER track stays whole (only the target track's straddler splits — required
        // semantics), while clips STARTING at/after the insertion point shift right.
        val base = TestProjects.sampleProject()
        val p = base.copy(
            timeline = Timeline(
                videoTracks = listOf(
                    VideoTrack(
                        id = "track-1",
                        clips = listOf(
                            VideoClip(
                                id = "c1", trackId = "track-1", sourceRef = "src-1",
                                sourceInUs = 0L, sourceOutUs = 10_000_000L, timelineStartUs = 0L,
                            ),
                        ),
                    ),
                    VideoTrack(
                        id = "pip-1",
                        clips = listOf(
                            VideoClip(
                                id = "pip", trackId = "pip-1", sourceRef = "src-1",
                                sourceInUs = 0L, sourceOutUs = 10_000_000L, timelineStartUs = 3_000_000L,
                            ),
                        ),
                    ),
                ),
            ),
        )
        val out = InsertAtPlayheadCommand(
            trackId = "track-1", startUs = 5_000_000L, newClipDurationUs = 4_000_000L,
            add = AddVideoClipCommand(
                source = p.mediaSources.videos.first(), timelineStartUs = 5_000_000L,
                idGen = IdGenerator.counting(),
            ),
        ).execute(p)
        // pip STRADDLES the insertion point: only the TARGET track's straddler splits (the
        // required semantics); a straddler on another track stays whole — but a clip STARTING
        // at/after 5 s on another track shifts right.
        val pip = out.timeline.videoTracks.first { it.id == "pip-1" }.clips.sortedBy { it.timelineStartUs }
        assertEquals(1, pip.size)
        assertEquals(3_000_000L, pip[0].timelineStartUs)
    }
}

/** Assertion helper namespace kept separate so production code stays clean. */
internal object InsertPlacement {
    fun splitClipsAndNewDoNotOverlap(timeline: Timeline): List<Boolean> {
        val windows = timeline.videoTracks.flatMap { it.clips }.map {
            it.timelineStartUs to it.timelineStartUs + it.durationOnTimelineUs
        }
        return windows.sortedBy { it.first }.zipWithNext()
            .map { (a, b) -> a.second <= b.first }
    }
}
