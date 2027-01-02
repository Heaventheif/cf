package app.clipforge.core.model.animation

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The cubic-Bezier future-extension helper of [KeyframeEvaluator] — the internal surface is
 * visible only in THIS module, so the test lives in :core-model's own suite (it previously sat
 * in :media's, which could never compile against an internal member of another module).
 */
class KeyframeEvaluatorBezierTest {

    @Test
    fun bezier_futureStructureWorks() {
        // Cubic bezier with control points ON the line = linear.
        assertEquals(0.5, KeyframeEvaluator.bezier(0.0, 0.33, 0.66, 1.0, 0.5), 0.01)
    }

    @Test
    fun bezier_endpointsClampToTheControlPolygon() {
        assertEquals(0.0, KeyframeEvaluator.bezier(0.0, 0.33, 0.66, 1.0, 0.0), 1e-9)
        assertEquals(1.0, KeyframeEvaluator.bezier(0.0, 0.33, 0.66, 1.0, 1.0), 1e-9)
    }
}
