package app.clipforge.media.rendering

import app.clipforge.core.model.project.Canvas
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.TransitionInstance
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import app.clipforge.core.model.animation.KeyframeEvaluator
import app.clipforge.core.model.rendering.BlendModes
import app.clipforge.core.model.rendering.Masks

class RenderSceneCompositionTest {

    // Canvas aspect

    @Test
    fun `fitRect letterboxes a 16-9 source on a 9-16 canvas`() {
        val base = TestProjects.sampleProject()
        val project = base.copy(
            canvas = Canvas.from(Canvas.AspectRatio.R9_16, base = 1080),
        )
        val layer = CompositionEngine.layersAt(project, 0L).single()
        val sampled = app.clipforge.core.model.animation.KeyframeEvaluator.sampleTransform(
            emptyList(), layer.transform, 0L,
        )
        val rect = RenderScene.fitRect(
            layer, sampled, app.clipforge.core.model.project.Transform.FitMode.FIT,
            aspect = 16.0 / 9.0,          // 16:9 source
            canvasAspect = 9.0 / 16.0,     // portrait canvas
        )
        // Portrait canvas: the video fits by WIDTH (w=1), height shrinks.
        assertEquals(1f, rect.width, 1e-4f)
        assertEquals(9f / 16f / (16f / 9f), rect.height, 1e-4f)
    }

    @Test
    fun `portrait source fits by height on a landscape canvas`() {
        val base = TestProjects.sampleProject()
        val project = base.copy(
            mediaSources = base.mediaSources.copy(
                videos = listOf(
                    base.mediaSources.videos[0].copy(width = 1080, height = 1920, rotationDegrees = 0),
                ),
            ),
        )
        val layers = RenderScene.buildAt(project, 0L)
        val rect = layers.single().rect
        // 1080x1920 source (9:16) on a 16:9 canvas → full height, letterbox width.
        assertEquals(1f, rect.height, 1e-3f)
        assertEquals(9f / 16f / (16f / 9f), rect.width, 1e-3f)
    }

    @Test
    fun `rotated phone video uses the rotated aspect`() {
        val base = TestProjects.sampleProject()
        // A 1920x1080 buffer rotated 90° PORTRAYS 1080x1920 content.
        val project = base.copy(
            mediaSources = base.mediaSources.copy(
                videos = listOf(
                    base.mediaSources.videos[0].copy(rotationDegrees = 90),
                ),
            ),
        )
        val rect = RenderScene.buildAt(project, 0L).single().rect
        assertEquals(1f, rect.height, 1e-3f)
        assertEquals(9f / 16f / (16f / 9f), rect.width, 1e-3f)
    }

    // Blend modes + masks from extras

    private fun clipWithExtras(extras: Map<String, kotlinx.serialization.json.JsonElement>): EditorProject {
        val base = TestProjects.sampleProject()
        val clip = base.timeline.videoTracks[0].clips[0].copy(extras = extras)
        return base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(clip))),
            ),
        )
    }

    @Test
    fun `blendMode extra reaches the layer`() {
        val project = clipWithExtras(
            mapOf("blendMode" to kotlinx.serialization.json.JsonPrimitive("SCREEN")),
        )
        assertEquals(BlendModes.BlendMode.SCREEN, RenderScene.buildAt(project, 0L).single().blend)
    }

    @Test
    fun `unknown blendMode falls back to NORMAL`() {
        val project = clipWithExtras(
            mapOf("blendMode" to kotlinx.serialization.json.JsonPrimitive("QUANTUM")),
        )
        assertEquals(BlendModes.BlendMode.NORMAL, RenderScene.buildAt(project, 0L).single().blend)
    }

    @Test
    fun `mask extra reaches the layer with parsed geometry`() {
        val project = clipWithExtras(
            mapOf(
                "mask" to buildJsonObject {
                    put("shape", "ELLIPSE")
                    put("centerX", 0.4)
                    put("centerY", 0.6)
                    put("halfWidth", 0.2)
                    put("halfHeight", 0.3)
                    put("feather", 0.05)
                    put("invert", 1.0)
                },
            ),
        )
        val mask = RenderScene.buildAt(project, 0L).single().mask
        assertNotNull(mask)
        assertEquals(Masks.Mask.Shape.ELLIPSE, mask!!.shape)
        assertEquals(0.4f, mask.centerX, 1e-6f)
        assertEquals(0.6f, mask.centerY, 1e-6f)
        assertEquals(0.2f, mask.halfWidth, 1e-6f)
        assertEquals(0.3f, mask.halfHeight, 1e-6f)
        assertEquals(0.05, mask.feather, 1e-6)
        assertEquals(true, mask.invert)
    }

    @Test
    fun `malformed mask is ignored - never crashes the render`() {
        val project = clipWithExtras(
            mapOf(
                "mask" to buildJsonObject {
                    put("shape", "HEXAGON")   // unsupported shape
                },
            ),
        )
        assertNull(RenderScene.buildAt(project, 0L).single().mask)
    }

    @Test
    fun `no extras means no blend mask or chroma`() {
        val layer = RenderScene.buildAt(TestProjects.sampleProject(), 0L).single()
        assertEquals(BlendModes.BlendMode.NORMAL, layer.blend)
        assertNull(layer.mask)
        assertNull(layer.chromaKey)
    }

    // Wipe transition edge

    private fun projectWithWipe(incoming: Boolean): EditorProject {
        val base = TestProjects.sampleProject()
        val clip = base.timeline.videoTracks[0].clips[0].copy(
            transitionInId = if (incoming) "tr-wipe" else null,
            transitionOutId = if (incoming) null else "tr-wipe",
        )
        return base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(clip))),
            ),
            transitions = listOf(
                TransitionInstance(id = "tr-wipe", typeId = "transition.wipe", durationUs = 1_000_000L),
            ),
        )
    }

    @Test
    fun `incoming wipe reveals from the left as progress advances`() {
        val project = projectWithWipe(incoming = true)
        // Incoming wipe is constrained to the clip's active interval [0, 1s).
        val before = RenderScene.buildAt(project, 0L).single().transition!!
        val mid = RenderScene.buildAt(project, 250_000L).single().transition!!
        // Edge advances from 0 at the clip start to 1 over the first second.
        assertEquals(0.0, before.wipeEdge, 1e-9)
        assertEquals(0.25, mid.wipeEdge, 1e-9)
        assertEquals(false, before.wipeOutgoing)
        // Wipe is a REVEAL, not a slide: no spatial offset.
        assertEquals(0.0, before.spatialOffsetX, 1e-9)
        // Visibility stays full — the edge does the work.
        assertEquals(1.0, before.visibility, 1e-9)
    }

    @Test
    fun `outgoing wipe is flagged so the shader hides the trailing side`() {
        val project = projectWithWipe(incoming = false)
        // The sample clip ends at 10s. The outgoing wipe occupies [9s, 10s),
        // so at 9.75s its clip-local progress is 0.75.
        val tr = RenderScene.buildAt(project, 9_750_000L).single().transition!!
        assertEquals(true, tr.wipeOutgoing)
        assertEquals(0.75, tr.wipeEdge, 1e-9)
    }

    @Test
    fun `non-wipe transitions keep the edge disabled`() {
        val project = projectWithWipe(incoming = true).let {
            it.copy(
                transitions = listOf(
                    TransitionInstance(id = "tr-wipe", typeId = "transition.fade", durationUs = 1_000_000L),
                ),
            )
        }
        val tr = RenderScene.buildAt(project, 0L).single().transition!!
        assertEquals(-1.0, tr.wipeEdge, 1e-9)
        // Fade modulates VISIBILITY instead.
        assertEquals(0.0, tr.visibility, 1e-9)
    }

    // Keyframed effect intensity

    @Test
    fun `keyframed effect intensity is resolved at the clip-local time`() {
        val base = TestProjects.sampleProject()
        val fx = app.clipforge.core.model.project.EffectInstance(
            id = "fx-1", typeId = "effect.brightness",
            parameters = mapOf("intensity" to 0.2),
            keyframes = listOf(
                app.clipforge.core.model.project.Keyframe(
                    property = app.clipforge.core.model.project.Keyframe.KeyframeProperty.EFFECT_INTENSITY,
                    timeUs = 0L, value = 0.0,
                ),
                app.clipforge.core.model.project.Keyframe(
                    property = app.clipforge.core.model.project.Keyframe.KeyframeProperty.EFFECT_INTENSITY,
                    timeUs = 4_000_000L, value = 0.8,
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
        // Clip-local time: t=2s is halfway between the keyframes (0 → 0.8).
        val at2s = RenderScene.buildAt(project, 2_000_000L).single().effects.single()
        assertEquals(0.4, at2s.parameters["intensity"]!!, 1e-9)
        // Before the first keyframe: clamped to the first value.
        val at0 = RenderScene.buildAt(project, 0L).single().effects.single()
        assertEquals(0.0, at0.parameters["intensity"]!!, 1e-9)
        // After the last: clamped to the last value.
        val at9 = RenderScene.buildAt(project, 9_000_000L).single().effects.single()
        assertEquals(0.8, at9.parameters["intensity"]!!, 1e-9)
    }

    @Test
    fun `static effects pass through unchanged`() {
        val base = TestProjects.sampleProject()
        val fx = app.clipforge.core.model.project.EffectInstance(
            id = "fx-1", typeId = "effect.brightness",
            parameters = mapOf("intensity" to 0.25),
        )
        val clip = base.timeline.videoTracks[0].clips[0].copy(effectIds = listOf("fx-1"))
        val project = base.copy(
            effects = listOf(fx),
            timeline = base.timeline.copy(
                videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(clip))),
            ),
        )
        val at5 = RenderScene.buildAt(project, 5_000_000L).single().effects.single()
        assertEquals(0.25, at5.parameters["intensity"]!!, 1e-9)
    }
}
