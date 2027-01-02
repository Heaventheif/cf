package app.clipforge.core.model.rendering

import app.clipforge.core.model.effects.ColorSpaces
import app.clipforge.core.model.effects.EffectColorGradeMath
import app.clipforge.core.model.effects.EffectHueGradeMath
import app.clipforge.core.model.effects.EffectPixelMath
import app.clipforge.core.model.feature.EffectParameterSchema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The CPU twins of the multi-parameter color effects (EffectColorGradeMath). */
class EffectColorGradeMathTest {

    private val graded = listOf(
        "effect.levels", "effect.curves.master", "effect.curves.rgb", "effect.whitebalance",
        "effect.colorbalance", "effect.splittone", "effect.selectivecolor", "effect.hsl",
        "effect.colorisolation", "effect.colorreplace", "effect.look.filmemulation", "effect.look.portra",
    )

    @Test
    fun `every graded effect is a point-color effect with a twin that is the identity at zero`() {
        for (id in graded) {
            assertTrue(id, id in EffectParameterSchema.pointColorTypeIds)
            val out = EffectPixelMath.apply(id, 0.2f, 0.5f, 0.8f, 0.0)!!
            assertEquals("$id r", 0.2f, out.r, 1e-6f)
            assertEquals("$id g", 0.5f, out.g, 1e-6f)
            assertEquals("$id b", 0.8f, out.b, 1e-6f)
        }
        assertNull(EffectPixelMath.apply("effect.nope", 0.2f, 0.5f, 0.8f, 1.0))
    }

    @Test
    fun `results stay inside the unit range at full intensity with extreme parameters`() {
        for (id in graded) {
            val spec = EffectParameterSchema.specFor(id)!!
            for (extreme in listOf(-1.0, 1.0)) {
                val params = spec.params.associate {
                    it.key to if (it.key == "intensity") 1.0 else extreme.coerceIn(it.min, it.max)
                }
                val out = EffectPixelMath.apply(id, 0.0f, 0.5f, 1.0f, 1.0, params)!!
                listOf(out.r, out.g, out.b).forEach { assertTrue("$id $it", it in 0f..1f) }
            }
        }
    }

    @Test
    fun `levels remap the black and white points`() {
        val out = EffectColorGradeMath.levels(floatArrayOf(0.1f, 0.6f, 0.95f), 1.0, 0.2, 0.9, 1.0)
        assertEquals(0f, out[0], 1e-6f)
        assertEquals(1f, out[2], 1e-6f)
        assertEquals((0.6 - 0.2) / 0.7, out[1].toDouble(), 1e-5)
    }

    @Test
    fun `curves lift raises shadows and gain lifts highlights`() {
        val dark = floatArrayOf(0.1f, 0.1f, 0.1f)
        assertTrue(EffectColorGradeMath.curvesMaster(dark, 1.0, 1.0, 1.0, 0.0)[0] > 0.1f)
        assertTrue(EffectColorGradeMath.curvesMaster(dark, 1.0, 0.0, 1.0, 1.0)[0] > 0.1f)
        val onlyRed = EffectColorGradeMath.curvesRgb(floatArrayOf(0.5f, 0.5f, 0.5f), 1.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        assertTrue(onlyRed[0] > onlyRed[1])
    }

    @Test
    fun `white balance warms and cools`() {
        val gray = floatArrayOf(0.5f, 0.5f, 0.5f)
        val warm = EffectColorGradeMath.whiteBalance(gray, 1.0, 1.0, 0.0)
        assertTrue(warm[0] > warm[2])
        val cool = EffectColorGradeMath.whiteBalance(gray, 1.0, -1.0, 0.0)
        assertTrue(cool[0] < cool[2])
    }

    @Test
    fun `hsv round-trips`() {
        val colors = listOf(
            floatArrayOf(0.2f, 0.5f, 0.8f), floatArrayOf(1f, 0f, 0f),
            floatArrayOf(0f, 0f, 0f), floatArrayOf(0.3f, 0.3f, 0.3f),
        )
        for (c in colors) {
            val back = ColorSpaces.rgb(ColorSpaces.hsv(c))
            for (i in 0..2) assertEquals(c[i], back[i], 1e-5f)
        }
    }

    @Test
    fun `color isolation keeps the selected hue and drains the others`() {
        val red = floatArrayOf(0.8f, 0.1f, 0.1f)
        val kept = EffectHueGradeMath.colorIsolation(red, 1.0, 0.0, 0.1)
        assertNotEquals(kept[0], kept[1], 1e-3f)
        val drained = EffectHueGradeMath.colorIsolation(red, 1.0, 0.33, 0.1)
        assertEquals(drained[0], drained[1], 1e-4f)
        assertEquals(drained[1], drained[2], 1e-4f)
    }

    @Test
    fun `color replace moves the hue inside the range only`() {
        val red = floatArrayOf(0.8f, 0.1f, 0.1f)
        val moved = EffectHueGradeMath.colorReplace(red, 1.0, 0.0, 0.66, 0.1)
        assertTrue(moved[2] > moved[0])
        val untouched = EffectHueGradeMath.colorReplace(floatArrayOf(0.1f, 0.8f, 0.1f), 1.0, 0.0, 0.66, 0.1)
        assertTrue(untouched[1] > untouched[0] && untouched[1] > untouched[2])
    }

    @Test
    fun `the dispatcher resolves extra parameters and defaults absent ones`() {
        val explicit = EffectPixelMath.apply("effect.levels", 0.5f, 0.5f, 0.5f, 1.0, mapOf("black" to 0.5))!!
        assertEquals(0f, explicit.r, 1e-4f)        // black point 0.5 maps 0.5 to black
        val defaulted = EffectPixelMath.apply("effect.levels", 0.5f, 0.5f, 0.5f, 1.0, emptyMap())!!
        assertEquals(0.5f, defaulted.r, 1e-4f)
    }
}
