package app.clipforge.core.model.rendering

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cutout background image: placement (fit / fill), pan and zoom, and the persisted fields. */
class BackgroundImageTest {

    @Test
    fun `a cover image fills a layer of another aspect and crops the excess`() {
        // 16:9 layer, 4:3 image: the image's full width is used, its height is cropped.
        val (u0, v0, in0) = BackgroundRemoval.backgroundUv(0.0, 0.0, 16.0 / 9.0, 4.0 / 3.0, BackgroundRemoval.FIT_COVER, 1.0, 0.0, 0.0)
        assertTrue(in0)
        assertEquals(0.0, u0, 1e-9)
        assertEquals(0.125, v0, 1e-9)
        val (u1, v1, in1) = BackgroundRemoval.backgroundUv(1.0, 1.0, 16.0 / 9.0, 4.0 / 3.0, BackgroundRemoval.FIT_COVER, 1.0, 0.0, 0.0)
        assertTrue(in1)
        assertEquals(1.0, u1, 1e-9)
        assertEquals(0.875, v1, 1e-9)
    }

    @Test
    fun `a fitting image leaves the layer empty where the image does not reach`() {
        // 16:9 layer, 4:3 image: the layer's sides lie outside the image.
        val (_, _, left) = BackgroundRemoval.backgroundUv(0.0, 0.5, 16.0 / 9.0, 4.0 / 3.0, BackgroundRemoval.FIT_CONTAIN, 1.0, 0.0, 0.0)
        assertFalse(left)
        val (cu, cv, centre) = BackgroundRemoval.backgroundUv(0.5, 0.5, 16.0 / 9.0, 4.0 / 3.0, BackgroundRemoval.FIT_CONTAIN, 1.0, 0.0, 0.0)
        assertTrue(centre)
        assertEquals(0.5, cu, 1e-9)
        assertEquals(0.5, cv, 1e-9)
    }

    @Test
    fun `zoom narrows the window and pan shifts it`() {
        val layerAspect = 1.0
        val imageAspect = 1.0
        val (u, _, _) = BackgroundRemoval.backgroundUv(1.0, 0.5, layerAspect, imageAspect, BackgroundRemoval.FIT_COVER, 2.0, 0.0, 0.0)
        assertEquals(0.75, u, 1e-9)
        val (pu, _, _) = BackgroundRemoval.backgroundUv(0.5, 0.5, layerAspect, imageAspect, BackgroundRemoval.FIT_COVER, 1.0, 1.0, 0.0)
        assertEquals(1.0, pu, 1e-9)
        // Out-of-range settings are clamped.
        val (zu, _, _) = BackgroundRemoval.backgroundUv(0.0, 0.5, layerAspect, imageAspect, BackgroundRemoval.FIT_COVER, 99.0, 0.0, 0.0)
        assertEquals(0.5 - 0.5 / 4.0, zu, 1e-9)
    }

    @Test
    fun `the background image fields decode with defaults for older projects`() {
        val old = BackgroundRemoval.decode(Json.parseToJsonElement("{}"))!!
        assertNull(old.backgroundSourceId)
        assertEquals(BackgroundRemoval.FIT_COVER, old.backgroundFit)
        assertEquals(1.0, old.backgroundZoom, 0.0)
        val full = BackgroundRemoval.decode(
            Json.parseToJsonElement(
                """{"replacement":"image","backgroundSourceId":"img-7","backgroundFit":"fit","backgroundPanX":-0.5,"backgroundZoom":2.5}""",
            ),
        )!!
        assertEquals(BackgroundRemoval.REPLACE_IMAGE, full.replacement)
        assertEquals("img-7", full.backgroundSourceId)
        assertEquals(BackgroundRemoval.FIT_CONTAIN, full.backgroundFit)
        assertEquals(-0.5, full.backgroundPanX, 0.0)
        assertEquals(2.5, full.backgroundZoom, 0.0)
        // The image mode is the fourth uniform mode, after transparent / color / blur.
        assertEquals(3, BackgroundRemoval.replacementIndex(full))
    }
}
