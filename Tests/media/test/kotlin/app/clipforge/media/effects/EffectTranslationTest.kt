package app.clipforge.media.effects

import app.clipforge.core.model.project.EffectInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * EffectTranslation tests (P4-3): verify the TRANSLATION only — which Media3 effect class each
 * chain maps to and the parameter mapping — without constructing Media3 objects (their
 * constructors touch android.opengl.Matrix, unavailable on the JVM).
 */
class EffectTranslationTest {

    private fun effect(typeId: String, intensity: Double) = EffectInstance(
        id = "e1", typeId = typeId,
        parameters = mapOf("intensity" to intensity),
    )

    @Test
    fun `empty chain produces no effects`() {
        assertTrue(EffectTranslation.planFor(emptyList()).isEmpty())
    }

    @Test
    fun `brightness alone maps to the additive Brightness effect`() {
        val plan = EffectTranslation.planFor(listOf(effect("effect.brightness", 0.2)))
        assertEquals(listOf(EffectTranslation.MappedKind.BRIGHTNESS), plan.map { it.kind })
        assertEquals(0.2f, plan[0].brightness!!, 1e-6f)
    }

    @Test
    fun `negative and out-of-range brightness stay additive and within minus1 to plus1`() {
        assertEquals(-0.4f, EffectTranslation.planFor(listOf(effect("effect.brightness", -0.4)))[0].brightness!!, 1e-6f)
        assertEquals(1f, EffectTranslation.planFor(listOf(effect("effect.brightness", 3.0)))[0].brightness!!, 1e-6f)
        assertEquals(-1f, EffectTranslation.planFor(listOf(effect("effect.brightness", -3.0)))[0].brightness!!, 1e-6f)
        assertTrue("zero brightness is a no-op", EffectTranslation.planFor(listOf(effect("effect.brightness", 0.0))).isEmpty())
    }

    @Test
    fun `contrast maps to Media3 Contrast within minus1 to plus1`() {
        val plan = EffectTranslation.planFor(listOf(effect("effect.contrast", 0.3)))
        assertEquals(listOf(EffectTranslation.MappedKind.CONTRAST), plan.map { it.kind })
        assertEquals(0.3f, plan[0].contrast!!, 1e-6f)
    }

    @Test
    fun `saturation maps to HslAdjustment`() {
        val plan = EffectTranslation.planFor(listOf(effect("effect.saturation", -0.5)))
        assertEquals(listOf(EffectTranslation.MappedKind.HSL_SATURATION), plan.map { it.kind })
        assertEquals(-0.5f, plan[0].saturation!!, 1e-6f)
    }

    @Test
    fun `temperature and tint stay untranslated - they render through the additive custom shader`() {
        // Phase 3.1 parity fix: the additive color family (temperature/tint) is rendered by
        // CustomShaderEffect's EffectShaders GLSL — the EXACT additive formulas the preview
        // uses — instead of scale-only RgbAdjustment, which diverged from the preview.
        val plan = EffectTranslation.planFor(
            listOf(effect("effect.brightness", 0.2), effect("effect.temperature", 0.5), effect("effect.tint", 0.2)),
        )
        assertEquals(1, plan.size)
        assertEquals(EffectTranslation.MappedKind.BRIGHTNESS, plan[0].kind)
    }

    @Test
    fun `blur sharpen vignette colorgrade stay untranslated (documented limit)`() {
        for (id in listOf("effect.blur", "effect.sharpen", "effect.vignette", "effect.colorgrade")) {
            assertTrue(EffectTranslation.planFor(listOf(effect(id, 0.5))).isEmpty())
        }
    }

    @Test
    fun `disabled effects are ignored`() {
        assertTrue(
            EffectTranslation.planFor(listOf(effect("effect.contrast", 0.4).copy(enabled = false))).isEmpty(),
        )
    }

    @Test
    fun `amount parameter is accepted like intensity`() {
        val plan = EffectTranslation.planFor(
            listOf(effect("effect.brightness", 0.0).copy(parameters = mapOf("amount" to 0.1))),
        )
        assertEquals(0.1f, plan[0].brightness!!, 1e-6f)
    }
}
