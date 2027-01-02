package app.clipforge.media.effects

import app.clipforge.core.model.feature.EffectParameterSchema
import app.clipforge.core.model.project.EffectInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The distortion and retro families ride the same splice path as every catalog effect: one body,
 * one intensity uniform, no uniform or discard in the body, and only the animated bodies read
 * the clip clock.
 */
class EffectDistortRetroShaderTest {

    private val animated = setOf(
        // Distortion
        "effect.distort.ripple", "effect.distort.liquid", "effect.distort.heat",
        "effect.distort.turbulence", "effect.distort.wave", "effect.distort.rolling",
        // Retro
        "effect.vhs", "effect.tapenoise", "effect.filmdamage", "effect.filmscratch", "effect.filmdust",
        "effect.filmweave", "effect.filmjitter", "effect.filmburn", "effect.analognoise",
        "effect.tapetracking", "effect.interference", "effect.retrocam",
    )

    private fun generate(typeId: String): EffectShaders.GeneratedShader =
        EffectShaders.generate(
            listOf(EffectInstance(id = "e", typeId = typeId, parameters = mapOf("intensity" to 0.5))),
        )

    @Test
    fun `every distortion and retro id renders a splicable body with its intensity uniform`() {
        for (typeId in EffectDistortShaders.bodies.keys + EffectRetroShaders.bodies.keys) {
            val gen = generate(typeId)
            assertTrue("$typeId has an empty body", gen.body.isNotBlank())
            assertEquals("$typeId: braces balance", 0, gen.body.count { it == '{' } - gen.body.count { it == '}' })
            assertTrue("$typeId misses uEff0", gen.body.contains("uEff0"))
            assertTrue("$typeId: uEff0 not declared", gen.declarations.contains("uniform float uEff0;"))
            assertEquals(
                "$typeId: uEff0 declared once",
                1,
                Regex("uniform float uEff0;").findAll(gen.declarations).count(),
            )
            assertFalse("$typeId declares a uniform inside its body", gen.body.contains("uniform "))
            assertFalse("$typeId discards", gen.body.contains("discard"))
            val taps = Regex("texture\\(uTexture|epSample\\(").findAll(gen.body).count()
            assertTrue("$typeId takes $taps texture taps (limit 32)", taps <= 32)
        }
    }

    @Test
    fun `every body id is a schema effect of its family category`() {
        assertTrue(EffectDistortShaders.bodies.isNotEmpty())
        assertTrue(EffectRetroShaders.bodies.isNotEmpty())
        for (typeId in EffectDistortShaders.bodies.keys) {
            assertEquals("$typeId is not a DISTORT effect", EffectParameterSchema.Category.DISTORT, EffectParameterSchema.specFor(typeId)?.category)
        }
        for (typeId in EffectRetroShaders.bodies.keys) {
            assertEquals("$typeId is not a RETRO effect", EffectParameterSchema.Category.RETRO, EffectParameterSchema.specFor(typeId)?.category)
        }
    }

    @Test
    fun `the two families render every schema effect of their category`() {
        val distortIds = EffectParameterSchema.all.filter { it.category == EffectParameterSchema.Category.DISTORT }.map { it.typeId }
        val retroIds = EffectParameterSchema.all.filter { it.category == EffectParameterSchema.Category.RETRO }.map { it.typeId }
        assertTrue(distortIds.containsAll(EffectDistortShaders.bodies.keys))
        assertTrue(retroIds.containsAll(EffectRetroShaders.bodies.keys))
    }

    @Test
    fun `animated bodies read the effect clock and static bodies do not`() {
        val ids = EffectDistortShaders.bodies.keys + EffectRetroShaders.bodies.keys
        assertTrue("the animated list names ids outside the two families", animated.all { it in ids })
        for (typeId in ids) {
            val usesClock = generate(typeId).body.contains("uClipTime")
            if (typeId in animated) assertTrue("$typeId must animate", usesClock)
            else assertFalse("$typeId must not animate", usesClock)
        }
    }

    @Test
    fun `only the lens reads a signed intensity`() {
        for (typeId in EffectDistortShaders.bodies.keys + EffectRetroShaders.bodies.keys) {
            val body = generate(typeId).body
            if (typeId == "effect.distort.lens") {
                assertTrue(body.contains("clamp(uEff0, -1.0, 1.0)"))
            } else {
                assertTrue("$typeId must clamp its intensity to 0..1", body.contains("clamp(uEff0, 0.0, 1.0)"))
                assertFalse("$typeId must not read a signed intensity", body.contains("clamp(uEff0, -1.0, 1.0)"))
            }
        }
    }

    @Test
    fun `every distortion body samples the source through the crop window`() {
        for (typeId in EffectDistortShaders.bodies.keys) {
            assertTrue("$typeId must resample", generate(typeId).body.contains("texture(uTexture, epCropUv("))
        }
    }
}
