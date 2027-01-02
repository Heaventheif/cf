package app.clipforge.media.effects

import app.clipforge.core.model.feature.EffectParameterSchema
import app.clipforge.core.model.project.EffectInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The effect catalog rides the SAME splice path as the original effects: one body + one
 * intensity uniform per effect, helper declarations once per program, kernels declare the texel
 * step, and the Transformer export routes every catalog effect through that very shader.
 */
class EffectShaderCatalogTest {

    private fun effect(typeId: String, intensity: Double = 0.5) =
        EffectInstance(id = "e-$typeId", typeId = typeId, parameters = mapOf("intensity" to intensity))

    @Test
    fun `every catalog id renders a body with its intensity uniform`() {
        assertTrue(EffectShaderCatalog.typeIds.size >= 40)
        for (typeId in EffectShaderCatalog.typeIds) {
            assertTrue(typeId, EffectShaders.supports(typeId))
            val gen = EffectShaders.generate(listOf(effect(typeId)))
            assertTrue("$typeId has an empty body", gen.body.isNotBlank())
            assertTrue("$typeId misses uEff0", gen.declarations.contains("uniform float uEff0;"))
            assertEquals("$typeId uEff0 once", 1, Regex("uniform float uEff0;").findAll(gen.declarations).count())
            assertEquals("$typeId helpers once", 1, Regex("float epLuma\\(").findAll(gen.declarations).count())
            assertEquals("$typeId texel step once", 1, Regex("uniform vec2 uTexelStep;").findAll(gen.declarations).count())
            assertEquals(
                "$typeId: one uniform value per schema parameter",
                EffectParameterSchema.specFor(typeId)!!.params.size,
                EffectShaders.uniformValues(listOf(effect(typeId))).size,
            )
            assertEquals("$typeId: braces balance", 0, gen.body.count { it == '{' } - gen.body.count { it == '}' })
        }
    }

    @Test
    fun `kernel effects sample neighbors and point effects do not`() {
        for (typeId in EffectShaderCatalog.typeIds) {
            val body = EffectShaders.generate(listOf(effect(typeId))).body
            if (typeId in EffectParameterSchema.pointColorTypeIds) {
                assertFalse("$typeId is point-color but steps texels", body.contains("uTexelStep"))
                assertFalse("$typeId is point-color but samples", body.contains("texture(uTexture"))
            }
        }
        // A kernel chain declares the shared helpers and the texel step exactly once.
        val two = EffectShaders.generate(
            listOf(effect("effect.glow"), effect("effect.sketch")),
        )
        assertEquals(1, Regex("uniform vec2 uTexelStep;").findAll(two.declarations).count())
        assertEquals(1, Regex("float epLuma\\(").findAll(two.declarations).count())
        assertTrue(two.declarations.contains("uniform float uEff0;"))
        assertTrue(two.declarations.contains("uniform float uEff1;"))
    }

    @Test
    fun `geometry effects resample the source`() {
        for (typeId in listOf("effect.pixelate", "effect.fisheye", "effect.swirl", "effect.mirror", "effect.crt")) {
            val body = EffectShaders.generate(listOf(effect(typeId))).body
            assertTrue("$typeId must resample", body.contains("texture(uTexture"))
        }
    }

    @Test
    fun `looks are baked from the shared recipe`() {
        val noir = EffectShaders.generate(listOf(effect("effect.look.noir"))).body
        // EffectLooks.lookFor("effect.look.noir").saturation == -1.0 lands in the GLSL.
        assertTrue(noir.contains("-1.000000 * i"))
        val golden = EffectShaders.generate(listOf(effect("effect.look.goldenhour"))).body
        assertTrue(golden.contains("0.150000 * i"))   // saturation lift of the recipe
    }

    @Test
    fun `catalog effects export through the same shader`() {
        val fx = effect("effect.look.tealorange", 1.0)
        val custom = CustomShaderEffect.forChain(listOf(fx, effect("effect.glow")))
        assertNotNull(custom)
        val text = custom!!.fragmentShaderFor()
        assertTrue(text.contains(EffectShaders.generate(listOf(fx, effect("effect.glow"))).body))
        // Stock effects never ride the custom shader.
        assertNull(CustomShaderEffect.forChain(listOf(effect("effect.brightness"))))
    }

    @Test
    fun `order capability treats catalog effects as the shader family`() {
        // Stock first, shader family after: expressible.
        assertTrue(
            EffectTranslation.canTranslateInOrder(
                listOf(effect("effect.brightness"), effect("effect.glow"), effect("effect.look.noir")),
            ),
        )
        // A stock effect AFTER the shader family is not expressible by the Transformer.
        assertFalse(
            EffectTranslation.canTranslateInOrder(listOf(effect("effect.glow"), effect("effect.contrast"))),
        )
    }

    @Test
    fun `unknown ids still pass through untouched`() {
        val gen = EffectShaders.generate(listOf(effect("effect.hologram")))
        assertEquals("", gen.body)
        assertNull(EffectShaderCatalog.entryFor("effect.hologram", 0))
        assertFalse(EffectShaders.supports("effect.hologram"))
    }
}
