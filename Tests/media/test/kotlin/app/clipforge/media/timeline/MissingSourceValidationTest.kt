package app.clipforge.media.timeline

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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.timeline.TimelineRenderPlan

/**
 * regression: missing-source validation must cover EVERY source the final composition needs —
 * video segments, still images, image overlays, audio — not only the primary video segments.
 */
class MissingSourceValidationTest {

    private fun project(
        overlayRef: String? = "img-1",
        overlayHidden: Boolean = false,
        withImageSource: Boolean = true,
    ): EditorProject {
        val video = VideoSource(
            id = "v1", uri = "content://v/1", displayName = "v.mp4",
            durationUs = 5_000_000L, width = 1920, height = 1080, fps = 30.0,
        )
        val images = if (withImageSource) {
            listOf(
                ImageSource(
                    id = "img-1", uri = "content://i/1", displayName = "logo.png",
                    width = 200, height = 200,
                ),
            )
        } else emptyList()
        return EditorProject(
            metadata = ProjectMetadata(projectId = "p", name = "p", createdAt = 1L, updatedAt = 1L),
            mediaSources = MediaSources(videos = listOf(video), images = images),
            timeline = Timeline(
                videoTracks = listOf(
                    VideoTrack(
                        id = "t1",
                        clips = listOf(
                            VideoClip(
                                id = "c1", trackId = "t1", sourceRef = "v1",
                                sourceInUs = 0L, sourceOutUs = 5_000_000L, timelineStartUs = 0L,
                            ),
                        ),
                    ),
                ),
                overlayTracks = listOf(
                    OverlayTrack(
                        id = "ot1", hidden = overlayHidden,
                        clips = if (overlayRef != null) {
                            listOf(
                                OverlayClip(
                                    id = "oc1", trackId = "ot1", sourceRef = overlayRef,
                                    sourceInUs = 0L, sourceOutUs = 3_000_000L, timelineStartUs = 0L,
                                ),
                            )
                        } else emptyList(),
                    ),
                ),
            ),
            canvas = Canvas.from(Canvas.AspectRatio.R16_9),
        )
    }

    @Test
    fun `missing image overlay source is reported not silently skipped`() {
        // The overlay references img-1 but no image source exists.
        val plan = TimelineRenderPlan.fromProject(project(withImageSource = false))
        assertTrue(
            "a dangling overlay sourceRef must be reported",
            plan.missingSourceRefs.contains("img-1"),
        )
        // And it must NOT appear as a renderable overlay layer.
        assertFalse(plan.overlays.any { it.clipId == "oc1" })
    }

    @Test
    fun `valid image overlay source is not reported and occupies the timeline`() {
        val plan = TimelineRenderPlan.fromProject(project())
        assertTrue(plan.missingSourceRefs.isEmpty())
        assertTrue(plan.overlays.any { it.clipId == "oc1" && it.kind == TimelineRenderPlan.OverlayKind.IMAGE_OVERLAY })
    }

    @Test
    fun `hidden overlay track is excluded from validation`() {
        // Intentional hidden-track behaviour: excluded from rendering AND from missing-source
        // reporting (no false failures for content the user deliberately hid).
        val plan = TimelineRenderPlan.fromProject(
            project(overlayHidden = true, withImageSource = false),
        )
        assertTrue(plan.missingSourceRefs.isEmpty())
        assertTrue(plan.overlays.isEmpty())
    }

    @Test
    fun `missing still image source is reported`() {
        // A video-track clip whose sourceRef is an image id that does NOT exist anywhere: reported ('s
        // still-image flavour).
        val base = project()
        val dangling = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(
                    VideoTrack(
                        id = "t1",
                        clips = listOf(
                            VideoClip(
                                id = "c2", trackId = "t1", sourceRef = "img-gone",
                                sourceInUs = 0L, sourceOutUs = 2_000_000L, timelineStartUs = 5_000_000L,
                            ),
                        ),
                    ),
                ),
            ),
        )
        val plan = TimelineRenderPlan.fromProject(dangling)
        assertTrue(plan.missingSourceRefs.contains("img-gone"))
    }

    @Test
    fun `missing video source is still reported`() {
        val base = project()
        val dangling = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(
                    VideoTrack(
                        id = "t1",
                        clips = listOf(
                            VideoClip(
                                id = "c3", trackId = "t1", sourceRef = "v-gone",
                                sourceInUs = 0L, sourceOutUs = 2_000_000L, timelineStartUs = 5_000_000L,
                            ),
                        ),
                    ),
                ),
            ),
        )
        val plan = TimelineRenderPlan.fromProject(dangling)
        assertTrue(plan.missingSourceRefs.contains("v-gone"))
    }

    @Test
    fun `missing audio source is still reported`() {
        val base = project()
        val withAudio = base.copy(
            timeline = base.timeline.copy(
                audioTracks = listOf(
                    app.clipforge.core.model.project.AudioTrack(
                        id = "at1",
                        clips = listOf(
                            app.clipforge.core.model.project.AudioClip(
                                id = "ac1", trackId = "at1", sourceRef = "a-gone",
                                sourceInUs = 0L, sourceOutUs = 2_000_000L, timelineStartUs = 0L,
                            ),
                        ),
                    ),
                ),
            ),
        )
        val plan = TimelineRenderPlan.fromProject(withAudio)
        assertTrue(plan.missingSourceRefs.contains("a-gone"))
    }

    @Test
    fun `text clips with null sourceRef are not reported as missing`() {
        // Pure text overlays carry sourceRef = null by design — that is not
        // a missing source.
        val base = project()
        val withText = base.copy(
            timeline = base.timeline.copy(
                textTracks = listOf(
                    TextTrack(
                        id = "tt1",
                        clips = listOf(
                            TextClip(
                                id = "tc1", trackId = "tt1", sourceRef = null,
                                text = "caption", sourceInUs = 0L, sourceOutUs = 2_000_000L,
                                timelineStartUs = 0L,
                            ),
                        ),
                    ),
                ),
            ),
        )
        val plan = TimelineRenderPlan.fromProject(withText)
        assertTrue(plan.missingSourceRefs.isEmpty())
        assertTrue(plan.overlays.any { it.kind == TimelineRenderPlan.OverlayKind.TEXT })
    }
}
