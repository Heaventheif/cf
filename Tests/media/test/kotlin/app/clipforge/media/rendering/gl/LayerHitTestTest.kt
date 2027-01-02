package app.clipforge.media.rendering.gl

import org.junit.Assert.assertEquals
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.media.rendering.RenderScene
import org.junit.Assert.assertNull
import org.junit.Test

/** The inverse of the composition quad placement: preview point -> source coordinates. */
class LayerHitTestTest {

    private val base = TestProjects.sampleProject().let { RenderScene.buildAt(it, 0L).single() }

    private fun layer(left: Float = 0f, top: Float = 0f, right: Float = 1f, bottom: Float = 1f, rotation: Float = 0f, crop: FloatArray = floatArrayOf(0f, 0f, 1f, 1f)) =
        base.copy(
            rect = RenderScene.Rect(left, top, right, bottom),
            transform = base.transform.copy(rotationDegrees = rotation.toDouble()),
            cropLeft = crop[0], cropTop = crop[1], cropRight = crop[2], cropBottom = crop[3],
        )

    private fun hit(x: Float, y: Float, rotation: Float = 0f, crop: FloatArray = floatArrayOf(0f, 0f, 1f, 1f), aspect: Float = 16f / 9f) =
        LayerHitTest.sourceUvAt(layer(rotation = rotation, crop = crop), x, y, aspect)

    @Test
    fun `a full-canvas layer maps the canvas point onto the same source point`() {
        assertEquals(0.5f to 0.5f, hit(0.5f, 0.5f))
        assertEquals(0.25f to 0.25f, hit(0.25f, 0.25f))
        // v is measured from the TOP of the source: the canvas top maps to the source top.
        assertEquals(0.5f to 0f, hit(0.5f, 0f))
        assertEquals(0.5f to 1f, hit(0.5f, 1f))
    }

    @Test
    fun `a smaller layer is hit inside its rect only`() {
        val uv = LayerHitTest.sourceUvAt(layer(0.5f, 0.25f, 1f, 0.75f), 0.75f, 0.5f, aspect = 1f)!!
        assertEquals(0.5f, uv.first, 1e-5f)
        assertEquals(0.5f, uv.second, 1e-5f)
        assertNull(LayerHitTest.sourceUvAt(layer(0.5f, 0.25f, 1f, 0.75f), 0.25f, 0.5f, 1f))
    }

    @Test
    fun `the crop window shifts the sampled source coordinates`() {
        // The right half of the source fills the layer: the layer's left edge is the crop's left.
        val uv = hit(0.25f, 0.5f, crop = floatArrayOf(0.5f, 0f, 1f, 1f))!!
        assertEquals(0.625f, uv.first, 1e-5f)
        assertEquals(0.5f, uv.second, 1e-5f)
    }

    @Test
    fun `a quarter turn is undone on a square canvas`() {
        // Rotating the layer by 90 degrees moves its top edge to the right of the canvas.
        val uv = hit(1f, 0.5f, rotation = 90f, aspect = 1f)!!
        assertEquals(0.5f, uv.first, 1e-4f)
        assertEquals(0f, uv.second, 1e-3f)
    }

    @Test
    fun `a degenerate rect is never hit`() {
        assertNull(LayerHitTest.sourceUvAt(layer(0.5f, 0f, 0.5f, 1f), 0.5f, 0.5f, 1f))
    }
}
