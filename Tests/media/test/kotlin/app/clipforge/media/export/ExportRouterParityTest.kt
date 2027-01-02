package app.clipforge.media.export

import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.export.ExportSettings

/**
 * Preview/export parity routing (audit findings): animated opacity and FILL/CROP fit modes are
 * NOT renderable by the Transformer path — the router must force GL for both; STATIC opacity
 * stays on Transformer (rendered there via AlphaScale); HEVC requests route to GL (the only
 * backend that configures the encoder mime).
 */
class ExportRouterParityTest {

    private val caps = null

    private fun projectWithClip(transform: Transform, keyframes: List<Keyframe>? = null): EditorProject {
        val base = TestProjects.sampleProject()
        return base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(
                    VideoTrack(
                        id = "track-1",
                        clips = listOf(
                            base.timeline.videoTracks[0].clips[0]
                                .copy(transform = transform, keyframes = keyframes),
                        ),
                    ),
                ),
            ),
        )
    }

    @Test
    fun `animated opacity keyframes force GL`() {
        val p = projectWithClip(
            Transform(),
            listOf(Keyframe(Keyframe.KeyframeProperty.OPACITY, 0L, 1.0)),
        )
        val routing = ExportBackendRouter.route(p, caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
        assertTrue(routing.forcedBy.any { it.contains("animated opacity") })
    }

    @Test
    fun `static opacity stays on transformer`() {
        // AlphaScale renders static opacity in the Transformer path now.
        val p = projectWithClip(Transform(opacity = 0.4f))
        val routing = ExportBackendRouter.route(p, caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.TRANSFORMER, routing.backend)
        assertFalse(routing.forcedBy.any { it.contains("opacity") })
    }

    @Test
    fun `fill fit mode forces GL`() {
        val p = projectWithClip(Transform(fitMode = Transform.FitMode.FILL))
        val routing = ExportBackendRouter.route(p, caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
        assertTrue(routing.forcedBy.any { it.contains("fill/crop") })
    }

    @Test
    fun `crop fit mode forces GL`() {
        val p = projectWithClip(Transform(fitMode = Transform.FitMode.CROP))
        val routing = ExportBackendRouter.route(p, caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
    }

    @Test
    fun `hevc request routes to GL`() {
        val routing = ExportBackendRouter.route(
            TestProjects.sampleProject(), caps,
            ExportSettings(codec = ExportSettings.VideoCodec.H265),
        )
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
        assertTrue(routing.forcedBy.any { it.contains("H.265") })
    }
}

/** Codec / audio-only settings and the honest size estimate. */
class ExportSettingsExtensionTest {

    @Test
    fun `parse reads codec and audio format`() {
        val s = ExportSettings.parse("1440p", "50", "Maximum", "H.265", "WAV")
        assertEquals(1440, s.shortSidePx)
        assertEquals(50, s.fps)
        assertEquals(ExportSettings.Quality.MAXIMUM, s.quality)
        assertEquals(ExportSettings.VideoCodec.H265, s.codec)
        assertTrue(s.audioOnly)
    }

    @Test
    fun `parse falls back on unknown values`() {
        val s = ExportSettings.parse("nope", "abc", "x", "AV1", "FLAC")
        assertEquals(ExportSettings.DEFAULT_SHORT_SIDE, s.shortSidePx)
        assertEquals(30, s.fps)
        assertEquals(ExportSettings.VideoCodec.H264, s.codec)
        assertFalse(s.audioOnly)
    }

    @Test
    fun `estimated size for video is bitrate times duration plus audio`() {
        // 1920x1080, 30fps, HIGH (0.1 bpp) → bitrate = 6.22 Mbps.
        val s = ExportSettings(shortSidePx = 1080, fps = 30, quality = ExportSettings.Quality.HIGH)
        val bytes = s.estimatedSizeBytes(1920, 1080, 10_000_000L)
        val (w, h) = s.outputSize(1920, 1080)
        val expected = (s.videoBitrate(w, h) / 8.0 * 10.0 + 128_000 / 8.0 * 10.0).toLong()
        assertEquals(expected, bytes)
        // Roughly 8 MB for 10 s of 1080p30 HIGH.
        assertTrue("estimate $bytes", bytes in 7_000_000L..9_000_000L)
    }

    @Test
    fun `estimated size for audio-only is wav size`() {
        val s = ExportSettings(audioOnly = true)
        // 10 s of the one app rate (48 kHz) stereo 16-bit = 1,920,000 bytes.
        assertEquals(1_920_000L, s.estimatedSizeBytes(1920, 1080, 10_000_000L))
    }

    @Test
    fun `supported short sides include 4K`() {
        assertTrue(ExportSettings.SUPPORTED_SHORT_SIDES.containsAll(listOf(480, 720, 1080, 1440, 2160)))
    }

    // ───────────────────── LUT / multi-pass blur parity (2027-01-02 review) ─────────────────────

    private fun projectWithEffect(vararg effects: EffectInstance): EditorProject {
        val base = TestProjects.sampleProject()
        val clip = base.timeline.videoTracks[0].clips[0].copy(effectIds = effects.map { it.id })
        return base.copy(
            effects = effects.toList(),
            timeline = base.timeline.copy(
                videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(clip))),
            ),
        )
    }

    @Test
    fun `an active LUT or blur takes the GL composition backend`() {
        for (type in listOf("effect.lut", "effect.blur")) {
            val project = projectWithEffect(EffectInstance(id = "fx-1", typeId = type, parameters = mapOf("intensity" to 0.5)))
            val routing = ExportBackendRouter.route(project, null)
            assertEquals(type, app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
            assertTrue(type, routing.forcedBy.any { it.contains("LUT / multi-pass blur") })
        }
    }

    @Test
    fun `a disabled LUT does not change the routing`() {
        val project = projectWithEffect(EffectInstance(id = "fx-1", typeId = "effect.lut", enabled = false))
        assertEquals(app.clipforge.media.api.ExportBackendKind.TRANSFORMER, ExportBackendRouter.route(project, null).backend)
    }

    @Test
    fun `a stock effect still routes to the Transformer`() {
        val project = projectWithEffect(EffectInstance(id = "fx-1", typeId = "effect.brightness", parameters = mapOf("intensity" to 0.2)))
        assertEquals(app.clipforge.media.api.ExportBackendKind.TRANSFORMER, ExportBackendRouter.route(project, null).backend)
    }
}
