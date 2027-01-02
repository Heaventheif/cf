package app.clipforge.core.model.audio

import app.clipforge.core.model.project.EffectInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The audio effect schema is the single definition every engine and panel read. */
class AudioEffectSchemaTest {

    private fun effect(typeId: String, params: Map<String, Double>) =
        EffectInstance(id = "afx", typeId = typeId, parameters = params)

    @Test
    fun `type ids are unique and every id is known`() {
        val ids = AudioEffectSchema.all.map { it.typeId }
        assertEquals(ids.size, ids.toSet().size)
        ids.forEach { assertTrue(AudioEffectSchema.isKnown(it)) }
        assertEquals(ids.size, AudioEffectSchema.typeIds.size)
    }

    @Test
    fun `intensity is the first parameter of every effect, 0 to 1, default 1`() {
        for (spec in AudioEffectSchema.all) {
            val first = spec.params.first()
            assertEquals("${spec.typeId}", "intensity", first.key)
            assertEquals("${spec.typeId}", 0.0, first.min, 0.0)
            assertEquals("${spec.typeId}", 1.0, first.max, 0.0)
            assertEquals("${spec.typeId}", 1.0, first.default, 0.0)
        }
    }

    @Test
    fun `every default lies inside its range and keys are unique per effect`() {
        for (spec in AudioEffectSchema.all) {
            assertEquals("${spec.typeId} keys", spec.params.size, spec.params.map { it.key }.toSet().size)
            for (p in spec.params) {
                assertTrue("${spec.typeId}.${p.key} min<max", p.min < p.max)
                assertTrue("${spec.typeId}.${p.key} default", p.default in p.min..p.max)
                assertTrue("${spec.typeId}.${p.key} name", p.displayName.isNotBlank())
            }
        }
    }

    @Test
    fun `paramOf clamps out-of-range values and replaces non-finite ones with the default`() {
        val fx = effect(
            "audio.eq.peaking",
            mapOf("freq" to 50_000.0, "gainDb" to -99.0, "q" to Double.NaN, "intensity" to Double.NEGATIVE_INFINITY),
        )
        assertEquals(20_000.0, AudioEffectSchema.paramOf(fx, "freq")!!, 0.0)
        assertEquals(-18.0, AudioEffectSchema.paramOf(fx, "gainDb")!!, 0.0)
        assertEquals(1.0, AudioEffectSchema.paramOf(fx, "q")!!, 0.0)
        assertEquals(1.0, AudioEffectSchema.paramOf(fx, "intensity")!!, 0.0)
    }

    @Test
    fun `paramOf keeps absent parameters null and valueOf fills the default`() {
        val fx = effect("audio.dynamics.limiter", emptyMap())
        assertNull(AudioEffectSchema.paramOf(fx, "thresholdDb"))
        assertEquals(-1.0, AudioEffectSchema.valueOf(fx, "thresholdDb"), 0.0)
        assertEquals(100.0, AudioEffectSchema.valueOf(fx, "releaseMs"), 0.0)
        assertEquals(0.0, AudioEffectSchema.valueOf(fx, "notAParam"), 0.0)
    }

    @Test
    fun `unknown type ids and keys are handled without throwing`() {
        assertFalse(AudioEffectSchema.isKnown("audio.fx.nope"))
        assertFalse(AudioEffectSchema.isKnown("effect.blur"))
        assertNull(AudioEffectSchema.specFor("audio.fx.nope"))
        assertNull(AudioEffectSchema.groupOf("audio.fx.nope"))
        assertTrue(AudioEffectSchema.defaultsFor("audio.fx.nope").isEmpty())
        val unknown = effect("audio.fx.nope", mapOf("x" to 3.0, "y" to Double.NaN))
        assertEquals(3.0, AudioEffectSchema.paramOf(unknown, "x")!!, 0.0)
        assertNull(AudioEffectSchema.paramOf(unknown, "y"))
    }

    @Test
    fun `groups partition the catalog and defaultsFor returns every parameter`() {
        val grouped = AudioEffectSchema.Group.entries.flatMap { AudioEffectSchema.inGroup(it) }
        assertEquals(AudioEffectSchema.all.size, grouped.size)
        for (g in AudioEffectSchema.Group.entries) {
            assertTrue(AudioEffectSchema.inGroup(g).all { it.group == g })
        }
        val defaults = AudioEffectSchema.defaultsFor("audio.fx.reverb")
        assertEquals(listOf("intensity", "size", "damp", "wet"), defaults.keys.toList())
        assertEquals(0.6, defaults["size"]!!, 0.0)
    }

    @Test
    fun `graphic EQs declare one gain parameter per ISO band`() {
        val band10 = AudioEffectSchema.specFor("audio.eq.band10")!!
        assertEquals(AudioEffectSchema.BAND10_CENTRES_HZ.size + 1, band10.params.size)
        assertNotNull(AudioEffectSchema.paramOf(effect("audio.eq.band10", mapOf("g10" to 3.0)), "g10"))
        val band5 = AudioEffectSchema.specFor("audio.eq.band5")!!
        assertEquals(6, band5.params.map { it.key }.toSet().size)
    }
}
