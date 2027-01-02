package app.clipforge.media.rendering

import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.animation.KeyframeEvaluator
import app.clipforge.core.model.rendering.BlendModes

/**
 * RenderScene tests (P4 §4.1): the unified scene description shared by preview and export.
 * Verifies z-order, keyframe sampling, and fit rects.
 */
class RenderSceneTest {

    @Test
    fun `buildAt resolves layers back-to-front by z`() {
        val project = TestProjects.sampleProject()
        val layers = RenderScene.buildAt(project, 0L)
        assertTrue(layers.isNotEmpty())
        // z is non-decreasing in the emitted order (CompositionEngine sorts).
        assertTrue(layers.zipWithNext().all { (a, b) -> a.z <= b.z })
    }

    @Test
    fun `hidden track contributes no layer`() {
        val project = TestProjects.sampleProject().let { p ->
            p.copy(timeline = p.timeline.copy(
                videoTracks = p.timeline.videoTracks.map { it.copy(hidden = true) }
            ))
        }
        assertTrue(RenderScene.buildAt(project, 0L).isEmpty())
    }

    @Test
    fun `keyframed opacity is sampled at the layer-local time`() {
        // 0% → 100% opacity across the first 1s of the clip.
        val kf = listOf(
            Keyframe(Keyframe.KeyframeProperty.OPACITY, 0L, 0.0),
            Keyframe(Keyframe.KeyframeProperty.OPACITY, 1_000_000L, 1.0),
        )
        val clip = TestProjects.sampleProject().timeline.videoTracks[0].clips[0]
            .copy(keyframes = kf)
        val project = TestProjects.sampleProject().let { p ->
            p.copy(timeline = p.timeline.copy(
                videoTracks = listOf(p.timeline.videoTracks[0].copy(clips = listOf(clip)))
            ))
        }
        val mid = RenderScene.buildAt(project, 500_000L)
        assertEquals(0.5, mid[0].transform.opacity, 1e-6)
        val end = RenderScene.buildAt(project, 1_200_000L)
        assertEquals(1.0, end[0].transform.opacity, 1e-6)
    }

    // fitRect: FIT letterboxes a 16:9 source on 16:9 canvas exactly

    @Test
    fun `fitRect FIT fills the canvas when aspects match`() {
        val layer = baseLayer()
        val rect = RenderScene.fitRect(
            layer, identity(), Transform.FitMode.FIT, aspect = 16.0 / 9.0,
        )
        assertEquals(0f, rect.left, 1e-4f)
        assertEquals(0f, rect.top, 1e-4f)
        assertEquals(1f, rect.right, 1e-4f)
        assertEquals(1f, rect.bottom, 1e-4f)
    }

    @Test
    fun `fitRect FIT letterboxes a tall source`() {
        val layer = baseLayer()
        // 9:16 source on a 16:9 canvas, FIT: height fills (1080), width is
        // 1080·(9/16)/1920 = 0.3164 of the canvas, centered.
        val rect = RenderScene.fitRect(
            layer, identity(), Transform.FitMode.FIT, aspect = 9.0 / 16.0,
        )
        assertEquals(1f, rect.height, 1e-4f)
        assertEquals(0.31640625f, rect.width, 1e-3f)
        assertEquals(0.5f - 0.31640625f / 2f, rect.left, 1e-3f)
    }

    @Test
    fun `fitRect FILL covers the canvas and crops the excess`() {
        val layer = baseLayer()
        val rect = RenderScene.fitRect(
            layer, identity(), Transform.FitMode.FILL, aspect = 9.0 / 16.0,
        )
        // 9:16 source on 16:9 canvas, FILL: width fills exactly (1.0)…
        assertEquals(1f, rect.width, 1e-4f)
        // …height overflows the canvas (≥ 1) and is centered.
        assertTrue(rect.height >= 1f - 1e-4f)
    }

    @Test
    fun `fitRect applies sampled scale and position`() {
        val layer = baseLayer()
        val sampled = app.clipforge.core.model.animation.KeyframeEvaluator.TransformSample(
            positionX = 0.25, positionY = 0.75, scale = 0.5,
            rotationDegrees = 0.0, opacity = 1.0,
        )
        val rect = RenderScene.fitRect(
            layer, sampled, Transform.FitMode.FIT, aspect = 16.0 / 9.0,
        )
        assertEquals(0.5f, rect.width, 1e-4f)   // 1.0 * 0.5
        // Centered at x=0.25: 0.25 ± 0.25.
        assertEquals(0f, rect.left, 1e-4f)
        assertEquals(0.5f, rect.right, 1e-4f)
        // Centered at y=0.75: 0.75 ± 0.25.
        assertEquals(0.5f, rect.top, 1e-4f)
        assertEquals(1f, rect.bottom, 1e-4f)
    }

    // transitions + effects reach the scene (P4-3)

    @Test
    fun `transitionIn fades the incoming clip near its start boundary`() {
        val base = TestProjects.sampleProject()
        val t = app.clipforge.core.model.project.TransitionInstance(
            id = "t1", typeId = "transition.fade", durationUs = 1_000_000L,
        )
        val clip = base.timeline.videoTracks[0].clips[0].copy(transitionInId = "t1")
        val project = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(base.timeline.videoTracks[0].copy(clips = listOf(clip))),
            ),
            transitions = listOf(t),
        )
        // Incoming fade is constrained to the clip's active interval [0, 1s).
        val atStart = RenderScene.buildAt(project, 0L)[0].transition
        val halfway = RenderScene.buildAt(project, 500_000L)[0].transition
        val almostDone = RenderScene.buildAt(project, 999_999L)[0].transition
        val done = RenderScene.buildAt(project, 1_000_000L)[0].transition
        val late = RenderScene.buildAt(project, 2_000_000L)[0].transition
        assertEquals(0.0, atStart!!.visibility, 1e-6)
        assertEquals(0.5, halfway!!.visibility, 1e-6)
        assertEquals(0.999999, almostDone!!.visibility, 1e-6)
        assertEquals(null, done) // completed at the half-open window end
        assertEquals(null, late)
    }

    @Test
    fun `slide transition offsets the rect and zoom scales it`() {
        val base = TestProjects.sampleProject()
        val t = app.clipforge.core.model.project.TransitionInstance(
            id = "t1", typeId = "transition.slide", durationUs = 1_000_000L,
        )
        val clip = base.timeline.videoTracks[0].clips[0].copy(transitionInId = "t1")
        val project = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(base.timeline.videoTracks[0].copy(clips = listOf(clip))),
            ),
            transitions = listOf(t),
        )
        val state = RenderScene.buildAt(project, 0L)[0].transition!!
        assertEquals(1.0, state.visibility, 1e-6)       // slide does not fade
        assertEquals(1.0, state.spatialOffsetX, 1e-6) // begins fully off-screen
        val slideMid = RenderScene.buildAt(project, 500_000L)[0].transition!!
        assertEquals(0.5, slideMid.spatialOffsetX, 1e-6)

        val zoomT = app.clipforge.core.model.project.TransitionInstance(
            id = "t2", typeId = "transition.zoom", durationUs = 1_000_000L,
        )
        val clip2 = base.timeline.videoTracks[0].clips[0].copy(transitionInId = "t2")
        val project2 = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(base.timeline.videoTracks[0].copy(clips = listOf(clip2))),
            ),
            transitions = listOf(zoomT),
        )
        val zoomState = RenderScene.buildAt(project2, 0L)[0].transition!!
        assertEquals(1.0, zoomState.scale, 1e-6)
        val zoomMid = RenderScene.buildAt(project2, 500_000L)[0].transition!!
        // At the clip-local midpoint progress is 0.5 and zoom peaks at 1.2.
        assertEquals(1.2, zoomMid.scale, 1e-6)
    }

    @Test
    fun `clip effect chain is carried into the layer`() {
        val base = TestProjects.sampleProject()
        val e = app.clipforge.core.model.project.EffectInstance(
            id = "e1", typeId = "effect.brightness",
            parameters = mapOf("intensity" to 0.4),
        )
        val clip = base.timeline.videoTracks[0].clips[0].copy(effectIds = listOf("e1"))
        val project = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(base.timeline.videoTracks[0].copy(clips = listOf(clip))),
            ),
            effects = listOf(e),
        )
        val layer = RenderScene.buildAt(project, 0L)[0]
        assertEquals(listOf("e1"), layer.effects.map { it.id })
        assertEquals(0.4, layer.effects[0].parameters["intensity"]!!, 1e-9)
    }

    @Test
    fun `chromaKey settings in clip extras reach the layer`() {
        val base = TestProjects.sampleProject()
        val ck = kotlinx.serialization.json.buildJsonObject {
            put("keyR", kotlinx.serialization.json.JsonPrimitive(0.1f))
            put("keyG", kotlinx.serialization.json.JsonPrimitive(0.9f))
            put("keyB", kotlinx.serialization.json.JsonPrimitive(0.2f))
            put("tolerance", kotlinx.serialization.json.JsonPrimitive(0.28))
            put("softness", kotlinx.serialization.json.JsonPrimitive(0.2))
            put("spillSuppression", kotlinx.serialization.json.JsonPrimitive(0.7))
        }
        val clip = base.timeline.videoTracks[0].clips[0]
            .copy(extras = mapOf("chromaKey" to ck))
        val project = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(base.timeline.videoTracks[0].copy(clips = listOf(clip))),
            ),
        )
        val layer = RenderScene.buildAt(project, 0L)[0]
        val settings = layer.chromaKey
        assertEquals(0.1f, settings!!.keyR, 1e-6f)
        assertEquals(0.9f, settings.keyG, 1e-6f)
        assertEquals(0.2f, settings.keyB, 1e-6f)
        assertEquals(0.28, settings.tolerance, 1e-9)
        assertEquals(0.2, settings.softness, 1e-9)
        assertEquals(0.7, settings.spillSuppression, 1e-9)
    }

    @Test
    fun `no chromaKey in extras means no keying`() {
        val project = TestProjects.sampleProject()
        val layer = RenderScene.buildAt(project, 0L)[0]
        assertEquals(null, layer.chromaKey)
    }

    private fun identity() = app.clipforge.core.model.animation.KeyframeEvaluator.TransformSample(
        positionX = 0.5, positionY = 0.5, scale = 1.0,
        rotationDegrees = 0.0, opacity = 1.0,
    )

    // P5 "Clip state": a disabled clip must be skipped by the scene builder
    // (preview AND export render from RenderScene) — same rule as a hidden track.
    @Test
    fun `disabled clip produces no layer`() {
        val base = TestProjects.sampleProject()
        val enabled = base.copy(
            timeline = base.timeline.copy(
                videoTracks = base.timeline.videoTracks.map { t ->
                    t.copy(clips = t.clips.map { it.copy(enabled = true) })
                },
            ),
        )
        val disabled = base.copy(
            timeline = base.timeline.copy(
                videoTracks = base.timeline.videoTracks.map { t ->
                    t.copy(clips = t.clips.map { it.copy(enabled = false) })
                },
            ),
        )
        assertEquals(1, CompositionEngine.layersAt(enabled, 0L).size)
        assertEquals(0, CompositionEngine.layersAt(disabled, 0L).size)
    }

    private fun baseLayer(): CompositionEngine.Layer {
        val clip = TestProjects.sampleProject().timeline.videoTracks[0].clips[0]
        return CompositionEngine.Layer(
            clipId = clip.id,
            kind = CompositionEngine.Layer.Kind.VIDEO,
            z = 0,
            timelineStartUs = 0L,
            durationUs = clip.durationOnTimelineUs,
            transform = clip.transform,
        )
    }

    // Overlay clips must carry effects/blend/mask/chroma exactly like video clips.

    @Test
    fun `overlay clip carries its effect chain blend mode and chroma key`() {
        val base = TestProjects.sampleProject()
        val overlay = app.clipforge.core.model.project.OverlayClip(
            id = "ov1",
            trackId = "t-overlay",
            sourceRef = "img1",
            timelineStartUs = 0L,
            sourceOutUs = 5_000_000L,
            effectIds = listOf("e-ov"),
            extras = mapOf(
                "blendMode" to kotlinx.serialization.json.JsonPrimitive("MULTIPLY"),
                "chromaKey" to kotlinx.serialization.json.buildJsonObject {
                    put("keyR", kotlinx.serialization.json.JsonPrimitive(0.1f))
                    put("keyG", kotlinx.serialization.json.JsonPrimitive(0.9f))
                    put("keyB", kotlinx.serialization.json.JsonPrimitive(0.2f))
                    put("tolerance", kotlinx.serialization.json.JsonPrimitive(0.3))
                },
            ),
        )
        val project = base.copy(
            timeline = base.timeline.copy(
                overlayTracks = listOf(
                    app.clipforge.core.model.project.OverlayTrack(
                        id = "t-overlay", clips = listOf(overlay),
                    ),
                ),
            ),
            effects = listOf(
                app.clipforge.core.model.project.EffectInstance(
                    id = "e-ov", typeId = "effect.blur",
                    parameters = mapOf("intensity" to 0.6),
                ),
            ),
            mediaSources = base.mediaSources.copy(
                images = listOf(
                    app.clipforge.core.model.project.ImageSource(
                        id = "img1", uri = "content://img1", displayName = "logo",
                        width = 512, height = 512,
                    ),
                ),
            ),
        )
        val layer = RenderScene.buildAt(project, 0L).first { it.clipId == "ov1" }
        // The effect chain is resolved from the OVERLAY clip's effectIds.
        assertEquals(listOf("e-ov"), layer.effects.map { it.id })
        assertEquals("effect.blur", layer.effects[0].typeId)
        // Blend mode + chroma key travel with the overlay layer too.
        assertEquals(BlendModes.BlendMode.MULTIPLY, layer.blend)
        assertEquals(0.9f, layer.chromaKey!!.keyG, 1e-6f)
    }

    // ───────────────────── P2.9: FitMode.CROP + canvas backgroundHex ─────────────────────

    @Test
    fun `fitRect CROP covers the canvas but the rect never overflows`() {
        val layer = baseLayer()
        // 9:16 source on a 16:9 canvas, CROP: the FILL solve is w=1, h=16/9 (overflow) —
        // CROP clamps the overflowing side INSIDE: w=1, h=1 (the source window is cropped
        // to the canvas aspect instead — see the buildAt test below).
        val rect = RenderScene.fitRect(
            layer, identity(), Transform.FitMode.CROP, aspect = 9.0 / 16.0,
        )
        assertEquals(1f, rect.width, 1e-4f)
        assertEquals(1f, rect.height, 1e-4f)
    }

    @Test
    fun `fitRect CROP on matching aspects covers the canvas exactly`() {
        val layer = baseLayer()
        val rect = RenderScene.fitRect(
            layer, identity(), Transform.FitMode.CROP, aspect = 16.0 / 9.0,
        )
        assertEquals(0f, rect.left, 1e-4f)
        assertEquals(1f, rect.right, 1e-4f)
        assertEquals(1f, rect.height, 1e-4f)
    }

    @Test
    fun `cropWindowFor center-crops a wider source's sides`() {
        // 16:9 source → 1:1 target: keep the middle square (0.21875..0.78125 wide).
        val w = RenderScene.cropWindowFor(16.0 / 9.0, 1.0)
        assertEquals(0f, w.top, 1e-5f)
        assertEquals(1f, w.bottom, 1e-5f)
        assertEquals(((1 - 9.0 / 16.0) / 2).toFloat(), w.left, 1e-4f)
        assertEquals((1f - (1 - 9.0 / 16.0) / 2).toFloat(), w.right, 1e-4f)
    }

    @Test
    fun `cropWindowFor center-crops a taller source's top and bottom`() {
        // 9:16 source → 16:9 target: keep the middle band. keep = (9/16)/(16/9) = 81/256,
        // vertical margins = (1 - 81/256)/2 ≈ 0.3418 each.
        val w = RenderScene.cropWindowFor(9.0 / 16.0, 16.0 / 9.0)
        assertEquals(0f, w.left, 1e-5f)
        assertEquals(1f, w.right, 1e-5f)
        assertEquals(0.341796875f, w.top, 1e-4f)
        assertEquals(0.658203125f, w.bottom, 1e-4f)
    }

    @Test
    fun `cropWindowFor returns the full window when aspects already match`() {
        val w = RenderScene.cropWindowFor(16.0 / 9.0, 16.0 / 9.0)
        assertEquals(0f, w.left, 1e-5f)
        assertEquals(1f, w.right, 1e-5f)
        assertEquals(0f, w.top, 1e-5f)
        assertEquals(1f, w.bottom, 1e-5f)
    }

    @Test
    fun `buildAt CROP layers carry the cropped source window`() {
        val base = TestProjects.sampleProject()
        // A 9:16 source on the 16:9 canvas with CROP: rect = FIT solution (h=1, w≈0.316),
        // rendered aspect ≈ 0.316·(16/9)… the source window is cropped to that rendered
        // aspect: source 0.5625 → target 0.5625·(0.316·16/9) → window keeps the middle band.
        val project = base.copy(
            mediaSources = base.mediaSources.copy(
                videos = listOf(
                    base.mediaSources.videos.first().copy(
                        width = 1080, height = 1920,   // 9:16 portrait source
                    ),
                ),
            ),
            timeline = base.timeline.copy(
                videoTracks = base.timeline.videoTracks.map { t ->
                    t.copy(clips = t.clips.map { c ->
                        c.copy(transform = c.transform.copy(fitMode = Transform.FitMode.CROP))
                    })
                },
            ),
        )
        val layer = RenderScene.buildAt(project, 0L).first()
        // The RECT is the FIT-inside solution (no overflow): height fills, width letterboxed.
        assertEquals(1f, layer.rect.height, 1e-4f)
        // The SOURCE window is CROPPED (a strict sub-window of 0..1 in the cropped axis).
        assertTrue(layer.cropTop > 0f)
        assertTrue(layer.cropBottom < 1f)
        assertEquals(0f, layer.cropLeft, 1e-5f)
        assertEquals(1f, layer.cropRight, 1e-5f)
    }

    @Test
    fun `buildAt FIT and FILL layers keep the FULL source window`() {
        val base = TestProjects.sampleProject()
        val project = base.copy(
            timeline = base.timeline.copy(
                videoTracks = base.timeline.videoTracks.map { t ->
                    t.copy(clips = t.clips.map { c ->
                        c.copy(transform = c.transform.copy(fitMode = Transform.FitMode.FILL))
                    })
                },
            ),
        )
        val layer = RenderScene.buildAt(project, 0L).first()
        assertEquals(0f, layer.cropLeft, 1e-5f)
        assertEquals(1f, layer.cropRight, 1e-5f)
        assertEquals(0f, layer.cropTop, 1e-5f)
        assertEquals(1f, layer.cropBottom, 1e-5f)
    }

    // ───────────────────── P2.9: canvas backgroundHex parsing ─────────────────────

    @Test
    fun `parseBackgroundHex parses RRGGBB and RRGGBBAA`() {
        val red = RenderScene.parseBackgroundHex("#FF0000")!!
        assertEquals(1f, red[0], 1e-5f)
        assertEquals(0f, red[1], 1e-5f)
        assertEquals(0f, red[2], 1e-5f)
        assertEquals(1f, red[3], 1e-5f)

        val halfBlue = RenderScene.parseBackgroundHex("#0000FF80")!!
        assertEquals(0f, halfBlue[0], 1e-5f)
        assertEquals(1f, halfBlue[2], 1e-5f)
        assertEquals(0x80 / 255f, halfBlue[3], 1e-4f)
    }

    @Test
    fun `parseBackgroundHex rejects malformed values and treats null as default`() {
        assertEquals(null, RenderScene.parseBackgroundHex(null))
        assertEquals(null, RenderScene.parseBackgroundHex("#12345"))
        assertEquals(null, RenderScene.parseBackgroundHex("red"))
        assertEquals(null, RenderScene.parseBackgroundHex("#12345Z"))
    }

    @Test
    fun `isNonDefaultBackground is false only for null, malformed and opaque black`() {
        assertTrue(RenderScene.isNonDefaultBackground("#FFFFFF"))
        assertTrue(RenderScene.isNonDefaultBackground("#00000080"))   // translucent black differs
        assertTrue(RenderScene.isNonDefaultBackground("#123456"))
        org.junit.Assert.assertFalse(RenderScene.isNonDefaultBackground(null))
        org.junit.Assert.assertFalse(RenderScene.isNonDefaultBackground("#000000"))
        org.junit.Assert.assertFalse(RenderScene.isNonDefaultBackground("junk"))
    }
}
