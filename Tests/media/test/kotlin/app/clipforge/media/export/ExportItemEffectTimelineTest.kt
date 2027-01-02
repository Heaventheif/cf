package app.clipforge.media.export

import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.TextStyle
import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.project.TransitionInstance
import app.clipforge.media.effects.KeyframedTransformEffect
import app.clipforge.media.effects.TransitionAlphaEffect
import app.clipforge.core.model.timeline.TimelineRenderPlan
import app.clipforge.media.transition.Transitions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import app.clipforge.core.model.animation.KeyframeEvaluator

/**
 * Timestamp alignment of the Transformer path on a multi-clip timeline WITH a gap. Every
 * per-item effect (keyframed transform, transition alpha) is evaluated at the presentation
 * time Media3 hands it — `itemEffectPresentationTimeUs`, the composition timeline with gaps
 * counted (see its KDoc for the Media3 1.11.1 evidence) — and compared with what the GL
 * composition path evaluates for the same timeline instant (RenderScene: keyframes at
 * `timeUs − timelineStart`, transitions through absolute clip windows).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExportItemEffectTimelineTest {

    private val second = 1_000_000L

    private fun seg(id: String, startUs: Long, endUs: Long, sourceInUs: Long = 0L) = TimelineRenderPlan.Segment(
        clipId = id, uri = "content://x/$id", trackIndex = 0,
        startUs = startUs, endUs = endUs,
        sourceInUs = sourceInUs, sourceOutUs = sourceInUs + (endUs - startUs),
        speed = 1.0, volume = null,
    )

    // clip A 0..2 s, a 3 s gap, clip B 5..9 s (trimmed: its in-point is 4 s into the source).
    private val clipA = seg("a", 0L, 2 * second)
    private val clipB = seg("b", 5 * second, 9 * second, sourceInUs = 4 * second)
    private val segments = listOf(clipA, clipB)
    private val totalUs = 11 * second

    private val fadeIn = TransitionInstance(id = "tr-in", typeId = "transition.fade", durationUs = 1 * second)
    private val keyframes = listOf(
        Keyframe(Keyframe.KeyframeProperty.SCALE, 0L, 0.5),
        Keyframe(Keyframe.KeyframeProperty.SCALE, 4 * second, 2.0),
    )

    @Test
    fun `sequence keeps the real gap and the trailing gap`() {
        val steps = TransformerExportService.sequenceSteps(segments, totalUs)
        assertEquals(
            listOf(
                TransformerExportService.SequenceStep.Item(clipA),
                TransformerExportService.SequenceStep.Gap(3 * second),
                TransformerExportService.SequenceStep.Item(clipB),
                TransformerExportService.SequenceStep.Gap(2 * second),
            ),
            steps,
        )
    }

    @Test
    fun `clip B frames are presented at composition time - not clip-local`() {
        // 1.5 s into clip B is timeline 6.5 s: the 5 s offset (2 s clip + 3 s gap) survives.
        assertEquals(6_500_000L, TransformerExportService.itemEffectPresentationTimeUs(clipB, 1_500_000L))
        assertEquals(5_000_000L, TransformerExportService.itemEffectPresentationTimeUs(clipB, 0L))
        // The clip-local clock starts at the in-point regardless of the trim.
        assertEquals(5_500_000L, TransformerExportService.itemEffectPresentationTimeUs(clipB, 500_000L))
    }

    @Test
    fun `transition alpha on the clip after the gap matches the GL composition curve`() {
        val effect = TransitionAlphaEffect.incomingWithinClip(fadeIn, clipB.startUs, clipB.endUs)
        for (localUs in listOf(0L, 250_000L, 500_000L, 999_000L, 1_000_000L, 3_000_000L)) {
            val presented = TransformerExportService.itemEffectPresentationTimeUs(clipB, localUs)
            val gl = Transitions.progressWithinClip(fadeIn, clipB.startUs, clipB.endUs, presented, incoming = true) ?: 1.0
            assertEquals("local $localUs", gl, effect.visibilityAt(presented), 1e-9)
        }
        assertEquals(0.5, effect.visibilityAt(TransformerExportService.itemEffectPresentationTimeUs(clipB, 500_000L)), 1e-9)

        // If the effect had received CLIP-LOCAL time instead, the absolute window [5 s, 6 s)
        // would never match and the clip would start fully opaque.
        assertEquals(1.0, effect.visibilityAt(500_000L), 1e-9)
        assertNull(Transitions.progressWithinClip(fadeIn, clipB.startUs, clipB.endUs, 500_000L, incoming = true))
    }

    @Test
    fun `keyframed transform on the clip after the gap samples the clip-local clock`() {
        val effect = KeyframedTransformEffect(Transform(), keyframes, clipTimelineStartUs = clipB.startUs)
        for (localUs in listOf(0L, 1_000_000L, 2_000_000L, 4_000_000L)) {
            val presented = TransformerExportService.itemEffectPresentationTimeUs(clipB, localUs)
            // GL path: RenderScene.buildAt samples at timeUs - layer.timelineStartUs.
            val gl = app.clipforge.core.model.animation.KeyframeEvaluator.sampleTransform(keyframes, Transform(), localUs)
            assertEquals("local $localUs", gl.scale.toFloat(), effect.matrixParamsAt(presented).scale, 1e-6f)
        }
        // 6.5 s composition time is 1.5 s into clip B — whatever the evaluator's easing gives there.
        val atOneAndAHalf = app.clipforge.core.model.animation.KeyframeEvaluator.sampleTransform(keyframes, Transform(), 1_500_000L)
        assertEquals(atOneAndAHalf.scale.toFloat(), effect.matrixParamsAt(6_500_000L).scale, 1e-6f)
    }

    @Test
    fun `composition-level text and the item fade share one timeline`() {
        // Text placed over clip B's fade midpoint (timeline 5.5 s) and the fade evaluated at the
        // same composition instant: both are "halfway" at 5.5 s.
        val overlay = TimedTextOverlay("hi", startUs = 5 * second, endUs = 7 * second, style = TextStyle(), sizePx = 20, subtitle = false, maxWidthPx = 1920)
        val fade = TransitionAlphaEffect.incomingWithinClip(fadeIn, clipB.startUs, clipB.endUs)
        val textMid = overlay.getOverlaySettings(5_500_000L)
        assertEquals(1f, textMid.alphaScale, 0f)
        assertEquals(0.5, fade.visibilityAt(5_500_000L), 1e-9)
        // Outside its window the text is transparent while the clip is still visible.
        assertEquals(0f, overlay.getOverlaySettings(4_999_999L).alphaScale, 0f)
        assertEquals(0f, overlay.getOverlaySettings(7_000_000L).alphaScale, 0f)
        assertEquals(1.0, fade.visibilityAt(7_000_000L), 1e-9)
    }

    @Test
    fun `no gap - touching clips keep their own windows`() {
        val a = seg("a", 0L, 2 * second)
        val b = seg("b", 2 * second, 4 * second)
        val steps = TransformerExportService.sequenceSteps(listOf(a, b), 4 * second)
        assertTrue(steps.all { it is TransformerExportService.SequenceStep.Item })
        val out = TransitionAlphaEffect.outgoingWithinClip(fadeIn, a.startUs, a.endUs)
        val `in` = TransitionAlphaEffect.incomingWithinClip(fadeIn, b.startUs, b.endUs)
        // End of A and start of B are the SAME composition instant; each fade spans its own clip.
        assertEquals(0.5, out.visibilityAt(1_500_000L), 1e-9)
        assertEquals(0.5, `in`.visibilityAt(2_500_000L), 1e-9)
        assertEquals(1.0, out.visibilityAt(2_000_000L), 1e-9)   // past A's window: not drawn by A anyway
    }
}
