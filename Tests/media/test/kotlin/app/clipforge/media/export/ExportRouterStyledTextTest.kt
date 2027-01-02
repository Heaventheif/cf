package app.clipforge.media.export

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextStyle
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * text/subtitle PARITY routing: the Transformer burn-in (TimedTextOverlay) renders plain
 * centered text only; anything the preview renders with more than that (RTL shaping,
 * stroke/shadow, alignment, a moved/scaled/rotated/semi-transparent text layer, keyframed
 * text) must be routed to the GL composition backend — the one that draws text through the
 * SAME TextRenderer + RenderScene as the preview.
 */
class ExportRouterStyledTextTest {

    private val caps = null

    private fun projectWithText(vararg clips: TextClip, hidden: Boolean = false): EditorProject {
        val base = TestProjects.sampleProject()
        return base.copy(
            timeline = base.timeline.copy(
                textTracks = listOf(TextTrack(id = "text-1", clips = clips.toList(), hidden = hidden)),
            ),
        )
    }

    private fun clip(style: TextStyle = TextStyle(), transform: Transform = Transform(),
                     text: String = "hello") = TextClip(
        id = "tc-1", trackId = "text-1", sourceInUs = 0L, sourceOutUs = 2_000_000L,
        timelineStartUs = 0L, text = text, style = style, transform = transform,
    )

    @Test
    fun `plain centered text stays on the transformer`() {
        val routing = ExportBackendRouter.route(projectWithText(clip()), caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.TRANSFORMER, routing.backend)
    }

    @Test
    fun `rtl text forces GL and is named`() {
        val routing = ExportBackendRouter.route(
            projectWithText(clip(style = TextStyle(rtl = true))), caps,
        )
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
        assertTrue(routing.forcedBy.any { it.contains("styled/positioned text") })
    }

    @Test
    fun `boxed text forces GL so the box matches the preview`() {
        val routing = ExportBackendRouter.route(
            projectWithText(clip(style = TextStyle(backgroundColorHex = "#99000000"))), caps,
        )
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
    }

    @Test
    fun `stroke text forces GL`() {
        val routing = ExportBackendRouter.route(
            projectWithText(clip(style = TextStyle(strokeColorHex = "#000000", strokeWidthPx = 4f))), caps,
        )
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
    }

    @Test
    fun `stroke color without width stays on transformer`() {
        // Stroke with zero width renders nothing — not a divergence.
        val routing = ExportBackendRouter.route(
            projectWithText(clip(style = TextStyle(strokeColorHex = "#000000", strokeWidthPx = 0f))), caps,
        )
        assertEquals(app.clipforge.media.api.ExportBackendKind.TRANSFORMER, routing.backend)
    }

    @Test
    fun `shadow text forces GL`() {
        val routing = ExportBackendRouter.route(
            projectWithText(clip(style = TextStyle(shadowRadiusPx = 8f))), caps,
        )
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
    }

    @Test
    fun `non-center alignment forces GL`() {
        val routing = ExportBackendRouter.route(
            projectWithText(clip(style = TextStyle(alignment = TextStyle.TextAlignment.START))), caps,
        )
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
    }

    @Test
    fun `moved text layer forces GL`() {
        val routing = ExportBackendRouter.route(
            projectWithText(clip(transform = Transform(positionX = 0.2f, positionY = 0.9f))), caps,
        )
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
    }

    @Test
    fun `semi-transparent text layer forces GL`() {
        val routing = ExportBackendRouter.route(
            projectWithText(clip(transform = Transform(opacity = 0.5f))), caps,
        )
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
    }

    @Test
    fun `scaled rotated text layer forces GL`() {
        val routing = ExportBackendRouter.route(
            projectWithText(clip(transform = Transform(scale = 2f, rotationDegrees = 45f))), caps,
        )
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
    }

    @Test
    fun `keyframed text forces GL`() {
        // Keyframes live on the clip's transform path in the model (TextClip has no own keyframes
        // field — the video-layer keyframe family), so a keyframed TEXT layer cannot exist yet; the
        // guard documents the contract via the VIDEO-clip keyframe route (5d) instead.
        val base = TestProjects.sampleProject()
        val p = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(
                    app.clipforge.core.model.project.VideoTrack(
                        id = "track-1",
                        clips = base.timeline.videoTracks[0].clips.map {
                            it.copy(keyframes = listOf(Keyframe(Keyframe.KeyframeProperty.OPACITY, 0L, 1.0)))
                        },
                    ),
                ),
            ),
        )
        val routing = ExportBackendRouter.route(p, caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
        assertTrue(routing.forcedBy.any { it.contains("animated opacity") })
    }

    @Test
    fun `styled text on subtitle tracks forces GL too`() {
        val base = TestProjects.sampleProject()
        val project = base.copy(
            timeline = base.timeline.copy(
                subtitleTracks = listOf(
                    app.clipforge.core.model.project.SubtitleTrack(
                        id = "subtitle-1",
                        clips = listOf(clip(style = TextStyle(rtl = true))),
                    ),
                ),
            ),
        )
        val routing = ExportBackendRouter.route(project, caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
    }

    @Test
    fun `hidden track or disabled or blank styled text does NOT force GL`() {
        // Hidden track: the GL/preview render nothing for it either.
        val hidden = ExportBackendRouter.route(projectWithText(clip(style = TextStyle(rtl = true)), hidden = true), caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.TRANSFORMER, hidden.backend)

        // Disabled clip: skipped by both backends.
        val disabled = ExportBackendRouter.route(projectWithText(clip(style = TextStyle(rtl = true)).copy(enabled = false)), caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.TRANSFORMER, disabled.backend)

        // Blank text: nothing is rendered anywhere.
        val blank = ExportBackendRouter.route(projectWithText(clip(style = TextStyle(rtl = true), text = "   ")), caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.TRANSFORMER, blank.backend)
    }

    @Test
    fun `hasStyledText is a pure predicate independent of routing`() {
        assertFalse(ExportBackendRouter.hasStyledText(projectWithText(clip())))
        assertTrue(ExportBackendRouter.hasStyledText(projectWithText(clip(style = TextStyle(rtl = true)))))
    }
}
