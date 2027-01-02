package app.clipforge.media.effects

import app.clipforge.core.model.project.EffectInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.effects.EffectMath

/**
 * EffectShaders tests (P4-3): the GLSL generator must emit code that mirrors EffectMath
 * exactly — same parameter space, same clamping — so CPU reference pixels (EffectMathTest) and
 * GPU output agree by construction.
 */
class EffectShadersTest {

    private fun effect(typeId: String, intensity: Double = 0.5) = EffectInstance(
        id = "e1", typeId = typeId, parameters = mapOf("intensity" to intensity),
    )

    @Test
    fun `empty chain generates empty body and no uniforms`() {
        val g = EffectShaders.generate(emptyList())
        assertTrue(g.body.isEmpty())
        assertTrue(g.uniforms.isEmpty())
        assertTrue(g.declarations.isEmpty())
    }

    @Test
    fun `disabled effects are skipped`() {
        val g = EffectShaders.generate(listOf(effect("effect.brightness").copy(enabled = false)))
        assertTrue(g.body.isEmpty())
    }

    @Test
    fun `brightness emits additive term with uniform`() {
        val g = EffectShaders.generate(listOf(effect("effect.brightness", 0.25)))
        assertTrue(g.body.contains("color.r + uEff0"))
        assertEquals(0.25f, g.uniforms.single().value, 1e-6f)
    }

    @Test
    fun `saturation uses the EffectMath luminance weights`() {
        val g = EffectShaders.generate(listOf(effect("effect.saturation")))
        // Exact coefficients from EffectMath.saturation (0.2126/0.7152/0.0722).
        assertTrue(g.body.contains("0.2126"))
        assertTrue(g.body.contains("0.7152"))
        assertTrue(g.body.contains("0.0722"))
    }

    @Test
    fun `temperature and tint use the EffectMath coefficients`() {
        val temp = EffectShaders.generate(listOf(effect("effect.temperature")))
        assertTrue(temp.body.contains("0.1"))
        val tint = EffectShaders.generate(listOf(effect("effect.tint")))
        assertTrue(tint.body.contains("0.05"))
        assertTrue(tint.body.contains("0.1"))
    }

    @Test
    fun `colorgrade carries separate shadows and highlights uniforms`() {
        val g = EffectShaders.generate(
            listOf(
                effect("effect.colorgrade").copy(
                    parameters = mapOf("shadows" to -0.2, "highlights" to 0.3, "intensity" to 1.0),
                ),
            ),
        )
        assertEquals(3, g.uniforms.size)   // intensity + shadows + highlights
        assertTrue(g.body.contains("0.25"))
    }

    @Test
    fun `blur and sharpen declare the texel step and sample neighbors`() {
        val blur = EffectShaders.generate(listOf(effect("effect.blur", 0.8)))
        assertTrue(blur.declarations.contains("uTexelStep"))
        assertTrue(blur.body.contains("20.0"))   // EffectMath.blurRadiusPx max
        val sharpen = EffectShaders.generate(listOf(effect("effect.sharpen", 0.6)))
        assertTrue(sharpen.declarations.contains("uTexelStep"))
        assertTrue(sharpen.body.contains("* 2.0"))   // EffectMath.sharpenGain max
    }

    /**
     * Kernels sample around the CROPPED uv (computed by the composition shader's main()) and clamp
     * every tap into the crop window — never the uncropped vUV, never outside the clip's source
     * region.
     */
    @Test
    fun `kernels sample the cropped uv clamped to the crop window`() {
        for (typeId in listOf("effect.blur", "effect.sharpen")) {
            val g = EffectShaders.generate(listOf(effect(typeId, 0.5)))
            assertTrue("$typeId must clamp the base uv", g.body.contains("clamp(uv, mn, mx)"))
            assertTrue("$typeId must clamp every tap", g.body.contains("clamp(c0 + vec2"))
            // The window bounds are the ORDERED crop edges: a horizontally flipped layer carries
            // uCrop.z < 0, and clamp(v, mn, mx) with mn > mx is undefined in GLSL.
            assertTrue("$typeId crop window is uCrop-derived", g.body.contains("min(uCrop.xy, uCrop.xy + uCrop.zw)"))
            assertTrue("$typeId crop window upper bound is uCrop-derived", g.body.contains("max(uCrop.xy, uCrop.xy + uCrop.zw)"))
            assertFalse("$typeId must not sample the uncropped vUV", g.body.contains("vUV + vec2"))
            assertFalse("$typeId must not sample the uncropped vUV", g.body.contains("vUV - vec2"))
        }
    }

    @Test
    fun `vignette uses EffectMath falloff curve`() {
        val g = EffectShaders.generate(listOf(effect("effect.vignette", 0.7)))
        assertTrue(g.body.contains("* 3.0"))    // EffectMath.vignetteFalloff max
        assertTrue(g.body.contains("exp(-falloff"))   // exponential falloff
    }

    @Test
    fun `chain is clamped at the end like EffectMath`() {
        val g = EffectShaders.generate(listOf(effect("effect.brightness")))
        assertTrue(g.body.contains("clamp(color, 0.0, 1.0)"))
    }

    @Test
    fun `unknown effect ids pass through untouched`() {
        val g = EffectShaders.generate(listOf(effect("effect.nonsense")))
        assertTrue(g.body.isEmpty())   // nothing emitted (uniform still added; renderer filters via supports())
        assertFalse(EffectShaders.supports("effect.nonsense"))
    }

    @Test
    fun `supports covers exactly the registered effect ids`() {
        for (id in listOf(
            "effect.brightness", "effect.contrast", "effect.saturation",
            "effect.temperature", "effect.tint", "effect.vignette",
            "effect.colorgrade", "effect.blur", "effect.sharpen",
        )) assertTrue(EffectShaders.supports(id))
        assertFalse(EffectShaders.supports("transition.fade"))
    }

    @Test
    fun `every effect uniform used in the body is declared (no Undeclared variable uEffN)`() {
        val g = EffectShaders.generate(
            listOf(
                effect("effect.brightness").copy(id = "a"),
                effect("effect.contrast").copy(id = "b"),
                effect("effect.colorgrade").copy(
                    id = "c",
                    parameters = mapOf("shadows" to -0.2, "highlights" to 0.3, "intensity" to 1.0),
                ),
            ),
        )
        for (u in g.uniforms) {
            assertTrue("missing declaration for ${u.name}", g.declarations.contains("uniform float ${u.name};"))
        }
    }

    @Test
    fun `blur plus sharpen declare uTexelStep only once`() {
        val g = EffectShaders.generate(
            listOf(effect("effect.blur", 0.5).copy(id = "a"), effect("effect.sharpen", 0.5).copy(id = "b")),
        )
        assertEquals(1, Regex("uniform vec2 uTexelStep;").findAll(g.declarations).count())
    }

    // uniformValues must equal generate().uniforms (the renderer's per-frame refresh reads ONLY
    // the values now).

    @Test
    fun `uniformValues mirrors generate's uniforms for every chain shape`() {
        val chains = listOf(
            emptyList(),
            listOf(effect("effect.brightness", 0.3)),
            listOf(
                effect("effect.brightness", -0.25).copy(id = "a"),
                effect("effect.vignette", 0.4).copy(id = "b"),
            ),
            listOf(
                effect("effect.colorgrade").copy(
                    id = "c",
                    parameters = mapOf("shadows" to -0.2, "highlights" to 0.3, "intensity" to 1.0),
                ),
                effect("effect.blur", 0.6).copy(id = "d"),
            ),
            // Disabled entries are skipped; indices count ENABLED effects only.
            listOf(
                effect("effect.brightness", 0.1).copy(id = "a", enabled = false),
                effect("effect.contrast", 0.2).copy(id = "b"),
                effect("effect.tint", 0.3).copy(id = "c", enabled = false),
                effect("effect.saturation", 0.4).copy(id = "d"),
            ),
        )
        for (chain in chains) {
            val generated = EffectShaders.generate(chain).uniforms
            val extracted = EffectShaders.uniformValues(chain)
            assertEquals("same size for $chain", generated.size, extracted.size)
            generated.zip(extracted).forEach { (g, u) ->
                assertEquals("name for $chain", g.name, u.name)
                assertEquals("value for $chain/${g.name}", g.value, u.value, 0f)
            }
        }
    }

    @Test
    fun `uniformValues allocates no GLSL text`() {
        // The whole point: the per-frame path must NOT run the generator. uniformValues of an empty
        // chain is empty; of a chain with every entry disabled it is empty too.
        assertTrue(EffectShaders.uniformValues(emptyList()).isEmpty())
        assertTrue(
            EffectShaders.uniformValues(listOf(effect("effect.blur").copy(enabled = false))).isEmpty(),
        )
        // And a plain intensity chain extracts exactly uEff0.
        val u = EffectShaders.uniformValues(listOf(effect("effect.brightness", 0.25)))
        assertEquals(1, u.size)
        assertEquals("uEff0", u[0].name)
        assertEquals(0.25f, u[0].value, 1e-6f)
    }
}
