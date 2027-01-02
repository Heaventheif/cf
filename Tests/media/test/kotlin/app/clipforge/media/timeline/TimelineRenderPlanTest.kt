package app.clipforge.media.timeline

import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.MediaSources
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.timeline.TimelineRenderPlan

/**
 * Tests for [TimelineRenderPlan]: gaps, overlaps, two visual tracks, hidden/locked
 * tracks, missing sources, speed — the exact matrix demanded by plan §6 ("two clips with a gap
 * between them, two overlapping clips, two visual tracks") and §1.1.
 */
class TimelineRenderPlanTest {

    private fun project(
        videoTracks: List<VideoTrack> = emptyList(),
        audioTracks: List<AudioTrack> = emptyList(),
    ) = EditorProject(
        metadata = ProjectMetadata("p1", "Test", 0L, 0L),
        mediaSources = MediaSources(
            videos = listOf(
                app.clipforge.core.model.project.VideoSource(
                    id = "v1", uri = "content://v/1", displayName = "v1",
                    durationUs = 10_000_000L, width = 1920, height = 1080, fps = 30.0,
                ),
                app.clipforge.core.model.project.VideoSource(
                    id = "v2", uri = "content://v/2", displayName = "v2",
                    durationUs = 10_000_000L, width = 1920, height = 1080, fps = 30.0,
                ),
            ),
            audio = listOf(
                app.clipforge.core.model.project.AudioSource(
                    id = "a1", uri = "content://a/1", displayName = "a1",
                    durationUs = 10_000_000L,
                ),
            ),
        ),
        timeline = Timeline(videoTracks = videoTracks, audioTracks = audioTracks),
    )

    private fun clip(startUs: Long, sourceRef: String = "v1", durationUs: Long = 1_000_000L, speed: Double = 1.0) =
        app.clipforge.core.model.project.VideoClip(
            id = "c-$startUs", trackId = "t", sourceRef = sourceRef,
            sourceInUs = 0L, sourceOutUs = (durationUs * speed).toLong(),
            timelineStartUs = startUs, speed = speed,
        )

    @Test
    fun `sequential clips with a gap - position inside gap yields no segment`() {
        val plan = TimelineRenderPlan.fromProject(
            project(videoTracks = listOf(VideoTrack("t", clips = listOf(clip(0), clip(3_000_000L, "v2")))))
        )
        // Gap between 1s and 3s: background, not the next clip early.
        assertNull(plan.segmentAt(1_500_000L))
        assertTrue(plan.inGap(1_500_000L))
        // Duration is end of last clip (4s), not sum of clip durations (2s).
        assertEquals(4_000_000L, plan.durationUs)
    }

    @Test
    fun `overlap inside one track - first started clip wins`() {
        val plan = TimelineRenderPlan.fromProject(
            project(videoTracks = listOf(VideoTrack("t", clips = listOf(clip(0), clip(500_000L, "v2")))))
        )
        // Both active at 0.75s; the earlier-started clip wins deterministically.
        assertEquals("c-0", plan.segmentAt(750_000L)!!.clipId)
        assertEquals(2, plan.candidatesAt(750_000L).size)
    }

    @Test
    fun `two visual tracks - both clips are active during the overlap`() {
        val plan = TimelineRenderPlan.fromProject(
            project(
                videoTracks = listOf(
                    VideoTrack("t1", clips = listOf(clip(0))),
                    VideoTrack("t2", clips = listOf(clip(0, "v2"))),
                )
            )
        )
        val active = plan.candidatesAt(500_000L)
        assertEquals(2, active.size)
        assertEquals(setOf("content://v/1", "content://v/2"), active.map { it.uri }.toSet())
        // Track order is preserved (t1 before t2) for layering.
        assertTrue(active[0].trackIndex <= active[1].trackIndex)
    }

    @Test
    fun `hidden track is excluded, locked track still plays`() {
        val plan = TimelineRenderPlan.fromProject(
            project(
                videoTracks = listOf(
                    VideoTrack("t1", clips = listOf(clip(0)), hidden = true),
                    VideoTrack("t2", clips = listOf(clip(0, "v2")), locked = true),
                )
            )
        )
        assertEquals(1, plan.segments.size)
        assertEquals("content://v/2", plan.segments[0].uri)
    }

    @Test
    fun `missing sourceRef is surfaced, never dropped silently`() {
        val plan = TimelineRenderPlan.fromProject(
            project(videoTracks = listOf(VideoTrack("t", clips = listOf(clip(0, "nope")))))
        )
        assertTrue(plan.segments.isEmpty())
        assertEquals(listOf("nope"), plan.missingSourceRefs)
    }

    @Test
    fun `speed 2x halves timeline duration and keeps source range`() {
        val plan = TimelineRenderPlan.fromProject(
            project(videoTracks = listOf(VideoTrack("t", clips = listOf(clip(0, speed = 2.0)))))
        )
        // Source range 2s at 2x occupies 1s on the timeline.
        assertEquals(1_000_000L, plan.segments[0].endUs)
        assertEquals(2_000_000L, plan.segments[0].sourceOutUs)
    }

    @Test
    fun `voice from audio track carries start, end and track mute`() {
        val audioClip = app.clipforge.core.model.project.AudioClip(
            id = "a-1", trackId = "at", sourceRef = "a1",
            sourceInUs = 0L, sourceOutUs = 2_000_000L, timelineStartUs = 1_000_000L,
        )
        val plan = TimelineRenderPlan.fromProject(
            project(
                videoTracks = listOf(VideoTrack("t", clips = listOf(clip(0, "v2")))),
                audioTracks = listOf(AudioTrack("at", clips = listOf(audioClip), muted = true)),
            )
        )
        assertEquals(1, plan.voices.size)
        assertEquals(1_000_000L, plan.voices[0].startUs)
        assertEquals(3_000_000L, plan.voices[0].endUs)
        assertTrue(plan.voices[0].trackMuted)
        assertNull(plan.voiceAt(500_000L))
        assertEquals("a-1", plan.voiceAt(1_500_000L)!!.clipId)
    }

    @Test
    fun `seek before first clip and after last clip`() {
        val plan = TimelineRenderPlan.fromProject(
            project(videoTracks = listOf(VideoTrack("t", clips = listOf(clip(1_000_000L)))))
        )
        assertNull(plan.segmentAt(0L))          // before the first clip
        assertTrue(plan.inGap(0L))
        assertEquals("c-1000000", plan.segmentAt(1_500_000L)!!.clipId)
        assertNull(plan.segmentAt(2_000_000L))   // at/after end is not active
        assertTrue(!plan.inGap(2_000_000L))
    }
}
