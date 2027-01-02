package app.clipforge.core.model.transition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The transition catalog, its coverage math and its motion: pure JVM checks of the CPU twin. */
class TransitionCatalogTest {

    private val shapes = TransitionCatalog.Shape.entries.filter { it != TransitionCatalog.Shape.NONE }

    @Test
    fun `ids are unique and the original seven keep their ids`() {
        val ids = TransitionCatalog.all.map { it.typeId }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ids.containsAll(listOf("transition.fade", "transition.dissolve", "transition.slide",
            "transition.zoom", "transition.wipe", "transition.blur", "transition.cinematic")))
        assertTrue(TransitionCatalog.all.size >= 40)
    }

    @Test
    fun `registry derives exactly from the catalog`() {
        app.clipforge.core.model.feature.FeatureRegistry.clear()
        app.clipforge.core.model.feature.FeatureRegistry.registerDefaults()
        assertEquals(TransitionCatalog.all.map { it.typeId },
            app.clipforge.core.model.feature.FeatureRegistry.byKind(app.clipforge.core.model.feature.FeatureRegistry.Kind.TRANSITION)
                .filter { it.id.startsWith("transition.") }.map { it.id })
    }

    @Test
    fun `every shape covers nothing at progress 0 and everything at progress 1`() {
        for (shape in shapes) {
            // Every sample point, the centre included: the edge starts outside the layer, so the
            // first transition frame shows no half-covered origin and the last frame is complete.
            for (x in listOf(0.0, 0.05, 0.5, 0.95, 1.0)) for (y in listOf(0.0, 0.05, 0.5, 0.95, 1.0)) {
                for (reverse in listOf(false, true)) for (cells in listOf(1.0, 6.0, 8.0)) {
                    assertEquals("$shape ($x,$y) before", 0.0, TransitionShapes.alpha(shape, x.toDouble(), y.toDouble(), 0.0, false, 0.02, cells, 0.0, reverse), 1e-9)
                    assertEquals("$shape ($x,$y) after", 1.0, TransitionShapes.alpha(shape, x.toDouble(), y.toDouble(), 1.0, false, 0.02, cells, 0.0, reverse), 1e-9)
                    // The outgoing layer is the exact complement at both ends.
                    assertEquals("$shape ($x,$y) out before", 1.0, TransitionShapes.alpha(shape, x.toDouble(), y.toDouble(), 0.0, true, 0.02, cells, 0.0, reverse), 1e-9)
                    assertEquals("$shape ($x,$y) out after", 0.0, TransitionShapes.alpha(shape, x.toDouble(), y.toDouble(), 1.0, true, 0.02, cells, 0.0, reverse), 1e-9)
                }
            }
        }
    }

    @Test
    fun `outgoing coverage is the complement of the incoming one`() {
        for (shape in shapes) {
            val incoming = TransitionShapes.alpha(shape, 0.3, 0.7, 0.5, false, 0.02, 8.0, 45.0, false)
            val outgoing = TransitionShapes.alpha(shape, 0.3, 0.7, 0.5, true, 0.02, 8.0, 45.0, false)
            assertEquals("$shape", 1.0, incoming + outgoing, 1e-9)
        }
    }

    @Test
    fun `linear wipe follows its angle`() {
        // Angle 0: left to right — the left third is revealed before the right third.
        assertTrue(TransitionShapes.alpha(TransitionCatalog.Shape.LINEAR, 0.1, 0.5, 0.5, false, 0.0, 0.0, 0.0, false) > 0.99)
        assertTrue(TransitionShapes.alpha(TransitionCatalog.Shape.LINEAR, 0.9, 0.5, 0.5, false, 0.0, 0.0, 0.0, false) < 0.01)
        // Angle 90: bottom to top.
        assertTrue(TransitionShapes.alpha(TransitionCatalog.Shape.LINEAR, 0.5, 0.1, 0.5, false, 0.0, 0.0, 90.0, false) > 0.99)
        assertTrue(TransitionShapes.alpha(TransitionCatalog.Shape.LINEAR, 0.5, 0.9, 0.5, false, 0.0, 0.0, 90.0, false) < 0.01)
    }

    @Test
    fun `circle reveals from the center and reverse reveals from the edge`() {
        val circle = TransitionCatalog.Shape.CIRCLE
        assertTrue(TransitionShapes.alpha(circle, 0.5, 0.5, 0.3, false, 0.0, 0.0, 0.0, false) > 0.99)
        assertTrue(TransitionShapes.alpha(circle, 0.02, 0.02, 0.3, false, 0.0, 0.0, 0.0, false) < 0.01)
        // Reversed (iris open): the border shows first, the center last.
        assertTrue(TransitionShapes.alpha(circle, 0.02, 0.02, 0.3, false, 0.0, 0.0, 0.0, true) > 0.99)
        assertTrue(TransitionShapes.alpha(circle, 0.5, 0.5, 0.3, false, 0.0, 0.0, 0.0, true) < 0.01)
    }

    @Test
    fun `every shape's positions stay inside the unit range`() {
        for (shape in shapes) {
            for (i in 0..20) for (j in 0..20) {
                val p = TransitionShapes.position(shape, i / 20.0, j / 20.0, 6.0, 45.0)
                assertTrue("$shape $p", p >= -1e-6 && p <= 1.0 + 1e-6)
            }
        }
    }

    @Test
    fun `polygon coverage folds negative angles like GLSL mod - it is mirror symmetric`() {
        // atan2 is negative on the left half: Kotlin `%` would keep that sign and break the fold.
        // Every polygon has a vertex on the horizontal axis, so the shape is symmetric about it
        // (the angle is negative below the axis).
        for (cells in listOf(3.0, 5.0, 6.0)) {
            for (i in 1 until 10) {
                val x = 0.5 - i * 0.05
                for (y in listOf(0.2, 0.35, 0.5)) {
                    val below = TransitionShapes.position(TransitionCatalog.Shape.POLYGON, x, y, cells, 0.0)
                    val above = TransitionShapes.position(TransitionCatalog.Shape.POLYGON, x, 1.0 - y, cells, 0.0)
                    assertEquals("cells=$cells x=$x y=$y", above, below, 1e-9)
                }
            }
        }
        // A triangle (3 sides) has a vertex pointing right: the right edge sits at the maximum.
        val right = TransitionShapes.position(TransitionCatalog.Shape.POLYGON, 0.95, 0.5, 3.0, 0.0)
        val left = TransitionShapes.position(TransitionCatalog.Shape.POLYGON, 0.05, 0.5, 3.0, 0.0)
        assertTrue(right > left)
    }

    @Test
    fun `tint peaks in the middle and vanishes at the ends`() {
        assertEquals(0.0, TransitionShapes.tintAmountAt(0.0, 0.9f), 1e-9)
        assertEquals(0.0, TransitionShapes.tintAmountAt(1.0, 0.9f), 1e-9)
        assertEquals(0.9, TransitionShapes.tintAmountAt(0.5, 0.9f), 1e-6)
    }

    @Test
    fun `motion is finite for every transition and the endpoints are the resting state`() {
        for (spec in TransitionCatalog.all) {
            for (incoming in listOf(true, false)) {
                val end = TransitionMotion.resolve(spec.motion, 1.0, incoming)
                if (incoming) {
                    // Resting state at the end (field-wise: -0.0 must not count as a different value).
                    listOf(end.offsetX, end.offsetY, end.rotationDegrees).forEach {
                        assertEquals("${spec.typeId} rests", 0.0, it, 1e-9)
                    }
                    assertEquals("${spec.typeId} rests scale", 1.0, end.scale, 1e-9)
                }
                for (i in 0..10) {
                    val m = TransitionMotion.resolve(spec.motion, i / 10.0, incoming)
                    listOf(m.offsetX, m.offsetY, m.scale, m.rotationDegrees).forEach {
                        assertTrue("${spec.typeId} $it", it.isFinite())
                    }
                }
            }
        }
        // Slide stays the original: the incoming clip enters from the right, the outgoing leaves left.
        assertEquals(1.0, TransitionMotion.resolve(TransitionCatalog.Motion.SLIDE, 0.0, true).offsetX, 0.0)
        assertEquals(-1.0, TransitionMotion.resolve(TransitionCatalog.Motion.SLIDE, 1.0, false).offsetX, 0.0)
        assertEquals(-1.0, TransitionMotion.resolve(TransitionCatalog.Motion.SLIDE, 1.0, false).offsetX, 1e-9)
        // A punch scales up mid-way only.
        assertNotEquals(1.0, TransitionMotion.resolve(TransitionCatalog.Motion.ZOOM_PUNCH, 0.5, true).scale)
    }

    @Test
    fun `visibility curves start at zero and end at one`() {
        for (v in TransitionCatalog.Visibility.entries) {
            assertEquals(v.name, 0.0, TransitionVisibility.incoming(v, 0.0), 1e-9)
            assertEquals(v.name, 1.0, TransitionVisibility.incoming(v, 1.0), 1e-9)
        }
        assertEquals(0.5, TransitionVisibility.incoming(TransitionCatalog.Visibility.LINEAR, 0.5), 1e-9)
        assertTrue(TransitionVisibility.incoming(TransitionCatalog.Visibility.DIP, 0.5) < 0.5)
        assertFalse(TransitionCatalog.isLegacy("transition.push"))
        assertTrue(TransitionCatalog.isLegacy("transition.wipe"))
    }

    @Test
    fun `polygon position never exceeds 1 and reaches it for odd and even side counts`() {
        for (cells in listOf(3.0, 4.0, 5.0, 6.0, 7.0, 8.0)) {
            var maxPos = 0.0
            var step = 0
            while (step <= 50) {
                val v = step / 50.0
                for (w in 0..50) {
                    val pos = TransitionShapes.position(TransitionCatalog.Shape.POLYGON, v, w / 50.0, cells, 0.0)
                    assertTrue("cells=$cells ($v,${w / 50.0}) -> $pos", pos.isFinite() && pos in 0.0..1.0 + 1e-9)
                    if (pos > maxPos) maxPos = pos
                }
                step++
            }
            // The farthest corner sits exactly on 1: the reveal window covers the whole layer.
            assertEquals("cells=$cells", 1.0, maxPos, 1e-9)
        }
    }

    @Test
    fun `every position lies within the unit range for every shape`() {
        for (shape in TransitionCatalog.Shape.entries) {
            for (cells in listOf(1.0, 3.0, 8.0)) {
                for (i in 0..40) for (j in 0..40) {
                    val pos = TransitionShapes.position(shape, i / 40.0, j / 40.0, cells, 45.0)
                    assertTrue("$shape cells=$cells ($i,$j) -> $pos", pos.isFinite() && pos in 0.0..1.0 + 1e-6)
                }
            }
        }
    }
}
