package app.clipforge.feature.editor

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TransformProjectionTest: the PURE projection behind UiState.selectedTransformUi — selection
 * change, seek across a keyframe, no selection => null.
 */
class TransformProjectionTest {

    private fun project(vararg clips: VideoClip): EditorProject {
        val empty = EditorProject(metadata = ProjectMetadata(projectId = "p0", name = "n", createdAt = 1L, updatedAt = 1L))
        return empty.copy(
            metadata = ProjectMetadata(projectId = "p1", name = "n", createdAt = 1L, updatedAt = 1L),
            mediaSources = empty.mediaSources.copy(
                videos = listOf(
                    VideoSource(
                        id = "v1", uri = "content://v1", displayName = "v", durationUs = 10_000_000L,
                        width = 1920, height = 1080, fps = 30.0,
                    ),
                    VideoSource(
                        id = "v2", uri = "content://v2", displayName = "v", durationUs = 10_000_000L,
                        width = 1080, height = 1920, fps = 30.0, rotationDegrees = 90,
                    ),
                    VideoSource(
                        id = "v3", uri = "content://v3", displayName = "v", durationUs = 10_000_000L,
                        width = 1080, height = 1920, fps = 30.0,
                    ),
                ),
            ),
            timeline = empty.timeline.copy(videoTracks = listOf(VideoTrack(id = "t1", clips = clips.toList()))),
        )
    }

    private fun clip(id: String, keyframes: List<Keyframe> = emptyList()) = VideoClip(
        id = id, trackId = "t1", sourceRef = "v1",
        sourceInUs = 0L, sourceOutUs = 4_000_000L, timelineStartUs = 0L,
        keyframes = keyframes,
    )

    // no selection / bad selection

    @Test
    fun `no selection yields null`() {
        val project = project(clip("c1"))
        assertNull(transformUiFor(project, null, 0L))
    }

    @Test
    fun `missing or unknown clip id yields null`() {
        val project = project(clip("c1"))
        assertNull(transformUiFor(project, "does-not-exist", 0L))
        assertNull(transformUiFor(null, "c1", 0L))
    }

    // selection change

    @Test
    fun `selection change projects the other clip's transform`() {
        val a = clip("a").copy(transform = app.clipforge.core.model.project.Transform(positionX = 0.2f, positionY = 0.3f))
        val b = clip("b").copy(sourceRef = "v2", transform = app.clipforge.core.model.project.Transform(positionX = 0.8f, positionY = 0.7f))
        val project = project(a, b)
        val uiA = transformUiFor(project, "a", 0L)!!
        val uiB = transformUiFor(project, "b", 0L)!!
        assertEquals(0.2f, uiA.positionX, 1e-5f)
        assertEquals(0.3f, uiA.positionY, 1e-5f)
        assertEquals(0.8f, uiB.positionX, 1e-5f)
        // v2 is a 90°-rotated portrait source: aspect is height/width.
        assertEquals(1920f / 1080f, uiB.sourceAspect, 1e-4f)
        assertEquals(1920f / 1080f, uiA.sourceAspect, 1e-4f)
    }

    @Test
    fun `an unrotated portrait source keeps its portrait aspect`() {
        // v1 (landscape) and v2 (portrait, rotated 90°) both report 16:9, so they cannot tell
        // the rotated branch from the plain one. This portrait, unrotated source can: the
        // aspect is the DISPLAYED width/height, so 9:16 here.
        val project = project(clip("p1").copy(sourceRef = "v3"))
        assertEquals(1080f / 1920f, transformUiFor(project, "p1", 0L)!!.sourceAspect, 1e-4f)
    }

    // seek across a keyframe

    @Test
    fun `seek across a keyframe re-samples the transform`() {
        val kfs = listOf(
            Keyframe(Keyframe.KeyframeProperty.SCALE, 0L, 0.5),
            Keyframe(Keyframe.KeyframeProperty.SCALE, 2_000_000L, 1.5),
            Keyframe(Keyframe.KeyframeProperty.POSITION_Y, 0L, 0.5),
            Keyframe(Keyframe.KeyframeProperty.POSITION_Y, 2_000_000L, 0.1),
        )
        val project = project(clip("c1").copy(keyframes = kfs))
        val at0 = transformUiFor(project, "c1", 0L)!!
        val atMid = transformUiFor(project, "c1", 1_000_000L)!!
        val atEnd = transformUiFor(project, "c1", 2_000_000L)!!
        assertEquals(0.5f, at0.scale, 1e-4f)
        assertEquals(1.0f, atMid.scale, 1e-4f)
        assertEquals(1.5f, atEnd.scale, 1e-4f)
        // PositionY is TOP-DOWN (RenderScene convention): keyframe value 0.1 → 0.1.
        assertEquals(0.5f, at0.positionY, 1e-4f)
        assertEquals(0.1f, atEnd.positionY, 1e-4f)
        // Beyond the clip's extent the sample clamps to the last keyframe.
        val pastEnd = transformUiFor(project, "c1", 9_999_999L)!!
        assertEquals(1.5f, pastEnd.scale, 1e-4f)
    }

    @Test
    fun `non-keyframed clip projects its static transform at any position`() {
        val project = project(clip("c1").copy(
            transform = app.clipforge.core.model.project.Transform(positionX = 0.4f, positionY = 0.6f, scale = 0.7f),
        ))
        for (pos in listOf(0L, 1_000_000L, 3_999_999L)) {
            val ui = transformUiFor(project, "c1", pos)!!
            assertEquals(0.4f, ui.positionX, 1e-5f)
            assertEquals(0.6f, ui.positionY, 1e-5f)
            assertEquals(0.7f, ui.scale, 1e-5f)
        }
    }

    // equality helper (playback tick compare-then-write)

    @Test
    fun `transformUiEquals compares content by value`() {
        val a = transformUiFor(project(clip("c1")), "c1", 0L)!!
        val b = transformUiFor(project(clip("c1")), "c1", 0L)!!
        assertTrue(transformUiEquals(a, b))
        val c = a.copy(scale = a.scale + 0.1f)
        assertTrue(!transformUiEquals(a, c))
        // contentRect arrays compare by CONTENT, not reference.
        val r = floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f)
        val x = a.copy(contentRect = r)
        val y = a.copy(contentRect = floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f))
        assertTrue(transformUiEquals(x, y))
        assertTrue(!transformUiEquals(x, a))
        assertTrue(transformUiEquals(null, null))
        assertTrue(!transformUiEquals(a, null))
    }

    // disabled clips have no handles

    @Test
    fun `disabled clip yields null`() {
        val project = project(clip("c1").copy(enabled = false))
        assertNull(transformUiFor(project, "c1", 0L))
    }

    // ───────────────────── P2.8: still-image clips report their real aspect ─────────────────────

    @Test
    fun `still-image clip reports the IMAGE source aspect not the video fallback`() {
        // A still-image VideoClip's sourceRef lives in images — the old lookup searched only
        // videos, fell through, and reported aspect 1f (wrongly-proportioned PiP handles).
        val base = project(clip("still1").copy(sourceRef = "img-1"))
        val withImage = base.copy(
            mediaSources = base.mediaSources.copy(
                images = listOf(
                    app.clipforge.core.model.project.ImageSource(
                        id = "img-1", uri = "content://img/1", displayName = "portrait.png",
                        width = 1080, height = 1920,
                    ),
                ),
            ),
        )
        val ui = transformUiFor(withImage, "still1", 0L)!!
        assertEquals(1080f / 1920f, ui.sourceAspect, 1e-4f)
    }

    @Test
    fun `still-image clip keeps the video aspect when the sourceRef is a video after all`() {
        val project = project(clip("c1"))
        val ui = transformUiFor(project, "c1", 0L)!!
        assertEquals(1920f / 1080f, ui.sourceAspect, 1e-4f)
    }
}
