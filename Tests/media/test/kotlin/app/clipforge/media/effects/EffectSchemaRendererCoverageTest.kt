package app.clipforge.media.effects

import app.clipforge.core.model.feature.EffectParameterSchema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The RENDERER coverage set (EffectShaders.supports) must match the schema — an effect defined
 * in the schema with no GLSL renderer would be selectable in the UI but render as a no-op.
 */
class EffectSchemaRendererCoverageTest {

    @Test
    fun `every schema effect has a GLSL renderer`() {
        for (spec in EffectParameterSchema.all) {
            assertTrue(
                "schema effect ${spec.typeId} has no EffectShaders renderer",
                EffectShaders.supports(spec.typeId),
            )
        }
    }

    @Test
    fun `no renderer exists outside the schema`() {
        // Every renderer id is a schema effect (the single definition): the catalog may only
        // grow through EffectParameterSchema, never through a private list in the renderer.
        val schemaIds = EffectParameterSchema.all.map { it.typeId }.toSet()
        assertTrue(schemaIds.containsAll(EffectShaders.SUPPORTED_TYPE_IDS))
        // The original nine renderers are all still there.
        assertTrue(
            EffectShaders.SUPPORTED_TYPE_IDS.containsAll(
                listOf(
                    "effect.brightness", "effect.contrast", "effect.saturation",
                    "effect.temperature", "effect.tint", "effect.vignette",
                    "effect.colorgrade", "effect.blur", "effect.sharpen",
                ),
            ),
        )
    }

    @Test
    fun `shader family equals the renderer set`() {
        // The Transformer's CustomShaderEffect family is DERIVED from the schema and must be
        // exactly what EffectShaders can render: no effect rides a shader that cannot render it.
        assertEquals(
            EffectParameterSchema.shaderTypeIds,
            EffectShaders.SUPPORTED_TYPE_IDS - EffectParameterSchema.transformerNativeTypeIds,
        )
        // The GL composition path also renders the five native color effects itself (the
        // Transformer merely prefers its stock objects for brightness/contrast/saturation).
        assertEquals(
            EffectShaders.SUPPORTED_TYPE_IDS,
            EffectParameterSchema.shaderTypeIds + EffectParameterSchema.transformerNativeTypeIds,
        )
        assertTrue(EffectShaders.SUPPORTED_TYPE_IDS.containsAll(EffectParameterSchema.shaderTypeIds))
    }
}
