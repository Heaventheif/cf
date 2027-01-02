package app.clipforge.media.effects

import app.clipforge.core.model.feature.EffectParameterSchema
import app.clipforge.core.model.project.EffectInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The second stylize extension: every id renders, animated bodies read the clip clock, parameters ride uniforms. */
class EffectExtraShaderTest {

    private val animated = setOf(
        "effect.style.glitch", "effect.style.nightvision", "effect.style.rainbow", "effect.style.huecycle",
    )

    private fun effect(typeId: String): EffectInstance {
        val params = EffectParameterSchema.specFor(typeId)!!.params.associate { it.key to it.default }
        return EffectInstance(id = "e", typeId = typeId, parameters = params + ("intensity" to 0.5))
    }

    @Test
    fun `every extra effect renders a balanced body with its intensity uniform`() {
        assertTrue(EffectExtraShaders.bodies.size >= 20)
        for ((typeId, _) in EffectExtraShaders.bodies) {
            val spec = EffectParameterSchema.specFor(typeId)
            assertTrue(typeId, spec != null)
            assertEquals(typeId, EffectParameterSchema.Category.STYLIZE, spec!!.category)
            val gen = EffectShaders.generate(listOf(effect(typeId)))
            assertTrue(typeId, gen.body.isNotEmpty())
            assertEquals(typeId, 0, gen.body.count { it == '{' } - gen.body.count { it == '}' })
            assertEquals(typeId, 1, Regex("uniform float uEff0;").findAll(gen.declarations).count())
            assertEquals(typeId, spec.params.size, EffectShaders.uniformValues(listOf(effect(typeId))).size)
            assertEquals(typeId, animated.contains(typeId), gen.body.contains("uClipTime"))
        }
    }

    @Test
    fun `multi-parameter effects declare one uniform per extra parameter`() {
        val gen = EffectShaders.generate(listOf(effect("effect.style.unsharp")))
        assertTrue(gen.declarations.contains("uniform float uEff0_radius;"))
        val frame = EffectShaders.generate(listOf(effect("effect.style.frame")))
        listOf("uEff0_red", "uEff0_green", "uEff0_blue").forEach { assertTrue(it, frame.declarations.contains("uniform float $it;")) }
    }

    @Test
    fun `new looks are point-color effects with a CPU twin`() {
        val looks = listOf(
            "effect.look.polaroid", "effect.look.lomo", "effect.look.pastel", "effect.look.cyberpunk",
            "effect.look.moonlight", "effect.look.sunset", "effect.look.velvet", "effect.look.antique",
        )
        for (id in looks) {
            assertTrue(id, id in EffectParameterSchema.pointColorTypeIds)
            val untouched = app.clipforge.core.model.effects.EffectPixelMath.apply(id, 0.2f, 0.5f, 0.8f, 0.0)!!
            assertEquals(id, 0.2f, untouched.r, 1e-6f)
            val full = app.clipforge.core.model.effects.EffectPixelMath.apply(id, 0.2f, 0.5f, 0.8f, 1.0)!!
            assertTrue(id, full.r != untouched.r || full.g != untouched.g || full.b != untouched.b)
        }
    }
}
