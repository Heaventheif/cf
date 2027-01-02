package app.clipforge.core.model.feature

import app.clipforge.core.model.effects.EffectColorMath
import app.clipforge.core.model.effects.EffectLooks
import app.clipforge.core.model.effects.EffectMath
import app.clipforge.core.model.effects.EffectPixelMath
import app.clipforge.core.model.effects.EffectToneMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The effect catalog: structure, categories, CPU twins and the filter presets that drive it. */
class EffectCatalogTest {

    private val original = setOf(
        "effect.brightness", "effect.contrast", "effect.saturation",
        "effect.temperature", "effect.tint", "effect.blur",
        "effect.sharpen", "effect.vignette", "effect.colorgrade",
    )

    @Test
    fun `catalog is sizeable and covers every group`() {
        assertTrue("catalog too small: ${EffectParameterSchema.all.size}", EffectParameterSchema.all.size >= 45)
        for (category in EffectParameterSchema.Category.entries) {
            assertTrue("no effect in $category", EffectParameterSchema.inCategory(category).isNotEmpty())
        }
        assertNull(EffectParameterSchema.categoryOf("effect.does-not-exist"))
    }

    @Test
    fun `every effect added after the original nine starts with one intensity parameter`() {
        for (spec in EffectParameterSchema.all) {
            assertTrue("${spec.typeId} has no parameters", spec.params.isNotEmpty())
            if (spec.typeId in original) continue
            assertEquals("${spec.typeId} must start with intensity", "intensity", spec.params.first().key)
            // Extra controls (levels, curves, HSL, angles) are allowed AFTER the intensity; their
            // keys must be unique and must not re-use the intensity key.
            val keys = spec.params.map { it.key }
            assertEquals("${spec.typeId} has duplicate parameter keys", keys.size, keys.toSet().size)
            assertEquals("${spec.typeId} repeats intensity", 1, keys.count { it == "intensity" })
        }
    }

    @Test
    fun `parameter ranges are valid and defaults sit inside them`() {
        for (spec in EffectParameterSchema.all) {
            for (p in spec.params) {
                assertTrue("${spec.typeId}.${p.key}: min < max", p.min < p.max)
                assertTrue("${spec.typeId}.${p.key}: default in range", p.default in p.min..p.max)
            }
        }
    }

    @Test
    fun `point-color effects have a CPU twin and nothing else has`() {
        assertTrue(EffectParameterSchema.pointColorTypeIds.isNotEmpty())
        for (typeId in EffectParameterSchema.shaderTypeIds) {
            val twin = EffectPixelMath.apply(typeId, 0.2f, 0.4f, 0.6f, 0.5)
            if (typeId in EffectParameterSchema.pointColorTypeIds) {
                assertNotNull("$typeId claims a CPU twin", twin)
            } else {
                assertNull("$typeId must not claim a CPU twin", twin)
            }
        }
        assertNull(EffectPixelMath.apply("effect.does-not-exist", 0f, 0f, 0f, 1.0))
        assertNull(EffectPixelMath.apply("effect.brightness", 0f, 0f, 0f, 1.0))   // native, twin in EffectMath
    }

    @Test
    fun `every point color effect is the identity at zero intensity`() {
        val pixels = listOf(Triple(0.1f, 0.5f, 0.9f), Triple(0.8f, 0.2f, 0.3f), Triple(0f, 0f, 0f))
        for (typeId in EffectParameterSchema.pointColorTypeIds - "effect.threshold") {
            for ((r, g, b) in pixels) {
                val out = EffectPixelMath.apply(typeId, r, g, b, 0.0)!!
                assertEquals("$typeId r", r, out.r, 0.01f)
                assertEquals("$typeId g", g, out.g, 0.01f)
                assertEquals("$typeId b", b, out.b, 0.01f)
            }
        }
    }

    @Test
    fun `point-color results stay inside the unit range at both extremes`() {
        for (typeId in EffectParameterSchema.pointColorTypeIds) {
            for (i in listOf(-1.0, 1.0)) {
                val out = EffectPixelMath.apply(typeId, 0.7f, 0.6f, 0.1f, i)
                if (out == null) continue
                assertTrue("$typeId at $i: ${out.r},${out.g},${out.b}",
                    out.r in 0f..1f && out.g in 0f..1f && out.b in 0f..1f)
            }
        }
    }

    @Test
    fun `exposure gamma and vibrance move midtones in the expected direction`() {
        val mid = floatArrayOf(0.4f, 0.4f, 0.4f)
        assertTrue(EffectToneMath.exposure(mid, 0.5)[0] > 0.4f)
        assertTrue(EffectToneMath.exposure(mid, -0.5)[0] < 0.4f)
        assertTrue(EffectToneMath.gamma(mid, 0.5)[0] > 0.4f)
        assertTrue(EffectToneMath.gamma(mid, -0.5)[0] < 0.4f)
        // Vibrance boosts a muted color RELATIVELY more than a vivid one.
        val muted = floatArrayOf(0.5f, 0.55f, 0.45f)
        val vivid = floatArrayOf(0.9f, 0.1f, 0.1f)
        val mutedRatio = EffectToneMath.vibrance(muted, 1.0).let { it[1] - it[2] } / (muted[1] - muted[2])
        val vividRatio = EffectToneMath.vibrance(vivid, 1.0).let { it[0] - it[1] } / (vivid[0] - vivid[1])
        assertTrue("muted $mutedRatio vs vivid $vividRatio", mutedRatio > vividRatio)
    }

    @Test
    fun `hue rotates chroma around the gray axis`() {
        val gray = EffectToneMath.hue(floatArrayOf(0.5f, 0.5f, 0.5f), 1.0)
        assertEquals(0.5f, gray[0], 1e-5f)
        assertEquals(0.5f, gray[2], 1e-5f)
        val red = EffectToneMath.hue(floatArrayOf(1f, 0f, 0f), 1.0)   // 180 degrees: red -> cyan
        assertTrue("r=${red[0]} g=${red[1]} b=${red[2]}", red[0] < 0f && red[1] > 0.5f && red[2] > 0.5f)
    }

    @Test
    fun `color transforms hit their reference values`() {
        assertEquals(0.937f, EffectColorMath.sepia(floatArrayOf(1f, 1f, 1f), 1.0)[2], 0.001f)
        val gray = EffectColorMath.grayscale(floatArrayOf(0.8f, 0.2f, 0.4f), 1.0)
        assertEquals(EffectPixelMath.luma601(0.8f, 0.2f, 0.4f), gray[0], 1e-6f)
        assertEquals(gray[0], gray[2], 1e-6f)
        val inv = EffectColorMath.invert(floatArrayOf(0.2f, 0.5f, 0.9f), 1.0)
        assertEquals(0.8f, inv[0], 1e-6f)
        assertEquals(0.5f, inv[1], 1e-6f)
        assertEquals(0f, EffectToneMath.threshold(floatArrayOf(0.2f, 0.2f, 0.2f), 0.5)[0], 0f)
        assertEquals(1f, EffectToneMath.threshold(floatArrayOf(0.8f, 0.8f, 0.8f), 0.5)[0], 0f)
        val bands = EffectToneMath.posterize(floatArrayOf(0.5f, 0.5f, 0.5f), 1.0)
        assertEquals(0.5f, bands[0], 0.001f)   // 3 levels: 0, 0.5, 1
    }

    @Test
    fun `looks are data and behave as color grades`() {
        assertEquals(EffectParameterSchema.inCategory(EffectParameterSchema.Category.LOOK).map { it.typeId }.toSet(),
            EffectLooks.lookTypeIds)
        assertNull(EffectLooks.lookFor("effect.brightness"))
        val gray = floatArrayOf(0.5f, 0.5f, 0.5f)
        for (typeId in EffectLooks.lookTypeIds) {
            val gray = EffectPixelMath.apply(typeId, 0.5f, 0.5f, 0.5f, 1.0)!!
            assertTrue("$typeId out of range", gray.r in 0f..1f && gray.g in 0f..1f && gray.b in 0f..1f)
            // Every look changes a colored pixel; on a neutral gray only the tints and lift show.
            val out = EffectPixelMath.apply(typeId, 0.8f, 0.3f, 0.2f, 1.0)!!
            assertTrue(
                "$typeId must change a colored pixel",
                Math.abs(out.r - 0.8f) > 0.02f || Math.abs(out.g - 0.3f) > 0.02f || Math.abs(out.b - 0.2f) > 0.02f,
            )
        }
        val noir = EffectPixelMath.apply("effect.look.noir", 0.8f, 0.3f, 0.2f, 1.0)!!
        assertEquals(noir.r, noir.b, 0.02f)
        val arctic = EffectPixelMath.apply("effect.look.arctic", 0.5f, 0.5f, 0.5f, 1.0)!!
        assertTrue(arctic.b > arctic.r)
        val golden = EffectPixelMath.apply("effect.look.goldenhour", 0.5f, 0.5f, 0.5f, 1.0)!!
        assertTrue(golden.r > golden.b)
        val zero = EffectLooks.look(gray, EffectLooks.lookFor("effect.look.noir")!!, 0.0)
        assertEquals(gray[0], zero[0], 1e-6f)
        assertEquals(gray[2], zero[2], 1e-6f)
    }

    @Test
    fun `the CPU chain evaluates point-color effects and skips the rest`() {
        val effects = listOf(
            app.clipforge.core.model.project.EffectInstance(
                id = "e1", typeId = "effect.invert", parameters = mapOf("intensity" to 1.0),
            ),
            app.clipforge.core.model.project.EffectInstance(
                id = "e2", typeId = "effect.glow", parameters = mapOf("intensity" to 1.0),
            ),
        )
        val (r, g, b) = EffectMath.applyChain(0.2f, 0.4f, 0.6f, effects)
        assertEquals(0.8f, r, 1e-5f)
        assertEquals(0.6f, g, 1e-5f)
        assertEquals(0.4f, b, 1e-5f)
    }

    @Test
    fun `presets reference single-intensity effects within their range`() {
        assertTrue(EffectMath.presetCapableTypeIds.containsAll(
            listOf("effect.brightness", "effect.contrast", "effect.saturation", "effect.temperature",
                "effect.tint", "effect.vignette", "effect.grayscale", "effect.look.tealorange"),
        ))
        assertFalse("colorgrade has no intensity", "effect.colorgrade" in EffectMath.presetCapableTypeIds)
        assertTrue(EffectMath.filterPresets.size >= 12)
        for (preset in EffectMath.filterPresets) {
            for ((key, value) in preset.parameters) {
                val typeId = "effect.$key"
                assertTrue("$preset.id -> $typeId must exist", EffectParameterSchema.isKnown(typeId))
                assertTrue("$preset.id -> $typeId must be preset capable", typeId in EffectMath.presetCapableTypeIds)
                val spec = EffectParameterSchema.specFor(typeId)!!.params.first()
                assertTrue("$preset.id.$key = $value outside ${spec.min}..${spec.max}", value in spec.min..spec.max)
            }
        }
    }
}
