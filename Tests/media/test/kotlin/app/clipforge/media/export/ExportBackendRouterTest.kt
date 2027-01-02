package app.clipforge.media.export

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.TransitionInstance
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Routing tests: [ExportBackendRouter] decides, BEFORE any encoding, which backend renders the
 * project.
 */
class ExportBackendRouterTest {

    private val caps = null   // routing is model-driven; caps only add warnings

    private fun secondTrackProject(clip: VideoClip): EditorProject {
        val base = TestProjects.sampleProject()
        return base.copy(
            timeline = base.timeline.copy(
                videoTracks = base.timeline.videoTracks + VideoTrack(id = "track-2", clips = listOf(clip)),
            ),
        )
    }

    @Test
    fun `single track simple project routes to transformer`() {
        val routing = ExportBackendRouter.route(TestProjects.sampleProject(), caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.TRANSFORMER, routing.backend)
        assertTrue(routing.forcedBy.isEmpty())
    }

    @Test
    fun `fade transition stays on transformer`() {
        val base = TestProjects.sampleProject()
        val withFade = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(
                    VideoTrack(
                        id = "track-1",
                        clips = listOf(
                            base.timeline.videoTracks[0].clips[0]
                                .copy(transitionOutId = "tr-fade"),
                        ),
                    ),
                ),
            ),
            transitions = listOf(TransitionInstance(id = "tr-fade", typeId = "transition.fade")),
        )
        assertEquals(app.clipforge.media.api.ExportBackendKind.TRANSFORMER, ExportBackendRouter.route(withFade, caps).backend)
    }

    @Test
    fun `second visible track forces gl composition`() {
        val project = secondTrackProject(
            VideoClip(
                id = "clip-2", trackId = "track-2", sourceRef = "src-1",
                sourceInUs = 0L, sourceOutUs = 3_000_000L, timelineStartUs = 0L,
            ),
        )
        val routing = ExportBackendRouter.route(project, caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
        assertTrue(routing.forcedBy.any { it.contains("multiple visible video tracks") })
    }

    @Test
    fun `cross-track overlap forces gl even when one track is empty`() {
        val base = TestProjects.sampleProject()
        // Two tracks but the second is EMPTY: no stacking → Transformer.
        val project = base.copy(
            timeline = base.timeline.copy(
                videoTracks = base.timeline.videoTracks + VideoTrack(id = "track-2"),
            ),
        )
        assertEquals(app.clipforge.media.api.ExportBackendKind.TRANSFORMER, ExportBackendRouter.route(project, caps).backend)
    }

    @Test
    fun `pip overlap forces gl with the reason named`() {
        val project = secondTrackProject(
            VideoClip(
                id = "clip-pip", trackId = "track-2", sourceRef = "src-1",
                sourceInUs = 0L, sourceOutUs = 5_000_000L, timelineStartUs = 2_000_000L,
            ),
        )
        val routing = ExportBackendRouter.route(project, caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
        assertTrue(routing.forcedBy.any { it.contains("picture-in-picture") })
    }

    @Test
    fun `hidden second track does not force gl`() {
        val base = TestProjects.sampleProject()
        val project = base.copy(
            timeline = base.timeline.copy(
                videoTracks = base.timeline.videoTracks +
                    VideoTrack(id = "track-2", hidden = true, clips = listOf(
                        VideoClip(
                            id = "clip-2", trackId = "track-2", sourceRef = "src-1",
                            sourceInUs = 0L, sourceOutUs = 3_000_000L,
                        ),
                    )),
            ),
        )
        assertEquals(app.clipforge.media.api.ExportBackendKind.TRANSFORMER, ExportBackendRouter.route(project, caps).backend)
    }

    @Test
    fun `spatial transitions force gl`() {
        listOf("transition.slide", "transition.zoom", "transition.wipe").forEach { typeId ->
            val base = TestProjects.sampleProject()
            val project = base.copy(
                timeline = base.timeline.copy(
                    videoTracks = listOf(
                        VideoTrack(
                            id = "track-1",
                            clips = listOf(
                                base.timeline.videoTracks[0].clips[0].copy(transitionInId = "tr-x"),
                            ),
                        ),
                    ),
                ),
                transitions = listOf(TransitionInstance(id = "tr-x", typeId = typeId)),
            )
            val routing = ExportBackendRouter.route(project, caps)
            assertEquals("type $typeId", app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
            assertTrue("type $typeId", routing.forcedBy.any { it.contains("spatial transitions") })
        }
    }

    @Test
    fun `chroma blend mask and background-removal extras force gl`() {
        listOf("chromaKey", "blendMode", "mask", "backgroundRemoval").forEach { key ->
            val base = TestProjects.sampleProject()
            val clip = base.timeline.videoTracks[0].clips[0]
                .copy(extras = mapOf(key to buildJsonObject { put("x", 1.0) }))
            val project = base.copy(
                timeline = base.timeline.copy(
                    videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(clip))),
                ),
            )
            val routing = ExportBackendRouter.route(project, caps)
            assertEquals("extra $key", app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
        }
    }

    @Test
    fun `image overlays force gl`() {
        val base = TestProjects.sampleProject()
        val overlay = app.clipforge.core.model.project.OverlayClip(
            id = "ov-1", trackId = "ov-track", sourceRef = "img-1",
            timelineStartUs = 0L, sourceOutUs = 5_000_000L,
        )
        val project = base.copy(
            timeline = base.timeline.copy(
                overlayTracks = listOf(
                    app.clipforge.core.model.project.OverlayTrack(id = "ov-track", clips = listOf(overlay)),
                ),
            ),
        )
        val routing = ExportBackendRouter.route(project, caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
        assertTrue(routing.forcedBy.any { it.contains("image overlay") })
    }

    @Test
    fun `more text overlays than the transformer cap force gl`() {
        val base = TestProjects.sampleProject()
        val n = TransformerExportService.MAX_TEXT_OVERLAYS + 1
        val texts = (0 until n).map { i ->
            app.clipforge.core.model.project.TextClip(
                id = "t-$i", trackId = "text-track",
                timelineStartUs = i * 100_000L, sourceOutUs = 5_000_000L,
                text = "line $i",
            )
        }
        val project = base.copy(
            timeline = base.timeline.copy(
                textTracks = listOf(
                    app.clipforge.core.model.project.TextTrack(id = "text-track", clips = texts),
                ),
            ),
        )
        val routing = ExportBackendRouter.route(project, caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
        assertTrue(routing.forcedBy.any { it.contains("text/subtitle overlays") })
    }

    @Test
    fun `deep layer stacks produce a pre-flight warning but never force`() {
        // 9 simultaneous video tracks = 9 layers > recommended 8: routed to GL
        // anyway (multiple tracks), with the layer-pressure advisory raised.
        val base = TestProjects.sampleProject()
        val tracks = (0 until 9).map { i ->
            VideoTrack(
                id = "track-$i",
                clips = listOf(
                    VideoClip(
                        id = "clip-$i", trackId = "track-$i", sourceRef = "src-1",
                        sourceInUs = 0L, sourceOutUs = 5_000_000L,
                    ),
                ),
            )
        }
        val project = base.copy(timeline = base.timeline.copy(videoTracks = tracks))
        val routing = ExportBackendRouter.route(project, caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
        assertTrue(routing.warnings.any { it.contains("simultaneous layers") })
    }

    @Test
    fun `peakLayerCount samples the timeline`() {
        val base = TestProjects.sampleProject()
        assertEquals(1, ExportBackendRouter.peakLayerCount(base))
        val pip = secondTrackProject(
            VideoClip(
                id = "clip-pip", trackId = "track-2", sourceRef = "src-1",
                sourceInUs = 0L, sourceOutUs = 5_000_000L, timelineStartUs = 2_000_000L,
            ),
        )
        // Peak = 2 (main + PiP during the overlap window).
        assertEquals(2, ExportBackendRouter.peakLayerCount(pip))
    }

    @Test
    fun `animated effect parameters force gl`() {
        val base = TestProjects.sampleProject()
        val fx = app.clipforge.core.model.project.EffectInstance(
            id = "fx-1", typeId = "effect.brightness",
            parameters = mapOf("intensity" to 0.2),
            keyframes = listOf(
                app.clipforge.core.model.project.Keyframe(
                    property = app.clipforge.core.model.project.Keyframe.KeyframeProperty.EFFECT_INTENSITY,
                    timeUs = 0L, value = 0.0,
                ),
            ),
        )
        val clip = base.timeline.videoTracks[0].clips[0].copy(effectIds = listOf("fx-1"))
        val project = base.copy(
            effects = listOf(fx),
            timeline = base.timeline.copy(
                videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(clip))),
            ),
        )
        val routing = ExportBackendRouter.route(project, caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
        assertTrue(routing.forcedBy.any { it.contains("animated effect parameters") })
    }

    @Test
    fun `static effects stay on transformer`() {
        val base = TestProjects.sampleProject()
        val fx = app.clipforge.core.model.project.EffectInstance(
            id = "fx-1", typeId = "effect.brightness",
            parameters = mapOf("intensity" to 0.2),
        )
        val clip = base.timeline.videoTracks[0].clips[0].copy(effectIds = listOf("fx-1"))
        val project = base.copy(
            effects = listOf(fx),
            timeline = base.timeline.copy(
                videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(clip))),
            ),
        )
        assertEquals(app.clipforge.media.api.ExportBackendKind.TRANSFORMER, ExportBackendRouter.route(project, caps).backend)
    }

    // ───────────────────── P2.9: canvas background routing ─────────────────────

    @Test
    fun `a non-black canvas background forces the GL composition backend`() {
        val base = TestProjects.sampleProject()
        val colored = base.copy(
            canvas = base.canvas.copy(backgroundHex = "#1A2B3C"),
        )
        val routing = ExportBackendRouter.route(colored, caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
        assertTrue(routing.forcedBy.any { it.contains("canvas background") })
    }

    @Test
    fun `a translucent black background also forces GL composition`() {
        val base = TestProjects.sampleProject()
        val translucent = base.copy(
            canvas = base.canvas.copy(backgroundHex = "#00000080"),
        )
        val routing = ExportBackendRouter.route(translucent, caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
    }

    @Test
    fun `the default black background keeps transformer routing`() {
        val base = TestProjects.sampleProject()
        org.junit.Assert.assertEquals("#000000", base.canvas.backgroundHex)
        val routing = ExportBackendRouter.route(base, caps)
        assertTrue(routing.forcedBy.none { it.contains("canvas background") })
    }

    @Test
    fun `a malformed background hex is treated as the default`() {
        val base = TestProjects.sampleProject()
        val junk = base.copy(canvas = base.canvas.copy(backgroundHex = "not-a-color"))
        val routing = ExportBackendRouter.route(junk, caps)
        assertTrue(routing.forcedBy.none { it.contains("canvas background") })
    }

    // ───────────────────── effect-ORDER capability routing ─────────────────────

    /** A one-clip project whose clip carries [effects] (all static, enabled). */
    private fun projectWithChain(vararg effects: app.clipforge.core.model.project.EffectInstance): EditorProject {
        val base = TestProjects.sampleProject()
        val clip = base.timeline.videoTracks[0].clips[0].copy(effectIds = effects.map { it.id })
        return base.copy(
            effects = effects.toList(),
            timeline = base.timeline.copy(
                videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(clip))),
            ),
        )
    }

    private fun fx(id: String, typeId: String) =
        app.clipforge.core.model.project.EffectInstance(
            id = id, typeId = typeId, parameters = mapOf("intensity" to 0.5),
        )

    @Test
    fun `an order-sensitive mixed chain forces gl composition`() {
        // [blur, brightness]: the Transformer pipeline applies stock effects BEFORE the
        // custom shader — the user's order is the opposite, so the export would render
        // differently from the preview. The router must fall back to the GL backend.
        val project = projectWithChain(fx("a", "effect.blur"), fx("b", "effect.brightness"))
        val routing = ExportBackendRouter.route(project, caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
        assertTrue(
            routing.forcedBy.any { it.contains("effect order") },
        )
    }

    @Test
    fun `a duplicate contrast chain forces gl composition`() {
        // Two contrast effects: planFor keeps only the LAST — the first silently vanishes
        // on the Transformer path. The GL backend renders both.
        val project = projectWithChain(fx("a", "effect.contrast"), fx("b", "effect.contrast"))
        val routing = ExportBackendRouter.route(project, caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
        assertTrue(routing.forcedBy.any { it.contains("repeated contrast/saturation") })
    }

    @Test
    fun `stock-then-gl chains stay on transformer`() {
        // The canonical order the fixed sequence renders exactly.
        val project = projectWithChain(
            fx("a", "effect.brightness"), fx("b", "effect.contrast"), fx("c", "effect.sharpen"),
        )
        assertEquals(app.clipforge.media.api.ExportBackendKind.TRANSFORMER, ExportBackendRouter.route(project, caps).backend)
    }

    @Test
    fun `an out-of-order chain on a hidden clip does not force gl`() {
        // Hidden tracks/clips never render — their chains are irrelevant to routing.
        val base = projectWithChain(fx("a", "effect.blur"), fx("b", "effect.brightness"))
        val hidden = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(base.timeline.videoTracks[0].copy(hidden = true)),
            ),
        )
        assertEquals(app.clipforge.media.api.ExportBackendKind.TRANSFORMER, ExportBackendRouter.route(hidden, caps).backend)
    }
}
