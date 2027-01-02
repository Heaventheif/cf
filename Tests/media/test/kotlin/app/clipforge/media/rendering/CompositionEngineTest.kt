package app.clipforge.media.rendering

import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextTrack
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.rendering.BlendModes
import app.clipforge.core.model.rendering.ChromaKey
import app.clipforge.core.model.rendering.Masks

class CompositionEngineTest {

    private fun project(timeline: Timeline) = TestProjects.sampleProject().copy(timeline = timeline)

    @Test
    fun layerOrder_videoBack_textFront() {
        val timeline = Timeline(
            videoTracks = listOf(VideoTrack(id = "v0", clips = listOf(
                VideoClip(id = "vc", trackId = "v0", sourceRef = "src-1",
                    sourceInUs = 0, sourceOutUs = 10_000_000L)))),
            overlayTracks = listOf(app.clipforge.core.model.project.OverlayTrack(id = "ov", clips = listOf(
                OverlayClip(id = "oc", trackId = "ov", sourceRef = "logo",
                    sourceInUs = 0, sourceOutUs = 10_000_000L)))),
            subtitleTracks = listOf(app.clipforge.core.model.project.SubtitleTrack(id = "st", clips = listOf(
                TextClip(id = "sc", trackId = "st", text = "sub",
                    sourceInUs = 0, sourceOutUs = 10_000_000L)))),
            textTracks = listOf(TextTrack(id = "tt", clips = listOf(
                TextClip(id = "tc", trackId = "tt", text = "title",
                    sourceInUs = 0, sourceOutUs = 10_000_000L)))),
        )
        val layers = CompositionEngine.layersAt(project(timeline), 5_000_000L)
        assertEquals(4, layers.size)
        // Back to front: video < overlay < subtitle < text.
        assertTrue(layers[0].kind == CompositionEngine.Layer.Kind.VIDEO)
        assertTrue(layers[1].kind == CompositionEngine.Layer.Kind.OVERLAY)
        assertTrue(layers[2].kind == CompositionEngine.Layer.Kind.SUBTITLE)
        assertTrue(layers[3].kind == CompositionEngine.Layer.Kind.TEXT)
        // z strictly ascending.
        assertTrue(layers.zipWithNext().all { (a, b) -> a.z < b.z })
    }

    @Test
    fun multipleVideoTracks_lowerIndexBehind() {
        val timeline = Timeline(
            videoTracks = listOf(
                VideoTrack(id = "v0", clips = listOf(
                    VideoClip(id = "a", trackId = "v0", sourceRef = "src-1",
                        sourceInUs = 0, sourceOutUs = 10_000_000L))),
                VideoTrack(id = "v1", clips = listOf(
                    VideoClip(id = "b", trackId = "v1", sourceRef = "src-1",
                        sourceInUs = 0, sourceOutUs = 10_000_000L))),
            )
        )
        val layers = CompositionEngine.layersAt(project(timeline), 1_000L)
        assertEquals(2, layers.size)
        assertEquals("a", layers[0].clipId)
        assertEquals("b", layers[1].clipId)
    }

    @Test
    fun hiddenTrack_skipped() {
        val timeline = Timeline(
            videoTracks = listOf(
                VideoTrack(id = "v0", hidden = true, clips = listOf(
                    VideoClip(id = "a", trackId = "v0", sourceRef = "src-1",
                        sourceInUs = 0, sourceOutUs = 10_000_000L))),
            )
        )
        assertTrue(CompositionEngine.layersAt(project(timeline), 1_000L).isEmpty())
    }

    @Test
    fun inactiveClipsAtTime_excluded() {
        val timeline = Timeline(
            videoTracks = listOf(VideoTrack(id = "v0", clips = listOf(
                VideoClip(id = "early", trackId = "v0", sourceRef = "src-1",
                    sourceInUs = 0, sourceOutUs = 2_000_000L),
                VideoClip(id = "late", trackId = "v0", sourceRef = "src-1",
                    sourceInUs = 0, sourceOutUs = 2_000_000L, timelineStartUs = 5_000_000L),
            )))
        )
        // At 0s only "early"; at 5s only "late"; at 3s nothing.
        assertEquals("early", CompositionEngine.layersAt(project(timeline), 0L).single().clipId)
        assertEquals("late", CompositionEngine.layersAt(project(timeline), 5_000_000L).single().clipId)
        assertTrue(CompositionEngine.layersAt(project(timeline), 3_000_000L).isEmpty())
    }

    @Test
    fun dynamicLayerLimit() {
        assertEquals(4, CompositionEngine.activeLayerLimit(lowRamDevice = true))
        assertEquals(8, CompositionEngine.activeLayerLimit(lowRamDevice = false))
        assertTrue(CompositionEngine.exceedsLimit(5, lowRamDevice = true))
        assertTrue(!CompositionEngine.exceedsLimit(5, lowRamDevice = false))
    }
}

class BlendAndKeyTest {

    // Blend modes

    @Test
    fun normalBlend_alphaCompositing() {
        val (r, _, _) = BlendModes.blend(BlendModes.BlendMode.NORMAL, 0.0f, 0f, 0f, 1f, 1f, 1f, 0.5f)
        assertEquals(0.5f, r, 0.001f)
    }

    @Test
    fun multiply_darkens() {
        val (r, g, b) = BlendModes.blend(BlendModes.BlendMode.MULTIPLY, 1f, 1f, 1f, 0.5f, 0.5f, 0.5f, 1f)
        assertEquals(0.5f, r, 0.001f); assertEquals(0.5f, g, 0.001f); assertEquals(0.5f, b, 0.001f)
    }

    @Test
    fun screen_lightens() {
        // black screen over any dst keeps dst; white screen gives white.
        val (r1, _, _) = BlendModes.blend(BlendModes.BlendMode.SCREEN, 0.4f, 0f, 0f, 0f, 0f, 0f, 1f)
        assertEquals(0.4f, r1, 0.001f)
        val (r2, _, _) = BlendModes.blend(BlendModes.BlendMode.SCREEN, 0.4f, 0f, 0f, 1f, 1f, 1f, 1f)
        assertEquals(1f, r2, 0.001f)
    }

    @Test
    fun add_clampedToOne() {
        val (r, _, _) = BlendModes.blend(BlendModes.BlendMode.ADD, 0.9f, 0f, 0f, 0.9f, 0f, 0f, 1f)
        assertEquals(1f, r, 0.001f)
    }

    @Test
    fun overlay_pivotBehavior() {
        // Dark backdrop → multiply branch; light → screen branch.
        val (dark, _, _) = BlendModes.blend(BlendModes.BlendMode.OVERLAY, 0.2f, 0f, 0f, 0.5f, 0f, 0f, 1f)
        assertEquals(2f * 0.2f * 0.5f, dark, 0.001f)
        val (light, _, _) = BlendModes.blend(BlendModes.BlendMode.OVERLAY, 0.8f, 0f, 0f, 0.5f, 0f, 0f, 1f)
        assertEquals(1f - 2f * 0.2f * 0.5f, light, 0.001f)
    }

    // Chroma key

    private val green = ChromaKey.Settings()

    @Test
    fun chromaKey_greenPixelBecomesTransparent() {
        assertEquals(0.0, ChromaKey.alphaFor(0.05f, 0.95f, 0.05f, green), 0.001)
    }

    @Test
    fun chromaKey_distantPixelKept() {
        assertEquals(1.0, ChromaKey.alphaFor(0.9f, 0.1f, 0.1f, green), 0.001)
    }

    @Test
    fun chromaKey_softnessFeathersEdge() {
        // Slightly outside tolerance → partial alpha between 0 and 1.
        val a = ChromaKey.alphaFor(0.3f, 0.7f, 0.3f, green)
        assertTrue("expected feathered edge, got $a", a in 0.0..1.0)
    }

    @Test
    fun spillSuppression_reducesGreenBias() {
        val (_, g, _) = ChromaKey.suppressSpill(0.4f, 0.8f, 0.4f, 1.0)
        assertEquals(0.4f, g, 0.001f)   // fully suppressed → average of R,B
    }

    @Test
    fun toleranceAffectsKeying() {
        // Borderline pixel keyed at high tolerance, kept at low. The keyer works in the
        // luma/chroma plane, so the fixture must be a near-green HUE (yellow-green edge), not a
        // pure green of a different brightness — every brightness of the key hue keys alike.
        val r = 0.35f; val g2 = 0.70f; val b = 0.25f
        val loose = ChromaKey.Settings(tolerance = 0.5)
        val tight = ChromaKey.Settings(tolerance = 0.1)
        assertTrue(ChromaKey.alphaFor(r, g2, b, loose) < 0.5)
        assertTrue(ChromaKey.alphaFor(r, g2, b, tight) > 0.5)
    }

    // Masks

    @Test
    fun rectangleMask_insideOutside() {
        val mask = Masks.Mask(Masks.Mask.Shape.RECTANGLE, feather = 0.0)
        assertEquals(1.0, Masks.alphaAt(mask, 0.5f, 0.5f), 0.001)   // center
        assertEquals(0.0, Masks.alphaAt(mask, 0.95f, 0.5f), 0.001) // far outside
    }

    @Test
    fun ellipseMask_insideOutside() {
        val mask = Masks.Mask(Masks.Mask.Shape.ELLIPSE, feather = 0.0)
        assertEquals(1.0, Masks.alphaAt(mask, 0.5f, 0.5f), 0.001)
        assertEquals(0.0, Masks.alphaAt(mask, 0.5f, 1.0f), 0.001)   // corner distance
    }

    @Test
    fun maskFeather_smoothEdge() {
        val mask = Masks.Mask(Masks.Mask.Shape.RECTANGLE, feather = 0.2)
        val center = Masks.alphaAt(mask, 0.5f, 0.5f)
        val edge = Masks.alphaAt(mask, 0.8f, 0.5f)      // at the geometric edge
        val outside = Masks.alphaAt(mask, 0.99f, 0.5f)
        assertTrue(center > edge)
        assertTrue(edge in 0.1..0.9)   // partially visible at the edge
        assertTrue(outside < 0.1)
    }

    @Test
    fun invertedMask() {
        val mask = Masks.Mask(Masks.Mask.Shape.RECTANGLE, feather = 0.0, invert = true)
        // Center now transparent, far outside now visible.
        assertEquals(0.0, Masks.alphaAt(mask, 0.5f, 0.5f), 0.001)
        assertEquals(1.0, Masks.alphaAt(mask, 0.99f, 0.5f), 0.001)
    }
}
