package app.clipforge.media.effects

import app.clipforge.core.model.project.EffectInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.effects.EffectMath

class EffectMathTest {

    @Test
    fun brightness_extremes() {
        // +1 lifts to white, −1 crushes to black.
        assertEquals(1f, EffectMath.brightness(0.5f, 0.5f, 0.5f, 1.0).first, 0.001f)
        assertEquals(0f, EffectMath.brightness(0.5f, 0.5f, 0.5f, -1.0).first, 0.001f)
        // 0 = identity.
        assertEquals(0.42f, EffectMath.brightness(0.42f, 0.42f, 0.42f, 0.0).first, 0.001f)
    }

    @Test
    fun contrast_pivotAtMidGray() {
        val (r, _, _) = EffectMath.contrast(0.5f, 0.5f, 0.5f, 0.5)
        assertEquals(0.5f, r, 0.001f)   // mid-gray unchanged
        val (bright, _, _) = EffectMath.contrast(0.8f, 0.8f, 0.8f, 0.5)
        assertTrue(bright > 0.8f)       // brighter than input
    }

    @Test
    fun saturation_fullDesaturateIsLuma() {
        val luma = 0.2126f * 0.9f + 0.7152f * 0.3f + 0.0722f * 0.1f
        val (r, g, b) = EffectMath.saturation(0.9f, 0.3f, 0.1f, -1.0)
        assertEquals(luma, r, 0.01f)
        assertEquals(luma, g, 0.01f)
        assertEquals(luma, b, 0.01f)
    }

    @Test
    fun temperature_warmShiftsRedUpBlueDown() {
        val (r, _, b) = EffectMath.temperature(0.5f, 0.5f, 0.5f, 1.0)
        assertTrue(r > 0.5f)
        assertTrue(b < 0.5f)
    }

    @Test
    fun tint_greenMagentaAxis() {
        val (_, g, _) = EffectMath.tint(0.5f, 0.5f, 0.5f, 1.0)
        assertTrue(g < 0.5f)   // magenta push reduces green
    }

    @Test
    fun chain_appliesInOrder_andIdentityWhenDisabled() {
        val effects = listOf(
            EffectInstance(id = "e1", typeId = "effect.brightness", parameters = mapOf("intensity" to 0.2)),
            EffectInstance(id = "e2", typeId = "effect.contrast", parameters = mapOf("intensity" to 0.1)),
            EffectInstance(id = "e3", typeId = "effect.brightness", parameters = mapOf("intensity" to 0.5), enabled = false),
        )
        val (r, g, b) = EffectMath.applyChain(0.5f, 0.5f, 0.5f, effects)
        assertTrue(r > 0.5f)   // brightness then contrast pushed it up
        assertEquals(r, g, 0.0001f)
        assertEquals(g, b, 0.0001f)
    }

    @Test
    fun strength_blendsTowardOriginal() {
        val effects = listOf(
            EffectInstance(id = "e1", typeId = "effect.saturation", parameters = mapOf("intensity" to -1.0)),
        )
        val full = EffectMath.applyChain(0.9f, 0.3f, 0.1f, effects, strength = 1.0)
        val half = EffectMath.applyChain(0.9f, 0.3f, 0.1f, effects, strength = 0.5)
        // Half strength keeps more of the original channel spread.
        assertTrue(kotlin.math.abs(full.first - full.third) < kotlin.math.abs(half.first - half.third))
    }

    @Test
    fun filterPresets_validParameterRanges() {
        for (preset in EffectMath.filterPresets) {
            for ((key, value) in preset.parameters) {
                // Every preset key addresses a real single-intensity effect and sits in its range.
                val spec = app.clipforge.core.model.feature.EffectParameterSchema.specFor("effect.$key")
                assertTrue("$preset.$key -> effect.$key is not a known effect", spec != null)
                assertTrue("$preset.$key is not preset capable", "effect.$key" in EffectMath.presetCapableTypeIds)
                val range = spec!!.params.first()
                assertTrue("$preset.$key out of range: $value", value in range.min..range.max)
            }
        }
    }
}
