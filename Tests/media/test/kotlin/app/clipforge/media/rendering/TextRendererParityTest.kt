package app.clipforge.media.rendering

import androidx.test.core.app.ApplicationProvider
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The selection frame ([TextRenderer.measureBounds]) must describe the text the picture shows
 * ([TextRenderer.render]): text taller than the canvas is shrunk in BOTH, so the frame shrinks
 * with it instead of covering the whole canvas.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TextRendererParityTest {

    private val renderer = TextRenderer(ApplicationProvider.getApplicationContext())

    private fun clip(text: String, sizeSp: Float = 18f): TextClip =
        TextClip(id = "t-1", trackId = "track-1", text = text, style = TextStyle(fontSizeSp = sizeSp))

    @Test
    fun `text taller than the canvas is shrunk for the frame and the bitmap alike`() {
        val width = 1280
        val height = 240
        val longText = (1..40).joinToString(" ") { "line$it" }
        val bounds = renderer.measureBounds(clip(longText), width, height, isSubtitle = false)
        assertNotNull(bounds)
        val frameHeight = bounds!![3] - bounds[1]
        // Unshrunk, forty words at 18 sp wrap to far more than 240 px; the frame would then be
        // clamped to the whole canvas. Shrunk, it is a band inside it.
        assertTrue("frame height fraction $frameHeight", frameHeight < 0.9f)
        // Shrinking the font also reduces the wrapping, so the band is far smaller than the canvas.
        assertTrue("frame height fraction $frameHeight", frameHeight > 0.05f)
        val bitmap = renderer.render(clip(longText), width, height)
        assertNotNull(bitmap)
        assertEquals("the shrunk text never grows the bitmap past the canvas", height, bitmap!!.height)
    }

    @Test
    fun `text that fits keeps its natural frame`() {
        val bounds = renderer.measureBounds(clip("short"), 1280, 720, isSubtitle = false)
        assertNotNull(bounds)
        val frameHeight = bounds!![3] - bounds[1]
        assertTrue("frame height fraction $frameHeight", frameHeight < 0.5f)
        assertTrue(bounds[1] >= 0f && bounds[3] <= 1f && bounds[0] >= 0f && bounds[2] <= 1f)
    }
}
