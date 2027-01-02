package app.clipforge.core.model.feature

import app.clipforge.core.model.project.EffectInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Effect parameters from a project file are validated against the schema before any engine reads them. */
class EffectParamValidationTest {

    private fun effect(typeId: String, params: Map<String, Double>) =
        EffectInstance(id = "e", typeId = typeId, parameters = params)

    @Test
    fun `non-finite intensity becomes the schema default and never NaN`() {
        assertEquals(0.0, EffectParameterSchema.intensityOf(effect("effect.blur", mapOf("intensity" to Double.NaN))), 0.0)
        assertEquals(0.0, EffectParameterSchema.intensityOf(effect("effect.blur", mapOf("intensity" to Double.POSITIVE_INFINITY))), 0.0)
        assertEquals(1.0, EffectParameterSchema.intensityOf(effect("effect.look.noir", mapOf("intensity" to Double.NEGATIVE_INFINITY))), 0.0)
    }

    @Test
    fun `out-of-range intensity is clamped to the parameter range`() {
        assertEquals(1.0, EffectParameterSchema.intensityOf(effect("effect.blur", mapOf("intensity" to 4.0))), 0.0)
        assertEquals(0.0, EffectParameterSchema.intensityOf(effect("effect.blur", mapOf("intensity" to -0.5))), 0.0)
        assertEquals(0.5, EffectParameterSchema.intensityOf(effect("effect.threshold", mapOf("intensity" to 0.5))), 0.0)
    }

    @Test
    fun `missing intensity stays zero and legacy amount still resolves`() {
        assertEquals(0.0, EffectParameterSchema.intensityOf(effect("effect.blur", emptyMap())), 0.0)
        assertEquals(0.3, EffectParameterSchema.intensityOf(effect("effect.blur", mapOf("amount" to 0.3))), 0.0)
        assertEquals(0.0, EffectParameterSchema.intensityOf(effect("effect.blur", mapOf("amount" to Double.NaN))), 0.0)
    }

    @Test
    fun `colorgrade shadows and highlights are validated per parameter`() {
        val cg = effect("effect.colorgrade", mapOf("shadows" to Double.NaN, "highlights" to 5.0))
        assertEquals(0.0, EffectParameterSchema.paramOf(cg, "shadows")!!, 0.0)
        assertEquals(1.0, EffectParameterSchema.paramOf(cg, "highlights")!!, 0.0)
        assertNull(EffectParameterSchema.paramOf(cg, "missing"))
    }

    @Test
    fun `unknown keys on unknown effects are passed through only when finite`() {
        val e = effect("effect.custom", mapOf("x" to 0.5, "y" to Double.NaN))
        assertEquals(0.5, EffectParameterSchema.paramOf(e, "x")!!, 0.0)
        assertNull(EffectParameterSchema.paramOf(e, "y"))
    }
}
