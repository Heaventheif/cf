package app.clipforge.media.animation

import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.Transform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.animation.KeyframeEvaluator

class KeyframeEvaluatorTest {

    private fun kfs(vararg pairs: Triple<Long, Double, Keyframe.Interpolation>) =
        pairs.map { (t, v, i) -> Keyframe(Keyframe.KeyframeProperty.OPACITY, t, v, i) }

    @Test
    fun linear_twoKeyframes_interpolates() {
        val kfs = kfs(Triple(0L, 0.0, Keyframe.Interpolation.LINEAR), Triple(1_000_000L, 1.0, Keyframe.Interpolation.LINEAR))
        assertEquals(0.0, KeyframeEvaluator.evaluate(kfs, Keyframe.KeyframeProperty.OPACITY, 0L, 1.0), 0.001)
        assertEquals(0.5, KeyframeEvaluator.evaluate(kfs, Keyframe.KeyframeProperty.OPACITY, 500_000L, 1.0), 0.001)
        assertEquals(1.0, KeyframeEvaluator.evaluate(kfs, Keyframe.KeyframeProperty.OPACITY, 1_000_000L, 1.0), 0.001)
    }

    @Test
    fun outsideRange_clamps() {
        val kfs = kfs(Triple(1_000_000L, 0.2, Keyframe.Interpolation.LINEAR), Triple(2_000_000L, 0.8, Keyframe.Interpolation.LINEAR))
        assertEquals(0.2, KeyframeEvaluator.evaluate(kfs, Keyframe.KeyframeProperty.OPACITY, 0L, 1.0), 0.001)
        assertEquals(0.8, KeyframeEvaluator.evaluate(kfs, Keyframe.KeyframeProperty.OPACITY, 9_999_999L, 1.0), 0.001)
    }

    @Test
    fun empty_fallsBack() {
        assertEquals(0.75, KeyframeEvaluator.evaluate(emptyList(), Keyframe.KeyframeProperty.OPACITY, 123L, 0.75), 0.001)
    }

    @Test
    fun easeInOut_isSmoothAtBothEnds() {
        val kfs = kfs(
            Triple(0L, 0.0, Keyframe.Interpolation.EASE_IN_OUT),
            Triple(1_000L, 1.0, Keyframe.Interpolation.EASE_IN_OUT),
        )
        val mid = KeyframeEvaluator.evaluate(kfs, Keyframe.KeyframeProperty.OPACITY, 500L, 1.0)
        assertEquals(0.5, mid, 0.001)
        // Near the start the eased curve rises slower than linear.
        val early = KeyframeEvaluator.evaluate(kfs, Keyframe.KeyframeProperty.OPACITY, 100L, 1.0)
        assertTrue(early < 0.1)
    }

    @Test
    fun multiKeyframe_sortedCorrectly() {
        // Deliberately unsorted input.
        val kfs = listOf(
            Keyframe(Keyframe.KeyframeProperty.OPACITY, 1_000L, 1.0, Keyframe.Interpolation.LINEAR),
            Keyframe(Keyframe.KeyframeProperty.OPACITY, 0L, 0.0, Keyframe.Interpolation.LINEAR),
        )
        assertEquals(0.5, KeyframeEvaluator.evaluate(kfs, Keyframe.KeyframeProperty.OPACITY, 500L, 1.0), 0.001)
    }

    @Test
    fun sampleTransform_allProperties() {
        val kfs = listOf(
            Keyframe(Keyframe.KeyframeProperty.POSITION_X, 0L, 0.0, Keyframe.Interpolation.LINEAR),
            Keyframe(Keyframe.KeyframeProperty.POSITION_X, 1_000L, 1.0, Keyframe.Interpolation.LINEAR),
            Keyframe(Keyframe.KeyframeProperty.SCALE, 0L, 1.0, Keyframe.Interpolation.LINEAR),
            Keyframe(Keyframe.KeyframeProperty.SCALE, 1_000L, 2.0, Keyframe.Interpolation.LINEAR),
        )
        val sample = KeyframeEvaluator.sampleTransform(kfs, Transform(), 500L)
        assertEquals(0.5, sample.positionX, 0.001)
        assertEquals(1.5, sample.scale, 0.001)
        assertEquals(0.5, sample.positionY, 0.001)   // fallback base 0.5
        assertEquals(1.0, sample.opacity, 0.001)
    }

}
