package app.clipforge.media.effects

import app.clipforge.core.model.feature.EffectParameterSchema
import app.clipforge.core.model.project.EffectInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The blur and light extension families ride the same splice path as every catalog effect: one
 * braced body + one intensity uniform per effect, an extra uniform per extra schema parameter,
 * and every id defined exactly once in the schema under its family category.
 */
class EffectBlurLightShaderTest {

    private val families = listOf(
        EffectBlurShaders.bodies to EffectParameterSchema.Category.BLUR,
        EffectLightShaders.bodies to EffectParameterSchema.Category.LIGHT,
    )

    private val angled = setOf("effect.blur.motion", "effect.blur.directional")

    private fun effect(typeId: String, intensity: Double = 0.5) =
        EffectInstance(id = "e", typeId = typeId, parameters = mapOf("intensity" to intensity))

    @Test
    fun `every blur and light id renders a body with its intensity uniform`() {
        for ((bodies, _) in families) {
            assertTrue("a family without bodies", bodies.isNotEmpty())
            for (typeId in bodies.keys) {
                val gen = EffectShaders.generate(listOf(effect(typeId)))
                assertTrue("$typeId has an empty body", gen.body.isNotBlank())
                assertEquals("$typeId braces balance", 0, gen.body.count { it == '{' } - gen.body.count { it == '}' })
                assertTrue("$typeId misses uEff0", gen.body.contains("uEff0"))
                assertTrue("$typeId misses the uniform declaration", gen.declarations.contains("uniform float uEff0;"))
                assertEquals("$typeId uEff0 once", 1, Regex("uniform float uEff0;").findAll(gen.declarations).count())
                assertTrue("$typeId must read its intensity clamped to 0..1", gen.body.contains("clamp(uEff0, 0.0, 1.0)"))
                assertTrue("$typeId texel step once", 1 == Regex("uniform vec2 uTexelStep;").findAll(gen.declarations).count())
                assertEquals(
                    "$typeId: one uniform value per schema parameter",
                    EffectParameterSchema.specFor(typeId)!!.params.size,
                    EffectShaders.uniformValues(listOf(effect(typeId))).size,
                )
            }
        }
    }

    @Test
    fun `angle parameters ride their own uniform`() {
        for (typeId in angled) {
            val gen = EffectShaders.generate(listOf(effect(typeId)))
            assertTrue("$typeId misses its angle uniform", gen.body.contains("uEff0_angle"))
            assertTrue(gen.declarations.contains("uniform float uEff0_angle;"))
            assertEquals("$typeId angle uniform once", 1, Regex("uniform float uEff0_angle;").findAll(gen.declarations).count())
            val uniforms = EffectShaders.uniformValues(listOf(effect(typeId))).map { it.name }
            assertEquals(listOf("uEff0", "uEff0_angle"), uniforms)
        }
        // Every other body of the two families has the intensity as its only parameter.
        for ((bodies, _) in families) {
            for (typeId in bodies.keys - angled) {
                val uniforms = EffectShaders.uniformValues(listOf(effect(typeId))).map { it.name }
                assertEquals("$typeId uniforms", listOf("uEff0"), uniforms)
            }
        }
    }

    @Test
    fun `every family id is defined in the schema under its category`() {
        val schemaIds = EffectParameterSchema.all.map { it.typeId }
        for ((bodies, category) in families) {
            for (typeId in bodies.keys) {
                assertTrue("$typeId is missing from the schema", typeId in schemaIds)
                assertEquals("$typeId category", category, EffectParameterSchema.categoryOf(typeId))
            }
            // Completeness: no schema effect of the category is left without a body.
            val wanted = EffectParameterSchema.inCategory(category).map { it.typeId }.toSet()
            assertEquals("$category ids without a body", emptySet<String>(), wanted - bodies.keys)
            assertEquals("$category bodies without a schema entry", emptySet<String>(), bodies.keys - wanted)
        }
    }

    @Test
    fun `a blur and a light effect chain cleanly`() {
        val chain = listOf(effect("effect.blur.gaussian"), effect("effect.bloom"), effect("effect.blur.motion"))
        val gen = EffectShaders.generate(chain)
        assertTrue(gen.declarations.contains("uniform float uEff0;"))
        assertTrue(gen.declarations.contains("uniform float uEff1;"))
        assertTrue(gen.declarations.contains("uniform float uEff2;"))
        assertTrue(gen.declarations.contains("uniform float uEff2_angle;"))
        assertEquals(4, gen.uniforms.size)
        assertEquals(0, gen.body.count { it == '{' } - gen.body.count { it == '}' })
        assertEquals(1, Regex("float epLuma\\(").findAll(gen.declarations).count())
    }

    @Test
    fun `blur and light bodies never declare uniforms or write alpha`() {
        for ((bodies, _) in families) {
            for (typeId in bodies.keys) {
                val body = EffectShaders.generate(listOf(effect(typeId))).body
                for (forbidden in listOf("uniform ", "discard", "src.a", "gl_FragColor")) {
                    assertTrue("$typeId must not contain '$forbidden'", !body.contains(forbidden))
                }
            }
        }
    }
}
