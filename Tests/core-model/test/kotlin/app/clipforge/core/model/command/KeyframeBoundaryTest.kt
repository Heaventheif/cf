package app.clipforge.core.model.command

import app.clipforge.core.model.animation.KeyframeEvaluator
import app.clipforge.core.model.project.Keyframe
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * KeyframeBoundary against KeyframeEvaluator: the boundary keyframe synthesized at a cut must hold
 * exactly the value the evaluator would sample at that instant, for every easing.
 */
class KeyframeBoundaryTest {

    private val p = Keyframe.KeyframeProperty.OPACITY

    private fun curve(vararg frames: Keyframe) = frames.sortedBy { it.timeUs }

    private fun frame(timeUs: Long, value: Double, easing: Keyframe.Interpolation) =
        Keyframe(p, timeUs, value, easing)

    @Test
    fun `boundary value equals the evaluator for every easing`() {
        val easings =
            listOf(
                Keyframe.Interpolation.LINEAR,
                Keyframe.Interpolation.EASE_IN,
                Keyframe.Interpolation.EASE_OUT,
                Keyframe.Interpolation.EASE_IN_OUT,
            )
        for (easing in easings) {
            val sorted =
                curve(frame(0L, 0.2, Keyframe.Interpolation.LINEAR), frame(1_000_000L, 0.9, easing))
            for (t in listOf(1L, 250_000L, 500_000L, 750_000L, 999_999L)) {
                val expected = KeyframeEvaluator.evaluate(sorted, p, t, Double.NaN)
                val boundary =
                    KeyframeBoundary.keyframeAt(p, placeAtUs = 0L, sampleAtUs = t, sorted = sorted)
                assertEquals("easing $easing at $t", expected, boundary.value, 1e-12)
            }
        }
    }

    @Test
    fun `outside the range the boundary clamps to the end keyframes`() {
        val sorted =
            curve(
                frame(1_000_000L, 0.3, Keyframe.Interpolation.LINEAR),
                frame(2_000_000L, 0.7, Keyframe.Interpolation.LINEAR),
            )
        assertEquals(0.3, KeyframeBoundary.interpolate(sorted, 0L), 0.0)
        assertEquals(0.7, KeyframeBoundary.interpolate(sorted, 5_000_000L), 0.0)
    }

    @Test
    fun `the synthesized keyframe sits on the new axis and is linear`() {
        val sorted =
            curve(
                frame(0L, 0.0, Keyframe.Interpolation.LINEAR),
                frame(4_000_000L, 1.0, Keyframe.Interpolation.LINEAR),
            )
        val k =
            KeyframeBoundary.keyframeAt(
                p,
                placeAtUs = 7_000_000L,
                sampleAtUs = 1_000_000L,
                sorted = sorted,
            )
        assertEquals(7_000_000L, k.timeUs)
        assertEquals(p, k.property)
        assertEquals(Keyframe.Interpolation.LINEAR, k.interpolation)
        assertEquals(0.25, k.value, 1e-12)
    }

    @Test
    fun `a keyframe exactly at the cut is sampled not interpolated`() {
        val sorted =
            curve(
                frame(0L, 0.0, Keyframe.Interpolation.LINEAR),
                frame(1_000_000L, 0.5, Keyframe.Interpolation.EASE_IN),
                frame(2_000_000L, 1.0, Keyframe.Interpolation.LINEAR),
            )
        assertEquals(0.5, KeyframeBoundary.interpolate(sorted, 1_000_000L), 0.0)
    }
}
