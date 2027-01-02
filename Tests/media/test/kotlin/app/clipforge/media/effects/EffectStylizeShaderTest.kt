package app.clipforge.media.effects

import app.clipforge.core.model.feature.EffectParameterSchema
import app.clipforge.core.model.project.EffectInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The 2026-12-31 stylize family rides the same splice path as every catalog effect: one braced
 * body + one intensity uniform per effect, no uniforms or alpha writes of its own, and the clip
 * clock read only by the two animated bodies.
 */
class EffectStylizeShaderTest {

    private fun effect(typeId: String) =
        EffectInstance(id = "e", typeId = typeId, parameters = mapOf("intensity" to 0.5))

    @Test
    fun `every stylize body splices with its single intensity uniform`() {
        assertTrue(EffectStylizeShaders.bodies.size >= 19)
        for (typeId in EffectStylizeShaders.bodies.keys) {
            val gen = EffectShaders.generate(listOf(effect(typeId)))
            assertTrue("$typeId has an empty body", gen.body.isNotBlank())
            assertEquals("$typeId: braces balance", 0, gen.body.count { it == '{' } - gen.body.count { it == '}' })
            assertTrue("$typeId body misses uEff0", gen.body.contains("uEff0"))
            assertTrue("$typeId declarations miss uEff0", gen.declarations.contains("uniform float uEff0;"))
            assertEquals("$typeId uEff0 once", 1, Regex("uniform float uEff0;").findAll(gen.declarations).count())
            assertEquals("$typeId: one uniform value", 1, EffectShaders.uniformValues(listOf(effect(typeId))).size)
        }
    }

    @Test
    fun `every stylize id is a STYLIZE schema effect`() {
        for (typeId in EffectStylizeShaders.bodies.keys) {
            val spec = EffectParameterSchema.specFor(typeId)
            assertNotNull("$typeId is not in the schema", spec)
            assertEquals("$typeId category", EffectParameterSchema.Category.STYLIZE, spec!!.category)
        }
    }

    @Test
    fun `only the animated stylize bodies read the clip clock`() {
        val animated = setOf("effect.radiallight", "effect.kaleidoscope.advanced")
        for (typeId in EffectStylizeShaders.bodies.keys) {
            val body = EffectShaders.generate(listOf(effect(typeId))).body
            assertEquals("$typeId uClipTime", typeId in animated, body.contains("uClipTime"))
        }
        assertTrue(EffectStylizeShaders.bodies.keys.containsAll(animated))
    }

    @Test
    fun `stylize bodies declare no uniforms, discard nothing and never write alpha`() {
        for (typeId in EffectStylizeShaders.bodies.keys) {
            val body = EffectShaders.generate(listOf(effect(typeId))).body
            assertFalse("$typeId declares a uniform", body.contains("uniform "))
            assertFalse("$typeId discards", body.contains("discard"))
            assertFalse("$typeId writes alpha", body.contains("color.a") || body.contains("src.a"))
            // Every body reads its intensity through the 0..1 clamp, so 0 is the identity.
            assertTrue("$typeId does not clamp its intensity", body.contains("clamp(uEff0, 0.0, 1.0)"))
        }
    }

    @Test
    fun `two stylize effects in a chain keep their own uniforms and helpers once`() {
        val two = EffectShaders.generate(listOf(effect("effect.star"), effect("effect.style.hdr")))
        assertTrue(two.declarations.contains("uniform float uEff0;"))
        assertTrue(two.declarations.contains("uniform float uEff1;"))
        assertEquals(1, Regex("float epLuma\\(").findAll(two.declarations).count())
        assertEquals(1, Regex("uniform vec2 uTexelStep;").findAll(two.declarations).count())
        assertEquals(0, two.body.count { it == '{' } - two.body.count { it == '}' })
    }
}
