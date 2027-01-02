package app.clipforge.feature.export

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.Canvas
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.MediaSources
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.timeline.TimelineRenderPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * regression: still-image-only projects must be exportable. the GL backend is forced whenever
 * stills exist (Transformer cannot render image clips) — never a silently dropped layer;
 */
class StillImageExportGateTest {

    private fun imageProject(clipCount: Int): EditorProject {
        val images = (1..clipCount).map {
            ImageSource(
                id = "img-$it", uri = "content://media/external/images/$it",
                displayName = "photo$it.jpg", width = 4000, height = 3000,
            )
        }
        val clips = images.mapIndexed { i, img ->
            VideoClip(
                id = "clip-${img.id}", trackId = "track-1", sourceRef = img.id,
                sourceInUs = 0L, sourceOutUs = 4_000_000L,
                timelineStartUs = i * 4_000_000L,
            )
        }
        return EditorProject(
            metadata = app.clipforge.core.model.project.ProjectMetadata(
                projectId = "p-stills", name = "Stills",
                createdAt = 1L, updatedAt = 1L,
            ),
            mediaSources = MediaSources(images = images),
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = clips))),
            canvas = Canvas.from(Canvas.AspectRatio.R4_3),
        )
    }

    private fun mixedProject(): EditorProject {
        val video = VideoSource(
            id = "src-1", uri = "content://media/external/video/1",
            displayName = "a.mp4", durationUs = 6_000_000L,
            width = 1920, height = 1080, fps = 30.0, hasAudio = false,
        )
        val image = ImageSource(
            id = "img-1", uri = "content://media/external/images/1",
            displayName = "b.jpg", width = 1000, height = 1000,
        )
        val clips = listOf(
            VideoClip(
                id = "clip-v", trackId = "track-1", sourceRef = video.id,
                sourceInUs = 0L, sourceOutUs = 6_000_000L, timelineStartUs = 0L,
            ),
            VideoClip(
                id = "clip-i", trackId = "track-1", sourceRef = image.id,
                sourceInUs = 0L, sourceOutUs = 3_000_000L, timelineStartUs = 6_000_000L,
            ),
        )
        return EditorProject(
            metadata = app.clipforge.core.model.project.ProjectMetadata(
                projectId = "p-mixed", name = "Mixed",
                createdAt = 1L, updatedAt = 1L,
            ),
            mediaSources = MediaSources(videos = listOf(video), images = listOf(image)),
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "track-1", clips = clips))),
            canvas = Canvas.from(Canvas.AspectRatio.R16_9),
        )
    }

    /** Calls the PRODUCTION pre-flight gate (weak-test fix: the old helper duplicated the check). */
    private fun exportGateRejectsAsEmpty(project: EditorProject): Boolean =
        app.clipforge.media.export.ExportPreFlight.check(project, emptyMap(), null) is
            app.clipforge.media.api.ExportPreflightResult.Failed

    @Test
    fun `single still image project passes the export gate`() {
        val plan = TimelineRenderPlan.fromProject(imageProject(clipCount = 1))
        assertEquals(0, plan.segments.size)
        assertEquals(1, plan.stills.size)
        assertTrue("A single-still project must not be rejected as empty", !exportGateRejectsAsEmpty(imageProject(clipCount = 1)))
        assertEquals(4_000_000L, plan.durationUs)
    }

    @Test
    fun `multiple still images pass the gate and keep ordering and duration`() {
        val project = imageProject(clipCount = 3)
        val plan = TimelineRenderPlan.fromProject(project)
        assertEquals(3, plan.stills.size)
        assertTrue(!exportGateRejectsAsEmpty(project))
        // Ordering and per-image duration preserved: 3 x 4s back-to-back.
        assertEquals(listOf(0L, 4_000_000L, 8_000_000L), plan.stills.map { it.startUs })
        assertEquals(12_000_000L, plan.durationUs)
    }

    @Test
    fun `mixed video and still timeline passes the gate and extends duration`() {
        val plan = TimelineRenderPlan.fromProject(mixedProject())
        assertEquals(1, plan.segments.size)
        assertEquals(1, plan.stills.size)
        assertTrue(!exportGateRejectsAsEmpty(mixedProject()))
        // The still extends the composition past the video's 6s.
        assertEquals(9_000_000L, plan.durationUs)
    }

    @Test
    fun `still with audio track passes the gate and mixes the voice`() {
        val base = imageProject(clipCount = 1)
        val audio = AudioSource(
            id = "asrc-1", uri = "content://media/external/audio/1",
            displayName = "music.mp3", durationUs = 4_000_000L,
        )
        val withAudio = base.copy(
            mediaSources = base.mediaSources.copy(audio = listOf(audio)),
            timeline = base.timeline.copy(
                audioTracks = listOf(
                    AudioTrack(
                        id = "atrack-1",
                        clips = listOf(
                            AudioClip(
                                id = "aclip-1", trackId = "atrack-1", sourceRef = audio.id,
                                sourceInUs = 0L, sourceOutUs = 4_000_000L, timelineStartUs = 0L,
                            ),
                        ),
                    ),
                ),
            ),
        )
        val plan = TimelineRenderPlan.fromProject(withAudio)
        assertTrue(!exportGateRejectsAsEmpty(withAudio))
        assertEquals(1, plan.voices.size)
        // The audio contribution is REQUIRED → the export must contain a track.
        assertTrue(
            app.clipforge.media.export.AudioMixdown.expectsAudio(withAudio, plan),
        )
    }

    @Test
    fun `still with transition routes to the gl backend`() {
        val base = imageProject(clipCount = 2)
        val withTransition = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(
                    VideoTrack(
                        id = "track-1",
                        clips = base.timeline.videoTracks[0].clips.mapIndexed { i, clip ->
                            if (i == 0) clip.copy(transitionOutId = "tr-x") else clip
                        },
                    ),
                ),
            ),
            transitions = listOf(
                app.clipforge.core.model.project.TransitionInstance(
                    id = "tr-x", typeId = "transition.dissolve", durationUs = 800_000L,
                ),
            ),
        )
        // Image clips alone already force GL; with a transition the routing must STILL be GL (never
        // silently downgraded to a Transformer export that would drop the stills).
        val routing = app.clipforge.media.export.ExportBackendRouter.route(withTransition, null)
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
        assertTrue(routing.forcedBy.any { it.contains("image clips") })
    }

    @Test
    fun `truly empty project is still rejected`() {
        val empty = EditorProject(
            metadata = app.clipforge.core.model.project.ProjectMetadata(
                projectId = "p-empty", name = "Empty", createdAt = 1L, updatedAt = 1L,
            ),
        )
        val plan = TimelineRenderPlan.fromProject(empty)
        assertEquals(0, plan.segments.size)
        assertEquals(0, plan.stills.size)
        assertTrue("An empty timeline must be rejected", exportGateRejectsAsEmpty(empty))
    }

    @Test
    fun `invalid image source ref is surfaced not silently dropped`() {
        // A clip whose sourceRef points at NO known source: the plan must report it in
        // missingSourceRefs (the export fails by NAME), never silently skip the layer.
        val base = imageProject(clipCount = 1)
        val dangling = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(
                    VideoTrack(
                        id = "track-1",
                        clips = listOf(
                            base.timeline.videoTracks[0].clips[0].copy(sourceRef = "img-missing"),
                        ),
                    ),
                ),
            ),
        )
        val plan = TimelineRenderPlan.fromProject(dangling)
        assertTrue(plan.missingSourceRefs.contains("img-missing"))
        assertEquals(0, plan.stills.size)
        // A project with ONLY a dangling ref has nothing renderable → gate rejects.
        assertTrue(exportGateRejectsAsEmpty(dangling))
    }

    @Test
    fun `still-only timeline keeps deterministic duration for the frame grid`() {
        // 12s of stills at 30fps: the export frame grid (pinned in the media module's
        // PreviewExportConsistencyTest + StillImageFrameGridTest) must cover the whole duration — 360
        // frames, last frame inside the last still's half-open interval.
        val plan = TimelineRenderPlan.fromProject(imageProject(clipCount = 3))
        assertEquals(12_000_000L, plan.durationUs)
        assertEquals(12_000_000L, imageProject(clipCount = 3).timeline.durationUs)
    }

    @Test
    fun `text overlay beyond the last still extends the timeline duration`() {
        // Duration parity (, still-image flavour): a text clip that outlives the last still must
        // extend the EXPORT duration, not be truncated.
        val base = imageProject(clipCount = 1)
        val withText = base.copy(
            timeline = base.timeline.copy(
                textTracks = listOf(
                    TextTrack(
                        id = "ttrack-1",
                        clips = listOf(
                            TextClip(
                                id = "tclip-1", trackId = "ttrack-1",
                                sourceInUs = 0L, sourceOutUs = 7_000_000L,
                                timelineStartUs = 2_000_000L, text = "hello",
                            ),
                        ),
                    ),
                ),
            ),
        )
        val plan = TimelineRenderPlan.fromProject(withText)
        // The project timeline (preview semantics) counts the text overlay.
        assertEquals(9_000_000L, withText.timeline.durationUs)
        // The RENDER plan's duration is segment/still/voice-based — the export must NOT stop at 4s
        // while the preview shows 9s: this is the parity gap this assertion documents for (fixed by
        // including text/subtitle/overlay layers in TimelineRenderPlan.durationUs).
        assertEquals(9_000_000L, plan.durationUs)
    }
}
