package app.clipforge.core.model.project

import app.clipforge.core.model.timeline.FrameTimeMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P0-B regression: the timeline must support durations far beyond one minute — no 60-second
 * cap, no whole-second truncation, no overflow at 30 minutes.
 */
class LongTimelineDurationTest {

    private fun us(seconds: Long) = seconds * 1_000_000

    @Test
    fun thirtySecondProject_fullDuration() {
        val p = project(videoClip(end = us(30)))
        assertEquals(us(30), p.timeline.durationUs)
    }

    @Test
    fun sixtySecondProject_noCap() {
        val p = project(videoClip(end = us(60)))
        assertEquals(us(60), p.timeline.durationUs)
    }

    @Test
    fun ninetySecondProject() {
        val p = project(videoClip(end = us(90)))
        assertEquals(us(90), p.timeline.durationUs)
    }

    @Test
    fun fiveMinuteProject() {
        val p = project(videoClip(end = us(300)))
        assertEquals(us(300), p.timeline.durationUs)
    }

    @Test
    fun tenMinuteProject() {
        val p = project(videoClip(end = us(600)))
        assertEquals(us(600), p.timeline.durationUs)
    }

    @Test
    fun thirtyMinuteProject() {
        val p = project(videoClip(end = us(1800)))
        assertEquals(us(1800), p.timeline.durationUs)
    }

    @Test
    fun multiTrackDifferentEnds_usesFurthestEnd() {
        // Video ends at 2 min, audio at 5 min, overlay at 3 min → 5 min.
        val p = EditorProject(
            metadata = ProjectMetadata("p", "n", 0, 0),
            timeline = Timeline(
                videoTracks = listOf(VideoTrack("v", clips = listOf(videoClip("v1", end = us(120))))),
                audioTracks = listOf(
                    AudioTrack("a", clips = listOf(
                        AudioClip(
                            id = "a1", trackId = "a", sourceRef = "s",
                            sourceInUs = 0, sourceOutUs = us(300), timelineStartUs = 0,
                        ),
                    )),
                ),
                overlayTracks = listOf(
                    OverlayTrack("o", clips = listOf(
                        OverlayClip(
                            id = "o1", trackId = "o", sourceRef = "img",
                            sourceOutUs = us(180), timelineStartUs = 0,
                        ),
                    )),
                ),
            ),
        )
        assertEquals(us(300), p.timeline.durationUs)
    }

    @Test
    fun subSecondPrecisionIsKept() {
        // 60.5 s — a whole-second truncation would report 60 s.
        val p = project(videoClip(end = 60_500_000L))
        assertEquals(60_500_000L, p.timeline.durationUs)
    }

    @Test
    fun frameLevelPrecisionIsKept() {
        // Exactly 1 frame past 60 s at 29.97 fps (NTSC period).
        val ntscFrame = FrameTimeMath.frameDurationUs(30_000, 1001)
        val p = project(videoClip(end = us(60) + ntscFrame))
        assertEquals(us(60) + ntscFrame, p.timeline.durationUs)
    }

    @Test
    fun longTimeline_frameIndexingDoesNotOverflow() {
        // 30 min at 60 fps = 108 000 frames; the central frame math must
        // address the last frame exactly (seek-near-end regression).
        val idx = FrameTimeMath.frameIndexAt(us(1800) - 1, 60)
        assertEquals(107_999L, idx)
        val start = FrameTimeMath.frameStartUs(idx, 60)
        assertTrue(start < us(1800))
        assertEquals(idx, FrameTimeMath.frameIndexAt(start, 60))
    }

    @Test
    fun emptyProject_hasZeroDuration() {
        assertEquals(0L, project().timeline.durationUs)
    }

    // helpers

    private fun project(clip: VideoClip): EditorProject = project(
        Timeline(videoTracks = listOf(VideoTrack("v", clips = listOf(clip))))
    )

    private fun project(timeline: Timeline = Timeline()): EditorProject =
        EditorProject(metadata = ProjectMetadata("p", "n", 0, 0), timeline = timeline)

    private fun videoClip(id: String = "v1", end: Long): VideoClip = VideoClip(
        id = id, trackId = "v", sourceRef = "s",
        sourceInUs = 0, sourceOutUs = end, timelineStartUs = 0,
    )
}
