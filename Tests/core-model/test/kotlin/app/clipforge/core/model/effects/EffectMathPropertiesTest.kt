package app.clipforge.core.model.effects

import app.clipforge.core.model.feature.EffectParameterSchema
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whole-catalog invariants of the point-color CPU twins and of the parameter schema. */
class EffectMathPropertiesTest {

    private val pixels: List<Triple<Float, Float, Float>> =
        listOf(
            Triple(0f, 0f, 0f),
            Triple(1f, 1f, 1f),
            Triple(1f, 0f, 0f),
            Triple(0f, 1f, 0f),
            Triple(0f, 0f, 1f),
            Triple(0.5f, 0.5f, 0.5f),
            Triple(0.9f, 0.1f, 0.3f),
            Triple(0.02f, 0.98f, 0.5f),
            Triple(0.33f, 0.33f, 0.9f),
        ) + (0 until 40).map { Triple(Random.nextFloat(), Random.nextFloat(), Random.nextFloat()) }

    @Test
    fun `intensity zero leaves every pixel unchanged for every point-color effect`() {
        for (id in EffectParameterSchema.pointColorTypeIds) {
            for ((r, g, b) in pixels) {
                val out = EffectPixelMath.apply(id, r, g, b, 0.0)
                assertTrue("$id has a CPU twin", out != null)
                assertEquals("$id r", r, out!!.r, 2e-3f)
                assertEquals("$id g", g, out.g, 2e-3f)
                assertEquals("$id b", b, out.b, 2e-3f)
            }
        }
    }

    @Test
    fun `every intensity in range yields finite output inside the unit range`() {
        for (id in EffectParameterSchema.pointColorTypeIds) {
            for (k in listOf(-1.0, -0.5, 0.0, 0.5, 1.0, Double.NaN, 7.0)) {
                for ((r, g, b) in pixels) {
                    val out = EffectPixelMath.apply(id, r, g, b, k) ?: continue
                    assertTrue(
                        "$id k=$k -> $out",
                        out.r.isFinite() && out.g.isFinite() && out.b.isFinite(),
                    )
                    assertTrue(
                        "$id k=$k -> $out",
                        out.r in 0f..1f && out.g in 0f..1f && out.b in 0f..1f,
                    )
                }
            }
        }
    }

    @Test
    fun `every schema parameter has an ordered range that contains its default`() {
        for (spec in EffectParameterSchema.all) {
            assertTrue("${spec.typeId} empty parameter key", spec.params.none { it.key.isBlank() })
            assertTrue("${spec.typeId} blank display name", spec.displayName.isNotBlank())
            for (p in spec.params) {
                assertTrue("${spec.typeId}.${p.key} min ${p.min} > max ${p.max}", p.min <= p.max)
                assertTrue(
                    "${spec.typeId}.${p.key} default ${p.default} outside [${p.min}, ${p.max}]",
                    p.default in p.min..p.max,
                )
                assertTrue(
                    "${spec.typeId}.${p.key} non-finite bound",
                    p.min.isFinite() && p.max.isFinite() && p.default.isFinite(),
                )
            }
            assertTrue(
                "${spec.typeId} duplicate parameter keys",
                spec.params.map { it.key }.distinct().size == spec.params.size,
            )
        }
        val ids = EffectParameterSchema.all.map { it.typeId }
        assertEquals("duplicate effect ids", ids.size, ids.distinct().size)
    }

    @Test
    fun `rgb hsv round trip restores the colour`() {
        for ((r, g, b) in pixels) {
            val back = ColorSpaces.rgb(ColorSpaces.hsv(floatArrayOf(r, g, b)))
            assertEquals(r, back[0], 1e-4f)
            assertEquals(g, back[1], 1e-4f)
            assertEquals(b, back[2], 1e-4f)
        }
    }

    @Test
    fun `hue distance is symmetric never above half and zero for equal hues`() {
        for (a in listOf(0f, 0.01f, 0.25f, 0.5f, 0.99f, 1f)) for (b in
            listOf(0f, 0.01f, 0.25f, 0.5f, 0.99f, 1f)) {
            val d = ColorSpaces.hueDistance(a, b)
            assertEquals(ColorSpaces.hueDistance(b, a), d, 0f)
            assertTrue(d in 0f..0.5f + 1e-6f)
        }
        assertEquals(0f, ColorSpaces.hueDistance(0f, 1f), 1e-6f)
        assertEquals(0.1f, ColorSpaces.hueDistance(0.95f, 0.05f), 1e-6f)
    }
}
