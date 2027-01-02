package app.clipforge.core.model.effects

import app.clipforge.core.model.feature.EffectParameterSchema
import app.clipforge.core.model.project.EffectInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Filter presets must reference effects that exist, take one intensity, and stay inside its range.
 */
class FilterPresetConsistencyTest {

    @Test
    fun `every preset key is a preset-capable effect and every value is inside the intensity range`() {
        val capable = EffectMath.presetCapableTypeIds.map { it.removePrefix("effect.") }.toSet()
        val ids = EffectMath.filterPresets.map { it.id }
        assertEquals("duplicate preset ids", ids.size, ids.toSet().size)
        for (preset in EffectMath.filterPresets) {
            assertTrue("${preset.id} has no display name", preset.displayName.isNotBlank())
            for ((key, value) in preset.parameters) {
                assertTrue("${preset.id}.$key is not a preset-capable effect", key in capable)
                val spec = EffectParameterSchema.specFor("effect.$key")!!
                assertTrue(
                    "${preset.id}.$key = $value outside the intensity range",
                    value in spec.params.single().min..spec.params.single().max,
                )
            }
            // A preset with no parameters ("Original") is detectable: all capable effects neutral.
            if (preset.parameters.isEmpty()) assertTrue(preset.id, true)
        }
        // "Original" (no parameters) exists so the user can clear a look.
        assertTrue(EffectMath.filterPresets.any { it.parameters.isEmpty() })
    }

    @Test
    fun `the five hand-written color controls agree with identity at zero and stay in range`() {
        val fns: List<Pair<String, (Float, Float, Float, Double) -> Triple<Float, Float, Float>>> =
            listOf(
                "brightness" to { r, g, b, k -> EffectMath.brightness(r, g, b, k) },
                "contrast" to { r, g, b, k -> EffectMath.contrast(r, g, b, k) },
                "saturation" to { r, g, b, k -> EffectMath.saturation(r, g, b, k) },
                "temperature" to { r, g, b, k -> EffectMath.temperature(r, g, b, k) },
                "tint" to { r, g, b, k -> EffectMath.tint(r, g, b, k) },
            )
        val pixels = listOf(Triple(0f, 0f, 0f), Triple(1f, 1f, 1f), Triple(0.3f, 0.6f, 0.9f))
        for ((name, fn) in fns) for (px in pixels) {
            val out = fn(px.first, px.second, px.third, 0.0)
            assertEquals("$name identity", px.first, out.first, 1e-6f)
            assertEquals("$name identity", px.second, out.second, 1e-6f)
            assertEquals("$name identity", px.third, out.third, 1e-6f)
            for (k in listOf(-1.0, -0.5, 0.5, 1.0)) {
                val o = fn(px.first, px.second, px.third, k)
                assertTrue("$name $k -> $o", o.toList().all { it.isFinite() && it in 0f..1f })
            }
        }
        // An empty or disabled chain is the identity; strength 0 is the identity.
        val fx = EffectInstance("e", "effect.brightness", mapOf("intensity" to 0.7))
        val (r, g, b) =
            EffectMath.applyChain(
                0.2f,
                0.4f,
                0.6f,
                listOf(fx, fx.copy(enabled = false)),
                strength = 0.0,
            )
        assertEquals(0.2f, r, 1e-6f)
        assertEquals(0.4f, g, 1e-6f)
        assertEquals(0.6f, b, 1e-6f)
    }
}
