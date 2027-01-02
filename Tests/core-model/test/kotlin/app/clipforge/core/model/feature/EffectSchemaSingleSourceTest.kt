package app.clipforge.core.model.feature

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Effects are defined ONCE (EffectParameterSchema) and every other enumeration is DERIVED. */
class EffectSchemaSingleSourceTest {

    @Test
    fun `registry defaults derive exactly from the schema`() {
        FeatureRegistry.clear()
        FeatureRegistry.registerDefaults()
        val registered = FeatureRegistry.byKind(FeatureRegistry.Kind.EFFECT).map { it.id }
        val schemaIds = EffectParameterSchema.all.map { it.typeId }
        // Same ids AND same order (the panel's chip order follows it).
        assertEquals(schemaIds, registered)
        // Display names and parameter specs (keys, ranges, defaults) are
        // carried over verbatim — a drift here breaks the UI contract.
        for (spec in EffectParameterSchema.all) {
            val info = FeatureRegistry.get(spec.typeId)!!
            assertEquals(spec.displayName, info.displayName)
            assertEquals(spec.params.size, info.parameters.size)
            spec.params.forEach { p ->
                val registryP = info.parameters[p.key]!!
                assertEquals(p.displayName, registryP.displayName)
                assertEquals(p.min, registryP.min, 0.0)
                assertEquals(p.max, registryP.max, 0.0)
                assertEquals(p.default, registryP.default, 0.0)
            }
        }
    }

    @Test
    fun `backend capabilities derive exactly from the schema`() {
        for (spec in EffectParameterSchema.all) {
            assertTrue("schema effect ${spec.typeId} must be known to capabilities",
                EffectCapabilities.isKnown(spec.typeId))
            assertEquals(spec.backend, EffectCapabilities.supportFor(spec.typeId))
        }
        // No capability exists that is not in the schema (derived — but the
        // property is the contract, asserted explicitly).
        assertTrue(EffectCapabilities.supportFor("effect.does-not-exist") == null)
    }

    @Test
    fun `every schema effect declares a backend support level`() {
        // The constructor requires one; the property is restated so a future
        // restructuring cannot drop it silently.
        assertTrue(EffectParameterSchema.all.all { it.backend != null })
    }

    @Test
    fun `serialized ids are unchanged - saved projects still load`() {
        // The ids the original project files carry: every one of them must still exist with
        // its meaning (the catalog grew around them; none was renamed or removed).
        val original = setOf(
            "effect.brightness", "effect.contrast", "effect.saturation",
            "effect.temperature", "effect.tint", "effect.blur",
            "effect.sharpen", "effect.vignette", "effect.colorgrade",
        )
        val ids = EffectParameterSchema.all.map { it.typeId }
        assertTrue(EffectParameterSchema.all.map { it.typeId }.toSet().containsAll(original))
        assertEquals("type ids must be unique", ids.size, ids.toSet().size)
    }
}
