package app.clipforge.media.rendering.gl

import app.clipforge.media.rendering.gl.multipass.MultiPassEffects
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.media.rendering.gl.multipass.SeparableGaussian
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ClipForge 3.2 Phase 3: the pure decisions of the multi-pass blur (no GL). */
class MultiPassEffectsTest {

    @Test
    fun `only the blur effect is handled by a pre-pass`() {
        assertTrue(MultiPassEffects.handles("effect.blur"))
        assertFalse(MultiPassEffects.handles("effect.gaussianblur"))
        assertFalse(MultiPassEffects.handles("effect.sharpen"))
        assertEquals(
            "effect.blur",
            MultiPassEffects.firstHandled(listOf("effect.sharpen", "effect.blur", "effect.blur")) { it },
        )
        assertEquals(null, MultiPassEffects.firstHandled(listOf("x", "a")) { it })
    }

    @Test
    fun `only an enabled blur triggers the pre-pass and only that instance is applied`() {
        val off = EffectInstance(id = "off", typeId = "effect.blur", enabled = false)
        val on = EffectInstance(id = "on", typeId = "effect.blur")
        val other = EffectInstance(id = "sh", typeId = "effect.sharpen")
        assertEquals(null, MultiPassEffects.applied(listOf(other, off)))
        assertEquals(on, MultiPassEffects.applied(listOf(other, off, on)))
        assertEquals(on, MultiPassEffects.applied(listOf(on, off)))
    }

    @Test
    fun `the radius follows the intensity over the shorter side and stays bounded`() {
        assertEquals(0f, MultiPassEffects.radiusTexels(0.0, 1920, 1080), 1e-6f)
        assertEquals(43.2f, MultiPassEffects.radiusTexels(1.0, 1920, 1080), 0.01f)
        assertEquals(43.2f, MultiPassEffects.radiusTexels(2.0, 1080, 1920), 0.01f)
        assertEquals(43.2f, MultiPassEffects.radiusTexels(Double.NaN, 1920, 1080), 0.01f)
        assertEquals(0.04f, MultiPassEffects.radiusTexels(1.0, 0, 1), 1e-6f)
    }

    @Test
    fun `large radii blur a downsampled copy in bounded iterations`() {
        assertEquals(1, SeparableGaussian.shrinkFactorFor(2f))
        assertEquals(1, SeparableGaussian.shrinkFactorFor(12f))
        assertEquals(2, SeparableGaussian.shrinkFactorFor(13f))
        assertEquals(4, SeparableGaussian.shrinkFactorFor(25f))
        assertEquals(1, SeparableGaussian.iterationsFor(0.5f))
        assertEquals(1, SeparableGaussian.iterationsFor(4f))
        assertEquals(2, SeparableGaussian.iterationsFor(4.1f))
        assertEquals(3, SeparableGaussian.iterationsFor(40f))
    }
}
