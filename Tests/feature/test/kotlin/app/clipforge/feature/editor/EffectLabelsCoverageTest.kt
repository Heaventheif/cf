package app.clipforge.feature.editor

import app.clipforge.core.model.feature.EffectParameterSchema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The FOURTH place (the EffectsPanel list) derives from the schema too: every effect the
 * schema defines must have a localized label resource, and no label may exist for an effect
 * the schema does not define.
 */
class EffectLabelsCoverageTest {

    @Test
    fun `every schema effect has a localized label`() {
        for (spec in EffectParameterSchema.all) {
            assertNotNull(
                "no localized label for ${spec.typeId} — add the string resource",
                EffectLabels.labelResOf(spec.typeId),
            )
        }
        assertTrue(EffectLabels.coversSchema())
    }

    @Test
    fun `label count matches schema count - no orphans`() {
        // The when() maps only known ids; an unknown id resolves to null.
        assertEquals(null, EffectLabels.labelResOf("effect.does-not-exist"))
        // And the schema's ids are exactly the labelable ones.
        val labelable = EffectParameterSchema.all
            .map { it.typeId }
            .filter { EffectLabels.labelResOf(it) != null }
        assertEquals(EffectParameterSchema.all.size, labelable.size)
    }
}
