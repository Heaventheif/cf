package app.clipforge.media.timeline

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.Canvas
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.MediaSources
import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.OverlayTrack
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.timeline.TimelineRenderPlan

/**
 * regression: the render-plan duration and the project timeline duration must follow the SAME
 * semantics.
 */
class TimelineDurationParityTest {

    private fun baseProject(): EditorProject = EditorProject(
        metadata = ProjectMetadata(projectId = "p", name = "p", createdAt = 1L, updatedAt = 1L),
        mediaSources = MediaSources(
            videos = listOf(
                VideoSource(
                    id = "v1", uri = "content://v/1", displayName = "v.mp4",
                    durationUs = 10_000_000L, width = 1920, height = 1080, fps = 30.0,
                ),
            ),
        ),
        timeline = Timeline(
            videoTracks = listOf(
                VideoTrack(
                    id = "t1",
                    clips = listOf(
                        VideoClip(
                            id = "c1", trackId = "t1", sourceRef = "v1",
                            sourceInUs = 0L, sourceOutUs = 10_000_000L, timelineStartUs = 0L,
                        ),
                    ),
                ),
            ),
        ),
        canvas = Canvas.from(Canvas.AspectRatio.R16_9),
    )

    private fun withText(project: EditorProject, startUs: Long, durationUs: Long): EditorProject =
        project.copy(
            timeline = project.timeline.copy(
                textTracks = listOf(
                    TextTrack(
                        id = "tt1",
                        clips = listOf(
                            TextClip(
                                id = "tc1", trackId = "tt1", text = "tail",
                                sourceInUs = 0L, sourceOutUs = durationUs,
                                timelineStartUs = startUs,
                            ),
                        ),
                    ),
                ),
            ),
        )

    @Test
    fun `video only durations agree`() {
        val p = baseProject()
        assertEquals(10_000_000L, p.timeline.durationUs)
        assertEquals(10_000_000L, TimelineRenderPlan.fromProject(p).durationUs)
    }

    @Test
    fun `text overlay beyond the last video frame extends both durations equally`() {
        val p = withText(baseProject(), startUs = 8_000_000L, durationUs = 9_000_000L) // ends at 17s
        val plan = TimelineRenderPlan.fromProject(p)
        assertEquals(17_000_000L, p.timeline.durationUs)
        assertEquals(
            "the export must not truncate a tail text overlay",
            17_000_000L, plan.durationUs,
        )
    }

    @Test
    fun `subtitle track beyond the last video frame extends the plan duration`() {
        val p = baseProject().copy(
            timeline = baseProject().timeline.copy(
                subtitleTracks = listOf(
                    app.clipforge.core.model.project.SubtitleTrack(
                        id = "st1",
                        clips = listOf(
                            TextClip(
                                id = "sc1", trackId = "st1", text = "sub",
                                sourceInUs = 0L, sourceOutUs = 4_000_000L,
                                timelineStartUs = 9_000_000L, // ends at 13s > 10s
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(13_000_000L, p.timeline.durationUs)
        assertEquals(13_000_000L, TimelineRenderPlan.fromProject(p).durationUs)
    }

    @Test
    fun `image overlay track beyond the last video frame extends the plan duration`() {
        val p = baseProject().copy(
            mediaSources = baseProject().mediaSources.copy(
                images = listOf(
                    ImageSource(
                        id = "img1", uri = "content://i/1", displayName = "logo.png",
                        width = 200, height = 200,
                    ),
                ),
            ),
            timeline = baseProject().timeline.copy(
                overlayTracks = listOf(
                    OverlayTrack(
                        id = "ot1",
                        clips = listOf(
                            OverlayClip(
                                id = "oc1", trackId = "ot1", sourceRef = "img1",
                                sourceInUs = 0L, sourceOutUs = 6_000_000L,
                                timelineStartUs = 9_000_000L, // ends at 15s
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(15_000_000L, p.timeline.durationUs)
        assertEquals(15_000_000L, TimelineRenderPlan.fromProject(p).durationUs)
    }

    @Test
    fun `audio-only extension extends both durations`() {
        val p = baseProject().copy(
            mediaSources = baseProject().mediaSources.copy(
                audio = listOf(
                    AudioSource(
                        id = "a1", uri = "content://a/1", displayName = "m.mp3",
                        durationUs = 30_000_000L,
                    ),
                ),
            ),
            timeline = baseProject().timeline.copy(
                audioTracks = listOf(
                    AudioTrack(
                        id = "at1",
                        clips = listOf(
                            AudioClip(
                                id = "ac1", trackId = "at1", sourceRef = "a1",
                                sourceInUs = 0L, sourceOutUs = 20_000_000L,
                                timelineStartUs = 2_000_000L, // ends at 22s
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(22_000_000L, p.timeline.durationUs)
        assertEquals(22_000_000L, TimelineRenderPlan.fromProject(p).durationUs)
    }

    @Test
    fun `gaps are preserved not collapsed`() {
        // Two clips with a 3s gap: the timeline keeps the gap; the plan's
        // duration is the END of the last clip (13s), not the sum (10s).
        val p = baseProject().copy(
            mediaSources = baseProject().mediaSources.copy(
                videos = baseProject().mediaSources.videos + VideoSource(
                    id = "v2", uri = "content://v/2", displayName = "w.mp4",
                    durationUs = 6_000_000L, width = 1920, height = 1080, fps = 30.0,
                ),
            ),
            timeline = baseProject().timeline.copy(
                videoTracks = listOf(
                    VideoTrack(
                        id = "t1",
                        clips = listOf(
                            VideoClip(
                                id = "c1", trackId = "t1", sourceRef = "v1",
                                sourceInUs = 0L, sourceOutUs = 10_000_000L, timelineStartUs = 0L,
                            ),
                            VideoClip(
                                id = "c2", trackId = "t1", sourceRef = "v2",
                                sourceInUs = 0L, sourceOutUs = 6_000_000L,
                                timelineStartUs = 13_000_000L,
                            ),
                        ),
                    ),
                ),
            ),
        )
        val plan = TimelineRenderPlan.fromProject(p)
        assertEquals(19_000_000L, p.timeline.durationUs)
        assertEquals(19_000_000L, plan.durationUs)
        // The gap is detectable and NOT normalized away.
        assertTrue(plan.inGap(11_000_000L))
        assertFalse(plan.inGap(14_000_000L))
    }

    @Test
    fun `overlaps are preserved not merged`() {
        // Two clips overlapping by 2s on one track: first-started wins for
        // rendering, but the timeline length is the union end (12s).
        val p = baseProject().copy(
            mediaSources = baseProject().mediaSources.copy(
                videos = baseProject().mediaSources.videos + VideoSource(
                    id = "v2", uri = "content://v/2", displayName = "w.mp4",
                    durationUs = 6_000_000L, width = 1920, height = 1080, fps = 30.0,
                ),
            ),
            timeline = baseProject().timeline.copy(
                videoTracks = listOf(
                    VideoTrack(
                        id = "t1",
                        clips = listOf(
                            VideoClip(
                                id = "c1", trackId = "t1", sourceRef = "v1",
                                sourceInUs = 0L, sourceOutUs = 10_000_000L, timelineStartUs = 0L,
                            ),
                            VideoClip(
                                id = "c2", trackId = "t1", sourceRef = "v2",
                                sourceInUs = 0L, sourceOutUs = 4_000_000L,
                                timelineStartUs = 8_000_000L, // ends at 12s
                            ),
                        ),
                    ),
                ),
            ),
        )
        val plan = TimelineRenderPlan.fromProject(p)
        assertEquals(12_000_000L, p.timeline.durationUs)
        assertEquals(12_000_000L, plan.durationUs)
        // Deterministic overlap policy: at 9s the first started clip wins.
        assertEquals("c1", plan.segmentAt(9_000_000L)?.clipId)
    }

    @Test
    fun `hidden text track does not extend the duration`() {
        val p = withText(baseProject(), startUs = 8_000_000L, durationUs = 9_000_000L)
            .copy(
                timeline = withText(baseProject(), 8_000_000L, 9_000_000L).timeline.copy(
                    textTracks = listOf(
                        TextTrack(id = "tt1", hidden = true, clips = withText(baseProject(), 8_000_000L, 9_000_000L).timeline.textTracks[0].clips),
                    ),
                ),
            )
        val plan = TimelineRenderPlan.fromProject(p)
        assertEquals("hidden tracks are excluded from rendering and from the duration",
            10_000_000L, plan.durationUs)
        // The project model's Timeline.durationUs counts hidden tracks (it does not filter) — a KNOWN
        // semantic difference; the plan is the export truth. This test pins the plan side.
        assertEquals(17_000_000L, p.timeline.durationUs)
    }

    @Test
    fun `mixed media durations agree`() {
        // video (0..10s) + still image (10..14s) + text tail (12..20s) + audio (5..25s)
        val p = baseProject().copy(
            mediaSources = baseProject().mediaSources.copy(
                images = listOf(
                    ImageSource(id = "img1", uri = "content://i/1", displayName = "p.jpg", width = 100, height = 100),
                ),
                audio = listOf(
                    AudioSource(id = "a1", uri = "content://a/1", displayName = "m.mp3", durationUs = 30_000_000L),
                ),
            ),
            timeline = baseProject().timeline.copy(
                videoTracks = listOf(
                    VideoTrack(
                        id = "t1",
                        clips = listOf(
                            VideoClip(
                                id = "c1", trackId = "t1", sourceRef = "v1",
                                sourceInUs = 0L, sourceOutUs = 10_000_000L, timelineStartUs = 0L,
                            ),
                            VideoClip(
                                id = "c2", trackId = "t1", sourceRef = "img1",
                                sourceInUs = 0L, sourceOutUs = 4_000_000L, timelineStartUs = 10_000_000L,
                            ),
                        ),
                    ),
                ),
                textTracks = listOf(
                    TextTrack(
                        id = "tt1",
                        clips = listOf(
                            TextClip(
                                id = "tc1", trackId = "tt1", text = "t",
                                sourceInUs = 0L, sourceOutUs = 8_000_000L, timelineStartUs = 12_000_000L,
                            ),
                        ),
                    ),
                ),
                audioTracks = listOf(
                    AudioTrack(
                        id = "at1",
                        clips = listOf(
                            AudioClip(
                                id = "ac1", trackId = "at1", sourceRef = "a1",
                                sourceInUs = 0L, sourceOutUs = 20_000_000L, timelineStartUs = 5_000_000L,
                            ),
                        ),
                    ),
                ),
            ),
        )
        val plan = TimelineRenderPlan.fromProject(p)
        assertEquals(25_000_000L, p.timeline.durationUs)
        assertEquals(25_000_000L, plan.durationUs)
        // Composition inputs: 1 video segment, 1 still, 1 voice, 1 text overlay.
        assertEquals(1, plan.segments.size)
        assertEquals(1, plan.stills.size)
        assertEquals(1, plan.voices.size)
        assertEquals(1, plan.overlays.size)
    }
}
